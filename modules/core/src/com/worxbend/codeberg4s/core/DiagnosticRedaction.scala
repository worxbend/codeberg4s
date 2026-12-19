package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.auth.Auth
import com.worxbend.codeberg4s.syntax.discard
import com.worxbend.codeberg4s.{DiagnosticText, TransportCause}

import scala.annotation.tailrec

import java.lang.StringBuilder as JStringBuilder
import java.nio.charset.StandardCharsets
import java.util.Base64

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
      val firstMatch = DiagnosticRedaction.nextMatchStart(value, matches, 0, limit)
      if firstMatch < 0 then DiagnosticText.prefix(value, limit)
      else
        val result                                           = JStringBuilder(limit)
        val nextPositions                                    =
          if matches.size > 1 then Array.fill(matches.size)(-2) else DiagnosticRedaction.EmptyPositions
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
                else DiagnosticRedaction.nextMatchStart(value, matches, spanEnd, limit)
              append(spanEnd, nextStart)
        append(0, firstMatch)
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
    val secrets                   = rawSecrets.filter(_.nonEmpty).flatMap(withPercentEncoded).distinct
    new DiagnosticRedaction(
      secrets,
      (secrets ++ headerEdges.filter(_.nonEmpty).flatMap(withPercentEncoded)).distinct,
    )

  /** Shared empty array used by single-pattern scrubs so they allocate no cache. */
  private val EmptyPositions: Array[Int] = Array.emptyIntArray

  // Non-empty elements are guaranteed by `DiagnosticRedaction.apply`.
  private def nextMatchStart(value: String, matches: Vector[String], from: Int, limit: Int): Int =
    findEarliestMatch(value, matches, EmptyPositions, from, limit)

  /** Multi-pattern next-match lookup backed by a per-call cache (`-2` unqueried, `-1` absent in `[..., limit)`). */
  private def nextMatchStartCached(
      value: String,
      matches: Vector[String],
      nextPositions: Array[Int],
      from: Int,
      limit: Int,
  ): Int =
    findEarliestMatch(value, matches, nextPositions, from, limit)

  private def findEarliestMatch(
      value: String,
      matches: Vector[String],
      nextPositions: Array[Int],
      from: Int,
      limit: Int,
  ): Int =
    val useCache                                           = nextPositions.nonEmpty
    @tailrec def loop(matchIndex: Int, earliest: Int): Int =
      if matchIndex >= matches.size || (earliest >= 0 && earliest <= from) then earliest
      else
        val found        =
          if useCache then cachedIndexOf(value, matches(matchIndex), nextPositions, matchIndex, from, limit)
          else boundedIndexOf(value, matches(matchIndex), from, limit)
        val nextEarliest =
          if found >= 0 && (earliest < 0 || found < earliest) then found
          else earliest
        loop(matchIndex + 1, nextEarliest)
    loop(0, -1)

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
    @tailrec def loop(cursor: Int, end: Int): Int =
      if cursor >= end || end >= limit then end
      else loop(cursor + 1, math.max(end, maxMatchEnd(value, matches, cursor)))
    loop(start + 1, maxMatchEnd(value, matches, start))

  private def maxMatchEnd(value: String, matches: Vector[String], index: Int): Int =
    @tailrec def loop(matchIndex: Int, end: Int): Int =
      if matchIndex >= matches.size then end
      else
        val secret  = matches(matchIndex)
        val nextEnd = if value.startsWith(secret, index) then math.max(end, index + secret.length) else end
        loop(matchIndex + 1, nextEnd)
    loop(0, index)

  private def containsAny(text: String, matches: Vector[String]): Boolean =
    @tailrec def loop(index: Int): Boolean =
      if index >= matches.size then false
      else if text.contains(matches(index)) then true
      else loop(index + 1)
    loop(0)

  private def withPercentEncoded(secret: String): Vector[String] =
    val upper = Redaction.percentEncode(secret)
    if upper.contentEquals(secret) then Vector(secret)
    else
      val lower = lowerPercentHex(upper)
      if lower.contentEquals(upper) then Vector(secret, upper)
      else Vector(secret, upper, lower)

  private def lowerPercentHex(encoded: String): String =
    val builder                         = JStringBuilder(encoded.length)
    @tailrec def loop(index: Int): Unit =
      if index < encoded.length then
        encoded.charAt(index) match
          case '%' if index + 2 < encoded.length =>
            builder
              .append('%')
              .append(lowerAsciiHex(encoded.charAt(index + 1)))
              .append(lowerAsciiHex(encoded.charAt(index + 2)))
              .discard
            loop(index + 3)
          case char                              =>
            builder.append(char).discard
            loop(index + 1)
    loop(0)
    builder.toString

  private def lowerAsciiHex(char: Char): Char =
    if char >= 'A' && char <= 'F' then (char + ('a' - 'A')).toChar else char
