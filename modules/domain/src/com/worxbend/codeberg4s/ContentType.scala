package com.worxbend.codeberg4s

/** Validation shared by HTTP header values this library writes onto the wire.
  *
  * This is a security boundary, not a convenience. A media type, `User-Agent`, or `Authorization` token reaches the
  * wire as the value of an HTTP header — for an upload, the header of the multipart part itself — and an HTTP header
  * value ends at the first carriage return or newline. A value carrying one would close that header early and let
  * everything after it be read as headers of the caller's choosing, or as the start of a part the caller was never
  * offered. That is header injection, and the only reliable place to stop it is before the value becomes bytes.
  *
  * '''It lives in the root package for the reason [[PathSegment]] does''': a rule that only one package can reach gets
  * copied into the packages that cannot, and copies drift. [[com.worxbend.codeberg4s.issues.UploadAttachment]] and
  * [[com.worxbend.codeberg4s.repositories.publishing.UploadAsset]] call [[from]], while [[UserAgent.from]] and
  * [[com.worxbend.codeberg4s.auth.ApiToken.from]] call [[headerValue]] directly — each giving a caller a named
  * [[ValidationError]] before any request exists. The sttp adapter calls [[isSafe]] a second time on the exact string
  * it is about to write. The two are not redundant: the domain check is the one a caller can act on, and the transport
  * check is the last point at which the value is still a Scala `String` rather than wire bytes.
  */
private[codeberg4s] object ContentType:

  /** Whether `value` can be written verbatim as a header value.
    *
    * True when `value` holds at least one non-blank character under [[TrimmedText.isBlankText]] (rejecting ASCII
    * padding/controls as well as Unicode whitespace and space separators such as `U+00A0`, `U+2007`, and `U+202F`) and
    * no control character. Carriage return and newline are control characters, so the injection case falls out of the
    * general rule rather than needing a clause of its own. Non-Latin-1 characters are allowed here so UTF-8 multipart
    * filenames remain accepted.
    */
  def isSafe(value: String): Boolean = !TrimmedText.isBlankText(value) && !value.exists(_.isControl)

  /** Trims `value` and accepts it only when the result is safe to write as an HTTP header value.
    *
    * Runs [[TrimmedText.from]] to reject hard controls on the raw value, trim surrounding ASCII padding, and reject
    * remaining controls; then rejects Unicode-blank values via [[TrimmedText.rejectUnicodeBlank]] (covering both
    * Unicode whitespace and space separators such as `U+00A0`, `U+2007`, and `U+202F`) with `"must not be blank"` and
    * rejects any non-Latin-1 character (`> 0xFF`) with `"must contain only Latin-1 characters"`. The returned
    * [[ValidationError]] never echoes `value`.
    *
    * @param field
    *   the field name to report in a [[ValidationError]], for example `"mediaType"`, `"userAgent"`, or `"apiToken"`
    * @return
    *   the trimmed header value, or a [[ValidationError]] naming `field`
    */
  private[codeberg4s] def headerValue(field: String, value: String): Either[ValidationError, String] =
    TrimmedText
      .from(field, value)
      .flatMap(TrimmedText.rejectUnicodeBlank(field, _))
      .flatMap: trimmed =>
        if trimmed.exists(_ > 0xFF) then Left(ValidationError(field, "must contain only Latin-1 characters"))
        else Right(trimmed)

  /** Trims `value` and accepts it only when the result is safe to write as a `Content-Type` header value.
    *
    * Delegates to [[headerValue]]: a control character other than padding (tab, LF, VT, FF, CR) is rejected anywhere,
    * at either end included, because `String.trim` would otherwise delete it and hand back a value the caller never
    * wrote. Padding around the value is trimmed, so a media type read out of a file with its trailing newline is
    * accepted as its trimmed form. A control character the trim does not reach is a rejection, which is the case that
    * matters: `text/plain\r\nX-Injected: 1` has the injection in the middle. A value of Unicode whitespace or space
    * separators only, such as `U+2003`, `U+00A0`, `U+2007`, or `U+202F`, is rejected as blank, and any non-Latin-1
    * character (`> 0xFF`) is rejected.
    *
    * @param field
    *   the field name to report in a [[ValidationError]], for example `"mediaType"`
    * @return
    *   the trimmed media type, or a [[ValidationError]] naming `field`
    */
  def from(field: String, value: String): Either[ValidationError, String] =
    headerValue(field, value)
