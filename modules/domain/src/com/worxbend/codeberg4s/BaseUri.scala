package com.worxbend.codeberg4s

import scala.annotation.tailrec

/** The root of a Forgejo API v1 deployment, for example `https://codeberg.org/api/v1`.
  *
  * The base URI is configuration, not a constant: the same client must work against codeberg.org and against any
  * self-hosted Forgejo instance. Values are normalised without a trailing slash so that request building can join
  * segments with a single `/` and never produce `//`.
  */
opaque type BaseUri = String

object BaseUri:

  /** The public Codeberg deployment, used when [[CodebergConfig.apply]] is given only an [[auth.Auth]]. */
  val Codeberg: BaseUri = "https://codeberg.org/api/v1"

  private val HttpPrefix: String    = "http://"
  private val HttpsPrefix: String   = "https://"
  private val NoHostMessage: String = "must have a host after the scheme"

  /** Parses a base URI.
    *
    * Accepts an absolute `http://` or `https://` URI with something after the scheme, trims surrounding whitespace and
    * removes any trailing slashes. Rejects an empty or blank value, a value carrying a non-padding control character
    * (even at either end, where the trim would otherwise have removed it; padding — tab, LF, VT, FF and CR — is
    * trimmed), a scheme this library cannot speak, a scheme with no host (including a whitespace-only host or a port
    * without a host), embedded whitespace anywhere in the URI, and — because a base URI is prefixed to every rendered
    * URI, and every rendered URI can reach a log file — user information before the host, a query string and a
    * fragment.
    *
    * A rejection message never repeats the offending value: user information is a credential, and reporting it would
    * put it exactly where this validation exists to keep it out of.
    *
    * @return
    *   the normalised URI, or a [[ValidationError]] on the `"baseUri"` field
    */
  def from(value: String): Either[ValidationError, BaseUri] =
    TrimmedText.from("baseUri", value).flatMap: trimmed =>
      schemeOf(trimmed) match
        case None         => Left(invalid("must start with http:// or https://"))
        case Some(scheme) => validateAfterScheme(trimmed, scheme)

  private def validateAfterScheme(trimmed: String, scheme: String): Either[ValidationError, BaseUri] =
    val normalised = stripTrailingSlashes(trimmed)
    if normalised.length <= scheme.length then Left(invalid(NoHostMessage))
    else
      val authority         = authorityOf(normalised, scheme)
      val strippedAuthority = authority.stripLeading()
      if authority.contains('@') then Left(invalid("must not carry user information before the host"))
      else if normalised.contains('?') then Left(invalid("must not carry a query string"))
      else if normalised.contains('#') then Left(invalid("must not carry a fragment"))
      else if strippedAuthority.isEmpty || strippedAuthority.startsWith(":") then Left(invalid(NoHostMessage))
      else if normalised.exists(_.isWhitespace) then Left(invalid("must not contain whitespace"))
      else Right(normalised)

  private def stripTrailingSlashes(value: String): String =
    value.substring(0, value.lastIndexWhere(isNotSlash) + 1)

  private def isNotSlash(char: Char): Boolean =
    char match
      case '/' => false
      case _   => true

  private def schemeOf(value: String): Option[String] =
    if value.startsWith(HttpsPrefix) then Some(HttpsPrefix)
    else if value.startsWith(HttpPrefix) then Some(HttpPrefix)
    else None

  /** Strips leading and trailing ASCII control/space (`<= ' '`) and Unicode whitespace (`Char.isWhitespace`), so
    * credential detection handles both `\u0000`-prefixed values and Unicode padding such as `\u2003` or `\u3000`.
    */
  private[codeberg4s] def stripPadding(value: String): String =
    val length = value.length

    @tailrec def findStart(index: Int): Int =
      if index >= length then length
      else if isTrimmedPadding(value.charAt(index)) then findStart(index + 1)
      else index

    val start = findStart(0)
    if start >= length then ""
    else
      @tailrec def findEnd(index: Int): Int =
        if index < start then start - 1
        else if isTrimmedPadding(value.charAt(index)) then findEnd(index - 1)
        else index

      val end = findEnd(length - 1)
      if start <= 0 && end >= length - 1 then value
      else value.substring(start, end + 1)

  /** Whether a URI value with a `<scheme>://...` or scheme-relative (`//...`) authority carries user information before
    * the host.
    *
    * The same check [[com.worxbend.codeberg4s.repositories.hooks.HookConfig]] uses before it stores a webhook URL: a
    * rendered value can reach a log, and user information is a credential.
    */
  private[codeberg4s] def carriesUserInfo(value: String): Boolean =
    val trimmed = stripPadding(value)
    val start   = authorityStart(trimmed)
    if start < 0 then false
    else
      val end = authorityEnd(trimmed, start)
      val at  = trimmed.indexOf('@', start)
      at >= 0 && at < end

  /** Index where a URI authority starts after `//` or `<scheme>://`, or `-1` when `value` has neither. */
  private[codeberg4s] def authorityStart(value: String): Int =
    if value.startsWith("//") then 2
    else
      val schemeEnd = value.indexOf("://")
      if schemeEnd > 0 && isValidScheme(value, schemeEnd) then schemeEnd + 3
      else -1

  /** Whether an already-trimmed `value` begins with `//`, `http://`, or `https://` (ASCII case-insensitive). */
  private[codeberg4s] def isHttpOrRelativeScheme(value: String): Boolean =
    value.startsWith("//") || schemeOf(WireVocabulary.asciiLowerCase(value.take(HttpsPrefix.length))).isDefined

  /** The index at which the authority ends: the first `/`, `?` or `#` at or after `start`, or `value.length`. */
  private[codeberg4s] def authorityEnd(value: String, start: Int): Int =
    val boundary = value.indexWhere(endsAuthority, start)
    if boundary < 0 then value.length else boundary

  /** The authority: the run between the scheme and the first `/`, `?` or `#`.
    *
    * User information and a missing host are judged on this run alone. An `@` further along is an ordinary path
    * character, as in `https://forge.example/api/v1/@me`; an empty run or one starting with a port, as in
    * `https:///api/v1` or `http://:3000/api/v1`, has no host.
    */
  private def authorityOf(value: String, scheme: String): String =
    value.substring(scheme.length, authorityEnd(value, scheme.length))

  private def isValidScheme(value: String, end: Int): Boolean =
    @tailrec def restValid(index: Int): Boolean =
      if index >= end then true
      else if isSchemeContinuation(value.charAt(index)) then restValid(index + 1)
      else false
    end > 0 && isAsciiAlpha(value.charAt(0)) && restValid(1)

  private def isAsciiAlpha(char: Char): Boolean = (char >= 'a' && char <= 'z') || (char >= 'A' && char <= 'Z')

  private def isSchemeContinuation(char: Char): Boolean =
    isAsciiAlpha(char) || (char >= '0' && char <= '9') ||
    (char match
      case '+' | '-' | '.' => true
      case _ => false)

  private def isTrimmedPadding(char: Char): Boolean =
    char <= ' ' || char.isWhitespace

  private def endsAuthority(char: Char): Boolean =
    char match
      case '/' | '?' | '#' => true
      case _ => false

  private def invalid(message: String): ValidationError =
    ValidationError("baseUri", message)

  extension (uri: BaseUri)

    /** The normalised URI as a string, without a trailing slash. */
    def value: String = uri
