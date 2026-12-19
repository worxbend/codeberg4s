package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.BaseUri
import com.worxbend.codeberg4s.syntax.discard

import scala.annotation.tailrec

import java.lang.StringBuilder as JStringBuilder
import java.nio.charset.StandardCharsets
import java.util.Locale

/** Renders a request in a form that is safe to show a human.
  *
  * Every URI that reaches a [[com.worxbend.codeberg4s.CallContext]], and therefore every URI that can appear in an
  * error message, a telemetry callback or an application's log, comes from here. That makes this object a security
  * boundary rather than a formatting helper: if a credential can survive [[Redaction.uri]], it can reach a log file.
  *
  * Forgejo accepts a token as a query parameter as well as in a header. This library never sends one that way, but a
  * caller can add an arbitrary query parameter, so the sensitive names are masked on the way out regardless.
  */
object Redaction:

  /** The constant that replaces credential material. Never percent-encoded, so it stays readable. */
  val Mask: String = "***"

  /** Query parameter names whose value is credential material, compared case-insensitively.
    *
    * `sudo` is included because it names the account a request impersonates, which is as sensitive as the token that
    * authorises the impersonation.
    */
  val SensitiveQueryParameters: Set[String] = Set("token", "access_token", "private_token", "password", "sudo")

  /** Header names whose value is credential material, compared case-insensitively.
    *
    * `sudo` names the account a request impersonates, masked for the same reason as the `sudo` query parameter.
    * `x-forgejo-otp` carries a one-time password, and `x-gitea-otp` is its Gitea-era spelling.
    */
  val SensitiveHeaders: Set[String] =
    Set("authorization", "proxy-authorization", "cookie", "set-cookie", "sudo", "x-forgejo-otp", "x-gitea-otp")

  /** Renders a request URI with every component percent-encoded and every credential masked.
    *
    * Path segments and query values are encoded per RFC 3986: only `A-Z`, `a-z`, `0-9`, `-`, `.`, `_` and `~` survive
    * literally, everything else becomes the uppercase percent-encoding of its UTF-8 bytes. A segment containing `/`
    * therefore cannot forge a path even if a validated identifier ever let one through.
    *
    * The value of a parameter named in [[SensitiveQueryParameters]] is replaced by [[Mask]] and never encoded, so the
    * result shows `?token=***` rather than an encoded secret.
    *
    * The base URI is not trusted to be clean. `com.worxbend.codeberg4s.BaseUri.from` rejects one carrying
    * `user:password@`, a query or a fragment, but this method takes a plain `String` and a test fake can pass anything
    * at all, so those three parts are removed here as well. Without that, a password in a hand-built base URI would be
    * copied into every rendered URI, and therefore into every error and every telemetry event.
    *
    * @param baseUri
    *   the API root, expected to be normalised without a trailing slash
    * @param path
    *   unencoded path segments, in order; an empty list renders just the base URI
    * @param query
    *   query parameters in order, keys may repeat
    */
  def uri(baseUri: String, path: List[String], query: List[(String, String)]): String =
    val builder = JStringBuilder(baseUri.length + 32)
    appendSafeBase(builder, baseUri)
    appendPath(builder, path)
    appendQuery(builder, query)
    builder.toString

  /** Strips the parts of a base URI that must never be rendered: the `user:password@` prefix of the authority, and
    * anything from the first `?` or `#`.
    *
    * User information is removed first, from the raw value, so a `?` or `#` inside a password cannot cut the value
    * before its `@` and leave the credential behind. The trade-off: a path-less value with an `@` in its query, such as
    * `https://forge.example?x=a@b`, renders as `https://b`. That is wrong but leaks nothing, which is the right
    * direction to fail for a credential boundary.
    */
  private[core] def appendSafeBase(builder: JStringBuilder, baseUri: String): Unit =
    val start = authorityStart(baseUri)
    if start < 0 then appendBeforeTail(builder, baseUri, 0, baseUri.length)
    else
      val prefixTail = findTail(baseUri, 0, start)
      if prefixTail >= 0 then builder.append(baseUri, 0, prefixTail).discard
      else
        val end = baseUri.indexOf('/', start)
        val at  = baseUri.lastIndexOf('@', (if end < 0 then baseUri.length else end) - 1)
        if at < start then appendBeforeTail(builder, baseUri, 0, baseUri.length)
        else
          builder.append(baseUri, 0, start).discard
          appendBeforeTail(builder, baseUri, at + 1, baseUri.length)

  private def authorityStart(baseUri: String): Int =
    val first = skipLeadingPadding(baseUri, 0)
    if baseUri.startsWith(SchemeRelativeMarker, first) then first + SchemeRelativeMarker.length
    else
      val marker = baseUri.indexOf(AuthorityMarker)
      if marker < 0 then -1 else marker + AuthorityMarker.length

  @tailrec
  private def skipLeadingPadding(value: String, index: Int): Int =
    if index >= value.length || !BaseUri.isTrimmedPadding(value.charAt(index)) then index
    else skipLeadingPadding(value, index + 1)

  private def appendBeforeTail(builder: JStringBuilder, value: String, from: Int, limit: Int): Unit =
    val tail = findTail(value, from, limit)
    val end  = if tail < 0 then limit else tail
    if end > from then builder.append(value, from, end).discard

  @tailrec
  private def findTail(value: String, index: Int, limit: Int): Int =
    if index >= limit then -1
    else
      val char = value.charAt(index)
      if startsTail(char) then index
      else findTail(value, index + 1, limit)

  private def startsTail(char: Char): Boolean =
    char match
      case '?' | '#' => true
      case _ => false

  /** What separates a scheme from an authority; the authority is where user information can hide. */
  private val AuthorityMarker: String = "://"

  /** What introduces a scheme-relative authority (RFC 3986 §4.2), where user information can also hide. */
  private val SchemeRelativeMarker: String = "//"

  /** Masks the value of every credential-carrying header, keeping order and every other header untouched.
    *
    * Nothing in this library puts an `Authorization` header into a [[CodebergRequest]] — the transport adds it — but a
    * telemetry implementation that wants to show the headers it sent goes through here first.
    */
  def headers(entries: List[(String, String)]): List[(String, String)] =
    maskEntries(entries, isSensitiveHeader)

  /** Masks the value of every credential-carrying query parameter, keeping order and every other parameter untouched. */
  private[core] def queryParameters(entries: List[(String, String)]): List[(String, String)] =
    maskEntries(entries, isSensitiveParameter)

  /** Masks every value of every credential-carrying header in a header map, keeping non-sensitive entries and value
    * counts intact.
    */
  private[core] def headerMap(entries: Map[String, List[String]]): Map[String, List[String]] =
    entries.transform((name, values) => if isSensitiveHeader(name) then values.map(_ => Mask) else values)

  private def maskEntries(
      entries: List[(String, String)],
      isSensitive: String => Boolean,
  ): List[(String, String)] =
    entries.map((name, value) => (name, if isSensitive(name) then Mask else value))

  private[core] def isSensitiveHeader(name: String): Boolean =
    SensitiveHeaders.contains(name.toLowerCase(Locale.ROOT))

  private[core] def isSensitiveParameter(name: String): Boolean =
    SensitiveQueryParameters.contains(name.toLowerCase(Locale.ROOT))

  @tailrec
  private[core] def appendPath(builder: JStringBuilder, remaining: List[String]): Unit =
    remaining match
      case Nil             => ()
      case segment :: rest =>
        builder.append('/').discard
        appendPercentEncoded(builder, segment)
        appendPath(builder, rest)

  private[core] def appendQuery(builder: JStringBuilder, query: List[(String, String)]): Unit =
    @tailrec def loop(remaining: List[(String, String)]): Unit =
      remaining match
        case Nil                   => ()
        case (name, value) :: rest =>
          builder.append('&').discard
          appendQueryEntry(builder, name, value)
          loop(rest)

    query match
      case Nil                   => ()
      case (name, value) :: rest =>
        builder.append('?').discard
        appendQueryEntry(builder, name, value)
        loop(rest)

  private def appendQueryEntry(builder: JStringBuilder, name: String, value: String): Unit =
    appendPercentEncoded(builder, name)
    builder.append('=').discard
    if isSensitiveParameter(name) then builder.append(Mask).discard
    else appendPercentEncoded(builder, value)

  /** The uppercase hex alphabet, indexed by nibble. A `String` rather than an `Array[Char]` so that the lookup table
    * cannot be mutated by anything holding a reference to it.
    */
  private val HexDigits: String = "0123456789ABCDEF"

  /** Percent-encodes `value` per RFC 3986 into one buffer.
    *
    * Every octet is appended to a single [[java.lang.StringBuilder]] rather than turned into its own `String` first.
    * The result is character-for-character what a per-octet `map(...).mkString` produces; only the allocation count
    * differs, and this runs on every path segment and every query value of every attempt of every call.
    */
  private[core] def percentEncode(value: String): String =
    if allUnreserved(value, 0) then value
    else
      val encoded = JStringBuilder(value.length)
      appendOctets(encoded, value)
      encoded.toString

  private[core] def appendPercentEncoded(target: JStringBuilder, value: String): Unit =
    if allUnreserved(value, 0) then target.append(value).discard
    else appendOctets(target, value)

  private def appendOctets(target: JStringBuilder, value: String): Unit =
    val octets                          = value.getBytes(StandardCharsets.UTF_8)
    @tailrec def loop(index: Int): Unit =
      if index < octets.length then
        appendEncoded(target, octets(index))
        loop(index + 1)
    loop(0)

  @tailrec
  private def allUnreserved(value: String, index: Int): Boolean =
    if index >= value.length then true
    else if isUnreserved(value.charAt(index)) then allUnreserved(value, index + 1)
    else false

  /** Appends one UTF-8 octet: literally when it is unreserved, otherwise as `%` and two uppercase hex digits. */
  private def appendEncoded(target: JStringBuilder, byte: Byte): Unit =
    val octet = byte & 0xFF
    if isUnreserved(octet.toChar) then target.append(octet.toChar).discard
    else target.append('%').append(HexDigits(octet >> 4)).append(HexDigits(octet & 0x0F)).discard

  /** Whether `char` is RFC 3986 unreserved.
    *
    * The four punctuation marks are matched literally rather than looked for inside a `"-._~"` string, so deciding a
    * character costs a comparison instead of a scan. A `match` rather than `==` because the build's Scalafix
    * configuration bans universal equality, and rather than `.equals` because that would box the `Char`.
    */
  private def isUnreserved(char: Char): Boolean =
    (char >= 'a' && char <= 'z') ||
    (char >= 'A' && char <= 'Z') ||
    (char >= '0' && char <= '9') ||
    (char match
      case '-' | '.' | '_' | '~' => true
      case _ => false)
