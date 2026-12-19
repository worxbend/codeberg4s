package com.worxbend.codeberg4s

/** Surrogate-safe diagnostic text bounding and non-blank exception message extraction shared across modules. */
private[codeberg4s] object DiagnosticText:

  val Ellipsis: String = "..."

  /** Returns the largest prefix length `<= maxChars` (at least 0) that does not split a UTF-16 surrogate pair at the
    * cut boundary. Returns `value.length` when `value` already fits within `maxChars`.
    */
  def prefixLength(value: String, maxChars: Int): Int =
    if maxChars <= 0 || value.isEmpty then 0
    else if value.length <= maxChars then value.length
    else if Character.isHighSurrogate(value.charAt(maxChars - 1)) then maxChars - 1
    else maxChars

  /** Truncates `value` to at most `maxChars` UTF-16 code units without splitting a surrogate pair at the cut boundary.
    * Returns `value` itself when `maxChars > 0` and `value` already fits within `maxChars`.
    */
  def prefix(value: String, maxChars: Int): String =
    if maxChars <= 0 then ""
    else if value.length <= maxChars then value
    else value.substring(0, prefixLength(value, maxChars))

  /** Truncates `value` to at most `maxChars` prefix characters and appends `"..."` when `maxChars > 0` and
    * `value.length > maxChars`. Returns `""` when `maxChars <= 0`.
    */
  def bound(value: String, maxChars: Int): String =
    if maxChars <= 0 then ""
    else if value.length <= maxChars then value
    else s"${prefix(value, maxChars)}$Ellipsis"

  /** Truncates `value` so that the result (including `"..."` when truncated) is at most `maxTotalChars` characters. */
  def boundTotal(value: String, maxTotalChars: Int): String =
    if maxTotalChars <= 0 then ""
    else if value.length <= maxTotalChars then value
    else if maxTotalChars <= Ellipsis.length then prefix(Ellipsis, maxTotalChars)
    else s"${prefix(value, maxTotalChars - Ellipsis.length)}$Ellipsis"

  /** Returns `error.getMessage` when non-null and non-blank (including Unicode whitespace and space separators),
    * otherwise `error.getClass.getName`.
    */
  def nonBlankMessage(error: Throwable): String =
    Option(error.getMessage)
      .filter(_.exists(c => c > ' ' && !c.isWhitespace && !Character.isSpaceChar(c)))
      .getOrElse(error.getClass.getName)
