package com.worxbend.codeberg4s

/** The one copy of the rule every trimmed, free-text smart constructor applies: reject a control character on the raw
  * value, then trim, then reject a blank result.
  *
  * The order is the point, for the same reason [[PathSegment]] gives: a control character is rejected, not repaired.
  * `String.trim` removes every character up to `U+0020`, `U+0000`..`U+001F` included, so trimming first would turn
  * `"\u0000codeberg4s"` into `"codeberg4s"` and hand back a value the caller never wrote. Only the padding controls -
  * tab, LF, VT, FF and CR - are trimmed away; an internal one is caught by [[rejectControl]]. The separators
  * `U+001C`..`U+001F` count as hard controls even though Java calls them whitespace.
  */
private[codeberg4s] object TrimmedText:

  private val ControlMessage: String = "must not contain a control character"
  private val BlankMessage: String   = "must not be blank"

  /** The control characters that count as padding: tab, LF, VT, FF and CR. */
  private val Padding: String = "\t\n\u000b\f\r"

  /** Rejects a non-padding control character anywhere in the raw `value`, then trims it and rejects a blank result.
    *
    * Caller-specific checks follow it; [[from]] adds the rejection of any remaining control character.
    *
    * @param field
    *   the field name to report in a [[ValidationError]]
    */
  def nonBlank(field: String, value: String): Either[ValidationError, String] =
    rejectHardControl(field, value).flatMap(trimNonBlank(field, _))

  /** Rejects the raw, untrimmed `value` if [[hasHardControl]] holds for it, and otherwise returns it unchanged. */
  def rejectHardControl(field: String, raw: String): Either[ValidationError, String] =
    if hasHardControl(raw) then Left(ValidationError(field, ControlMessage))
    else Right(raw)

  /** Trims `value` and rejects a blank result, refusing a non-padding control character only where the trim would
    * delete it.
    *
    * For Markdown bodies: an interior control (an `ESC` in pasted terminal output, say) is the caller's content and is
    * kept, but one at either edge would be silently dropped by `String.trim`, so it is rejected like everywhere else.
    *
    * @param field
    *   the field name to report in a [[ValidationError]]
    */
  def nonBlankBody(field: String, value: String): Either[ValidationError, String] =
    if trimmedAway(value).exists(isHardControl) then Left(ValidationError(field, ControlMessage))
    else trimNonBlank(field, value)

  /** Rejects an already-trimmed value that still carries any control character, whitespace controls included. */
  def rejectControl(field: String, trimmed: String): Either[ValidationError, String] =
    if trimmed.exists(_.isControl) then Left(ValidationError(field, ControlMessage))
    else Right(trimmed)

  /** Trims `value` and accepts it only if it is not blank and carries no control character, before or after the trim. */
  def from(field: String, value: String): Either[ValidationError, String] =
    nonBlank(field, value).flatMap(rejectControl(field, _))

  /** True if `value` carries a control character that trimming would not remove anyway.
    *
    * This runs '''before''' the trim, and it is the reason `PathSegment.from("owner", "U+0001 forgejo")` or
    * `ApiToken.from("U+0001 token")` is a `Left` rather than a trimmed `Right`. Trimming first would have thrown the
    * `U+0001` away and handed back a value the caller never wrote, while the compile-time rule in [[SegmentLiteral]]
    * refuses the same literal outright — the two halves of one rule disagreeing about a security check.
    *
    * The padding controls (tab, LF, VT, FF, CR) are deliberately excluded, so ordinary padding such as a trailing
    * newline is still trimmed away exactly as before; an '''internal''' `\n` is still caught by the check that runs
    * after the trim. The separators `U+001C`..`U+001F` are not padding and count as hard, even though
    * `Character.isWhitespace` is true for them.
    */
  def hasHardControl(value: String): Boolean =
    value.exists(isHardControl)

  private def isHardControl(character: Char): Boolean =
    character.isControl && !Padding.contains(character)

  /** The characters `String.trim` deletes: every leading and every trailing one up to `U+0020`. */
  private def trimmedAway(value: String): Iterator[Char] =
    value.iterator.takeWhile(_ <= ' ') ++ value.reverseIterator.takeWhile(_ <= ' ')

  private def trimNonBlank(field: String, value: String): Either[ValidationError, String] =
    val trimmed = value.trim
    if trimmed.isEmpty then Left(ValidationError(field, BlankMessage))
    else Right(trimmed)
