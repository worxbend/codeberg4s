package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.syntax.discard

import scala.annotation.tailrec

import java.lang.StringBuilder as JStringBuilder

/** Shared RFC 9110 header parameter parsing: quoted-string splitting, `key=value` matching, and unquoting.
  *
  * Used by [[LinkHeader]] and [[ResponseBody]] so both honour RFC 9110 §5.6.4 quoted strings and `\`-escaped
  * `quoted-pair` characters identically without multi-pass list allocations.
  */
private[codeberg4s] object HeaderParameters:

  /** Splits `value` on `,` outside `<...>` targets and `"..."` quoted strings, trimming and dropping empty pieces. */
  private[core] def splitElements(value: String): List[String] =
    val length  = value.length
    val builder = List.newBuilder[String]

    def appendTrimmed(from: Int, to: Int): Unit =
      val trimmed = trimmedSubstring(value, from, to)
      if trimmed.nonEmpty then builder.addOne(trimmed).discard

    @tailrec def splitLoop(from: Int, at: Int, targetClosed: Boolean): Unit =
      if at >= length then appendTrimmed(from, length)
      else
        value.charAt(at) match
          case '"'                  => splitLoop(from, advancePastQuotes(value, at + 1, length), targetClosed)
          case '<' if !targetClosed =>
            val gt = value.indexOf('>', at + 1)
            splitLoop(from, if gt < 0 then length else gt + 1, true)
          case ';'                  => splitLoop(from, at + 1, true)
          case ','                  =>
            appendTrimmed(from, at)
            splitLoop(at + 1, at + 1, false)
          case _                    => splitLoop(from, at + 1, targetClosed)

    splitLoop(0, 0, false)
    builder.result()

  /** Returns the unquoted value of the first `name=value` parameter in `paramsRaw` matching `name` case-insensitively. */
  private[core] def findParameter(paramsRaw: String, name: String): Option[String] =
    findParameterFrom(paramsRaw, 0, name)

  /** Scans `raw` from `start` for the first `;`-delimited `name=value` parameter matching `name` case-insensitively. */
  private[core] def findParameterFrom(raw: String, start: Int, name: String): Option[String] =
    val length = raw.length

    def matchSegment(from: Int, end: Int): Option[String] =
      val eq = raw.indexOf('=', from)
      if eq < 0 || eq >= end || !keyEqualsIgnoreCase(raw, from, eq, name) then None
      else Some(unquote(trimmedSubstring(raw, eq + 1, end)))

    @tailrec def parameterLoop(segStart: Int, at: Int): Option[String] =
      if at >= length then matchSegment(segStart, length)
      else
        raw.charAt(at) match
          case '"' => parameterLoop(segStart, advancePastQuotes(raw, at + 1, length))
          case ';' =>
            matchSegment(segStart, at) match
              case found @ Some(_) => found
              case None            => parameterLoop(at + 1, at + 1)
          case _   => parameterLoop(segStart, at + 1)

    if start >= length then None else parameterLoop(start, start)

  @tailrec
  private def advancePastQuotes(text: String, at: Int, length: Int): Int =
    if at >= length then length
    else
      text.charAt(at) match
        case '\\' => advancePastQuotes(text, at + 2, length)
        case '"'  => at + 1
        case _    => advancePastQuotes(text, at + 1, length)

  /** Strips a single pair of surrounding double quotes when present and unescapes RFC 9110 `quoted-pair` sequences. */
  private[core] def unquote(value: String): String =
    val end = value.length - 1
    if end >= 1 && isQuote(value.charAt(0)) && isQuote(value.charAt(end)) then
      val firstSlash = value.indexOf('\\', 1)
      if firstSlash < 0 then value.substring(1, end)
      else if hasOddTrailingBackslashes(value, end - 1, false) then value
      else unescapeQuoted(value, firstSlash, end)
    else value

  @tailrec
  private def hasOddTrailingBackslashes(value: String, index: Int, odd: Boolean): Boolean =
    if index < 1 then odd
    else
      value.charAt(index) match
        case '\\' => hasOddTrailingBackslashes(value, index - 1, !odd)
        case _    => odd

  private def unescapeQuoted(value: String, firstSlash: Int, end: Int): String =
    val builder = JStringBuilder(end - 1)
    builder.append(value, 1, firstSlash).discard

    @tailrec def loop(index: Int): Unit =
      if index < end then
        value.charAt(index) match
          case '\\' =>
            builder.append(value.charAt(index + 1)).discard
            loop(index + 2)
          case char =>
            builder.append(char).discard
            loop(index + 1)

    loop(firstSlash)
    builder.toString

  /** Checks whether `raw.substring(from, eq).trim` equals `name` using ASCII-only case folding without allocating a key
    * string.
    */
  private[core] def keyEqualsIgnoreCase(raw: String, from: Int, eq: Int, name: String): Boolean =
    val keyStart = trimLeft(raw, from, eq)
    val keyEnd   = trimRight(raw, keyStart, eq)
    val length   = name.length
    keyEnd - keyStart >= length &&
    keyEnd - keyStart <= length &&
    asciiRegionEquals(raw, keyStart, name, 0, length)

  @tailrec
  private def asciiRegionEquals(raw: String, offset: Int, name: String, index: Int, length: Int): Boolean =
    if index >= length then true
    else if asciiCharMatches(raw.charAt(offset + index), name.charAt(index)) then
      asciiRegionEquals(raw, offset, name, index + 1, length)
    else false

  private def asciiCharMatches(left: Char, right: Char): Boolean =
    val a = if left >= 'A' && left <= 'Z' then left + 32 else left.toInt
    val b = if right >= 'A' && right <= 'Z' then right + 32 else right.toInt
    a >= b && a <= b

  /** Returns `value.substring(from, to).trim` without allocating an intermediate untrimmed substring. */
  private[core] def trimmedSubstring(value: String, from: Int, to: Int): String =
    val start = trimLeft(value, from, to)
    val end   = trimRight(value, start, to)
    if end <= start then "" else value.substring(start, end)

  /** Returns the first index in `[index, end)` whose character is greater than `' '`, or `end` if all trim. */
  @tailrec
  private[codeberg4s] def trimLeft(value: String, index: Int, end: Int): Int =
    if index >= end || value.charAt(index) > ' ' then index
    else trimLeft(value, index + 1, end)

  /** Returns the smallest exclusive upper bound in `[start, end]` after skipping trailing characters `<= ' '`. */
  @tailrec
  private[codeberg4s] def trimRight(value: String, start: Int, end: Int): Int =
    if end <= start || value.charAt(end - 1) > ' ' then end
    else trimRight(value, start, end - 1)

  private def isQuote(char: Char): Boolean =
    char match
      case '"' => true
      case _   => false
