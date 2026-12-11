package com.worxbend.codeberg4s

/** The one copy of the check every multipart upload applies to the file name it writes into a `Content-Disposition`
  * header.
  *
  * A quotation mark closes the `filename="…"` parameter and a carriage return or newline ends the header line outright,
  * so either would let a caller-supplied file name inject a header of its own into the multipart body. That is a
  * request-smuggling boundary, which is why the check runs in the smart constructors a caller cannot bypass rather than
  * at the transport.
  */
private[codeberg4s] object MultipartFileName:

  private val Field: String     = "fileName"
  private val Forbidden: String = "\"\r\n"

  /** Rejects a non-padding control character anywhere in the raw `value`, then trims and rejects a blank result, a
    * quotation mark, a carriage return or a newline, and any remaining control character, in that order. `/` is
    * allowed: the name is a quoted header parameter, not a path segment.
    *
    * @return
    *   the trimmed name, or a [[ValidationError]] on the `"fileName"` field
    */
  def from(value: String): Either[ValidationError, String] =
    TrimmedText
      .nonBlank(Field, value)
      .flatMap { trimmed =>
        if trimmed.exists(Forbidden.contains) then
          Left(ValidationError(Field, "must not contain a quotation mark or a line break"))
        else TrimmedText.rejectControl(Field, trimmed)
      }
