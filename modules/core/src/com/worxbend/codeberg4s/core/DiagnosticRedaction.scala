package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.auth.Auth
import com.worxbend.codeberg4s.syntax.discard
import com.worxbend.codeberg4s.{DiagnosticText, TransportCause}

import scala.annotation.tailrec

import java.lang.StringBuilder as JStringBuilder
import java.nio.charset.StandardCharsets
import java.util.{Arrays, Base64}

/** Scrubs configured credentials from diagnostics, never from response data handed to a decoder. */
private[codeberg4s] final class DiagnosticRedaction private (secrets: Vector[String], headerSecrets: Vector[String]):

  private val maxSecretLength: Int =
    secrets.foldLeft(0)((acc, secret) => math.max(acc, secret.length))

  /** Whether any configured secret patterns are active for scrubbing. */
  private[core] def hasSecrets: Boolean = secrets.nonEmpty

  /** Masks the union of all matching spans, including overlapping and repeated occurrences. */
  def text(value: String): String = scrub(value, secrets, value.length)

  /** Header adapters can remove credential-edge whitespace before core sees a value. Keep those representations
    * confined to header diagnostics, and scrub the complete value before normalization or clipping.
    */
  private[core] def prefixHeader(value: String, maxChars: Int): Option[String] =
    Option(DiagnosticText.prefix(scrub(value, headerSecrets, value.length).trim, maxChars)).filter(_.nonEmpty)

  private def scrub(value: String, matches: Vector[String], emitUntil: Int): String =
    val limit = DiagnosticText.prefixLength(value, emitUntil)
    if matches.isEmpty || limit <= 0 then DiagnosticText.prefix(value, limit)
    else
      val initial = DiagnosticRedaction.firstMatchAndCache(value, matches, limit)
      if initial.firstMatch < 0 then DiagnosticText.prefix(value, limit)
      else
        val result                                           = JStringBuilder(limit)
        val nextPositions                                    = initial.nextPositions
        @tailrec def append(pos: Int, matchStart: Int): Unit =
          if matchStart < 0 then result.append(value, pos, limit).discard
          else
            if matchStart > pos then result.append(value, pos, matchStart).discard
            result.append(Redaction.Mask).discard
            val spanEnd = DiagnosticRedaction.expandMatchSpan(value, matches, matchStart, limit)
            if spanEnd < limit then
              val nextStart =
                if nextPositions.nonEmpty then
                  DiagnosticRedaction.nextMatchStartCached(value, matches, nextPositions, spanEnd, limit)
                else DiagnosticRedaction.boundedIndexOf(value, matches(0), spanEnd, limit)
              append(spanEnd, nextStart)
        append(0, initial.firstMatch)
        val sanitized                                        = result.toString
        // A short credential can coincide with the mask, or be recreated where a mask meets ordinary text.
        if DiagnosticRedaction.containsAny(sanitized, matches) then "" else sanitized

  /** Scrubs the complete value before clipping, so a boundary cannot expose a credential prefix. */
  def prefix(value: String, maxChars: Int): String = DiagnosticText.prefix(text(value), maxChars)

  private[core] def excerpt(body: ResponseBody, maxChars: Int): String =
    if maxChars <= 0 || body.isEmpty then ""
    else if secrets.isEmpty then body.excerpt(maxChars)
    else
      val windowChars = math.min(Int.MaxValue.toLong, maxChars.toLong + maxSecretLength.toLong).toInt
      val window      = body.excerpt(windowChars)
      DiagnosticText.prefix(scrub(window, secrets, maxChars), maxChars)

  /** Keeps the transport category while scrubbing and bounding its free-form detail. */
  def cause(value: TransportCause): TransportCause =
    mapDetail(value)(detail => prefix(detail, DiagnosticRedaction.MaxCauseDetailLength))

  private[core] def withheldCause(value: TransportCause): TransportCause = mapDetail(value)(_ => text(Redaction.Mask))

  private def mapDetail(value: TransportCause)(sanitize: String => String): TransportCause = value match
    case TransportCause.ConnectionFailed(detail) => TransportCause.ConnectionFailed(sanitize(detail))
    case TransportCause.Timeout(detail)          => TransportCause.Timeout(sanitize(detail))
    case TransportCause.Tls(detail)              => TransportCause.Tls(sanitize(detail))
    case TransportCause.Dns(detail)              => TransportCause.Dns(sanitize(detail))
    case TransportCause.Interrupted(detail)      => TransportCause.Interrupted(sanitize(detail))
    case TransportCause.ResponseTooLarge(detail) => TransportCause.ResponseTooLarge(sanitize(detail))
    case TransportCause.Unknown(detail)          => TransportCause.Unknown(sanitize(detail))

private[codeberg4s] object DiagnosticRedaction:

  /** The longest transport detail the pipeline reports, a transport adapter's truncation marker included. */
  val MaxCauseDetailLength: Int = 200

  def apply(auth: Auth): DiagnosticRedaction =
    val (rawSecrets, headerEdges) = auth match
      case Auth.Anonymous                 => (Vector.empty[String], Vector.empty[String])
      case Auth.Token(token)              => (Vector(token.reveal), Vector.empty[String])
      case Auth.Basic(username, password) =>
        val raw  = password.reveal
        val wire = Base64.getEncoder.encodeToString(s"$username:$raw".getBytes(StandardCharsets.UTF_8))
        (Vector(raw, wire), Vector(raw.stripLeading(), raw.stripTrailing(), raw.trim, raw.strip()).distinct)
    val secrets                   = rawSecrets.filter(_.nonEmpty).flatMap(withEncodedForms).distinct
    new DiagnosticRedaction(
      secrets,
      (secrets ++ headerEdges.filter(_.nonEmpty).flatMap(withEncodedForms)).distinct,
    )

  private final class InitialScan(val firstMatch: Int, val nextPositions: Array[Int])

  /** Shared empty array used by single-pattern scrubs so they allocate no cache. */
  private val EmptyPositions: Array[Int] = Array.emptyIntArray

  /** Shared sentinel returned when no pattern matches in the initial scan, avoiding allocation on clean strings. */
  private val NoMatch: InitialScan = new InitialScan(-1, EmptyPositions)

  /** Finds the earliest match in `[0, limit)` and, for multi-pattern scrubs, populates the per-call cache with the
    * patterns checked during the initial scan (`-2` unqueried, `-1` absent in `[0, limit)`, `>= 0` first index).
    * Allocates nothing when no pattern matches.
    */
  // Non-empty elements are guaranteed by `DiagnosticRedaction.apply`.
  private def firstMatchAndCache(value: String, matches: Vector[String], limit: Int): InitialScan =
    @tailrec def scanInitial(matchIndex: Int): InitialScan =
      if matchIndex >= matches.size then NoMatch
      else
        val found = boundedIndexOf(value, matches(matchIndex), 0, limit)
        if found < 0 then scanInitial(matchIndex + 1)
        else if matches.size <= 1 then new InitialScan(found, EmptyPositions)
        else
          val nextPositions = Array.fill(matches.size)(-2)
          Arrays.fill(nextPositions, 0, matchIndex, -1)
          nextPositions(matchIndex) = found
          val earliest = scanRemaining(value, matches, nextPositions, matchIndex + 1, found, limit)
          new InitialScan(earliest, nextPositions)
    scanInitial(0)

  @tailrec
  private def scanRemaining(
      value: String,
      matches: Vector[String],
      nextPositions: Array[Int],
      matchIndex: Int,
      earliest: Int,
      limit: Int,
  ): Int =
    if matchIndex >= matches.size || earliest <= 0 then earliest
    else
      val found = boundedIndexOf(value, matches(matchIndex), 0, limit)
      nextPositions(matchIndex) = found
      val nextEarliest = if found >= 0 && found < earliest then found else earliest
      scanRemaining(value, matches, nextPositions, matchIndex + 1, nextEarliest, limit)

  /** Multi-pattern next-match lookup backed by a per-call cache (`-2` unqueried, `-1` absent in `[..., limit)`). */
  private def nextMatchStartCached(
      value: String,
      matches: Vector[String],
      nextPositions: Array[Int],
      from: Int,
      limit: Int,
  ): Int =
    @tailrec def scanEarliest(matchIndex: Int, earliest: Int): Int =
      if matchIndex >= matches.size || (earliest >= 0 && earliest <= from) then earliest
      else
        val found        = cachedIndexOf(value, matches(matchIndex), nextPositions, matchIndex, from, limit)
        val nextEarliest =
          if found >= 0 && (earliest < 0 || found < earliest) then found
          else earliest
        scanEarliest(matchIndex + 1, nextEarliest)
    scanEarliest(0, -1)

  private def boundedIndexOf(value: String, pattern: String, from: Int, limit: Int): Int =
    val idx = value.indexOf(pattern, from)
    if idx >= 0 && idx < limit then idx else -1

  private def cachedIndexOf(
      value: String,
      pattern: String,
      nextPositions: Array[Int],
      matchIndex: Int,
      from: Int,
      limit: Int,
  ): Int =
    val cached = nextPositions(matchIndex)
    if cached >= -1 && cached < 0 then -1
    else if cached >= from then cached
    else
      val stored = boundedIndexOf(value, pattern, from, limit)
      nextPositions(matchIndex) = stored
      stored

  private def expandMatchSpan(value: String, matches: Vector[String], start: Int, limit: Int): Int =
    @tailrec def expandSpan(cursor: Int, end: Int): Int =
      if cursor >= end || end >= limit then end
      else expandSpan(cursor + 1, math.max(end, maxMatchEnd(value, matches, cursor)))
    expandSpan(start + 1, maxMatchEnd(value, matches, start))

  private def maxMatchEnd(value: String, matches: Vector[String], index: Int): Int =
    @tailrec def scanMatchEnd(matchIndex: Int, end: Int): Int =
      if matchIndex >= matches.size then end
      else
        val secret  = matches(matchIndex)
        val nextEnd = if value.startsWith(secret, index) then math.max(end, index + secret.length) else end
        scanMatchEnd(matchIndex + 1, nextEnd)
    scanMatchEnd(0, index)

  private def containsAny(text: String, matches: Vector[String]): Boolean =
    @tailrec def scanContains(index: Int): Boolean =
      if index >= matches.size then false
      else if text.contains(matches(index)) then true
      else scanContains(index + 1)
    scanContains(0)

  private def withEncodedForms(secret: String): Vector[String] =
    val forms        = Vector.newBuilder[String]
    forms.addOne(secret)
    val upperPercent = Redaction.percentEncode(secret)
    if !upperPercent.contentEquals(secret) then
      forms.addOne(upperPercent)
      val lowerPercent = lowerPercentHex(upperPercent)
      if !lowerPercent.contentEquals(upperPercent) then forms.addOne(lowerPercent)
    val rfcJson      = jsonEscaped(secret, escapeHtml = false, upperHex = false)
    if !rfcJson.contentEquals(secret) then forms.addOne(rfcJson)
    if hasJsonHtmlChar(secret) then
      val htmlLower = jsonEscaped(secret, escapeHtml = true, upperHex = false)
      forms.addOne(htmlLower)
      val htmlUpper = jsonEscaped(secret, escapeHtml = true, upperHex = true)
      if !htmlUpper.contentEquals(htmlLower) then forms.addOne(htmlUpper)
    forms.result()

  private def jsonEscaped(value: String, escapeHtml: Boolean, upperHex: Boolean): String =
    val first = firstJsonEscapable(value, escapeHtml)
    if first < 0 then value
    else
      val builder                                      = JStringBuilder(value.length + 8)
      builder.append(value, 0, first).discard
      @tailrec def appendJsonEscaped(index: Int): Unit =
        if index < value.length then
          appendJsonChar(builder, value.charAt(index), escapeHtml, upperHex)
          appendJsonEscaped(index + 1)
      appendJsonEscaped(first)
      builder.toString

  private def appendJsonChar(
      builder: JStringBuilder,
      char: Char,
      escapeHtml: Boolean,
      upperHex: Boolean,
  ): Unit =
    char match
      case '\\'              => builder.append("\\\\").discard
      case '"'               => builder.append("\\\"").discard
      case '<' if escapeHtml => builder.append(if upperHex then "\\u003C" else "\\u003c").discard
      case '>' if escapeHtml => builder.append(if upperHex then "\\u003E" else "\\u003e").discard
      case '&' if escapeHtml => builder.append("\\u0026").discard
      case _                 => builder.append(char).discard

  private def firstJsonEscapable(value: String, escapeHtml: Boolean): Int =
    @tailrec def scanJsonEscapable(index: Int): Int =
      if index >= value.length then -1
      else if isJsonEscapable(value.charAt(index), escapeHtml) then index
      else scanJsonEscapable(index + 1)
    scanJsonEscapable(0)

  private def isJsonEscapable(char: Char, escapeHtml: Boolean): Boolean =
    char match
      case '\\' | '"'       => true
      case '<'  | '>' | '&' => escapeHtml
      case _ => false

  private def hasJsonHtmlChar(value: String): Boolean =
    @tailrec def scanJsonHtml(index: Int): Boolean =
      if index >= value.length then false
      else
        value.charAt(index) match
          case '<' | '>' | '&' => true
          case _ => scanJsonHtml(index + 1)
    scanJsonHtml(0)

  private def lowerPercentHex(encoded: String): String =
    val builder                                 = JStringBuilder(encoded.length)
    @tailrec def lowerHexLoop(index: Int): Unit =
      if index < encoded.length then
        encoded.charAt(index) match
          case '%' if index + 2 < encoded.length =>
            builder
              .append('%')
              .append(lowerAsciiHex(encoded.charAt(index + 1)))
              .append(lowerAsciiHex(encoded.charAt(index + 2)))
              .discard
            lowerHexLoop(index + 3)
          case char                              =>
            builder.append(char).discard
            lowerHexLoop(index + 1)
    lowerHexLoop(0)
    builder.toString

  private def lowerAsciiHex(char: Char): Char =
    if char >= 'A' && char <= 'F' then (char + ('a' - 'A')).toChar else char
