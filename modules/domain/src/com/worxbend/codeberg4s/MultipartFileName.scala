package com.worxbend.codeberg4s

/** The one copy of the check every multipart upload applies to the file name it writes into a `Content-Disposition`
  * header.
  *
  * A quotation mark closes the `filename="…"` parameter and a carriage return or newline ends the header line outright,
  * so either would let a caller-supplied file name inject a header of its own into the multipart body. That is a
  * request-smuggling boundary. The check runs in the upload smart constructors, so a caller sees a named field error
  * before a request exists; the transport repeats a coarser form of it as defence in depth for a hand-built
  * `RequestBody.Multipart`.
  */
private[codeberg4s] object MultipartFileName:

  private val Field: String = "fileName"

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
      .flatMap: trimmed =>
        if trimmed.exists(isForbidden) then
          Left(ValidationError(Field, "must not contain a quotation mark or a line break"))
        else
          TrimmedText
            .rejectControl(Field, trimmed)
            .filterOrElse(ContentType.isSafe, ValidationError(Field, "must not be blank"))

  private def isForbidden(char: Char): Boolean =
    char match
      case '"' | '\r' | '\n' => true
      case _ => false
