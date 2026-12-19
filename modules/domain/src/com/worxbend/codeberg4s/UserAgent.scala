package com.worxbend.codeberg4s

/** The `User-Agent` header this client sends.
  *
  * Forgejo instances use it to attribute traffic, and some deployments reject requests without one, so it is required
  * configuration rather than an option. Control characters are rejected because a `\r` or `\n` in a header value is a
  * response-splitting vector.
  */
opaque type UserAgent = String

object UserAgent:

  /** The value used when [[CodebergConfig.apply]] is given only an [[auth.Auth]]. */
  val Default: UserAgent = "codeberg4s"

  /** Parses a user agent.
    *
    * Trims surrounding whitespace. Rejects an empty or blank value (including Unicode whitespace and space separators
    * such as `U+2003`, `U+00A0`, `U+2007`, and `U+202F`), any value containing a control character, and any value
    * containing a non-Latin-1 character (`> 0xFF`). A control character other than padding is rejected even at either
    * end; padding (tab, LF, VT, FF, CR) at the edges is trimmed away, as `TrimmedText` describes.
    *
    * @return
    *   the trimmed value, or a [[ValidationError]] on the `"userAgent"` field
    */
  def from(value: String): Either[ValidationError, UserAgent] =
    ContentType.headerValue("userAgent", value)

  extension (agent: UserAgent)

    /** The header value as a string. */
    def value: String = agent
