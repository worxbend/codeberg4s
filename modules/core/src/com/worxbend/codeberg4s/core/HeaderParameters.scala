package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.syntax.discard

import scala.annotation.tailrec

/** Shared RFC 9110 header parameter parsing: quoted-string splitting, `key=value` matching, and unquoting.
  *
  * Used by [[LinkHeader]] and [[ResponseBody]] so both honour RFC 9110 §5.6.4 quoted strings and `\`-escaped
  * `quoted-pair` characters identically without multi-pass list allocations.
  */
private[core] object HeaderParameters:

  private enum Scan:
    case Plain, InTarget, InQuotes

  /** Splits `value` on `,` outside `<...>` targets and `"..."` quoted strings, trimming and dropping empty pieces. */
  def splitElements(value: String): List[String] =
    val length  = value.length
    val builder = List.newBuilder[String]

    @tailrec def loop(from: Int, at: Int, scan: Scan): Unit =
      if at >= length then
        val trimmed = trimmedSubstring(value, from, length)
        if trimmed.nonEmpty then builder.addOne(trimmed).discard
      else
        val char = value.charAt(at)
        scan match
          case Scan.Plain    =>
            char match
              case '"' => loop(from, at + 1, Scan.InQuotes)
              case '<' => loop(from, at + 1, Scan.InTarget)
              case ',' =>
                val trimmed = trimmedSubstring(value, from, at)
                if trimmed.nonEmpty then builder.addOne(trimmed).discard
                loop(at + 1, at + 1, Scan.Plain)
              case _   => loop(from, at + 1, Scan.Plain)
          case Scan.InQuotes =>
            char match
              case '\\' => loop(from, at + 2, Scan.InQuotes)
              case '"'  => loop(from, at + 1, Scan.Plain)
              case _    => loop(from, at + 1, Scan.InQuotes)
          case Scan.InTarget =>
            char match
              case '>' => loop(from, at + 1, Scan.Plain)
              case _   => loop(from, at + 1, Scan.InTarget)

    loop(0, 0, Scan.Plain)
    builder.result()

  /** Returns the unquoted value of the first `name=value` parameter in `paramsRaw` matching `name` case-insensitively. */
  def findParameter(paramsRaw: String, name: String): Option[String] =
    findParameterFrom(paramsRaw, 0, name)

  /** Scans `raw` from `start` for the first `;`-delimited `name=value` parameter matching `name` case-insensitively. */
  def findParameterFrom(raw: String, start: Int, name: String): Option[String] =
    val length = raw.length

    def matchSegment(from: Int, end: Int): Option[String] =
      val eq = raw.indexOf('=', from)
      if eq < 0 || eq >= end || !keyEqualsIgnoreCase(raw, from, eq, name) then None
      else Some(unquote(trimmedSubstring(raw, eq + 1, end)))

    @tailrec def loop(segStart: Int, at: Int, inQuotes: Boolean): Option[String] =
      if at >= length then matchSegment(segStart, length)
      else
        val char = raw.charAt(at)
        if inQuotes then
          char match
            case '\\' => loop(segStart, at + 2, true)
            case '"'  => loop(segStart, at + 1, false)
            case _    => loop(segStart, at + 1, true)
        else
          char match
            case '"' => loop(segStart, at + 1, true)
            case ';' =>
              matchSegment(segStart, at) match
                case found @ Some(_) => found
                case None            => loop(at + 1, at + 1, false)
            case _   => loop(segStart, at + 1, false)

    if start >= length then None else loop(start, start, false)

  /** Strips a single pair of surrounding double quotes when present. */
  def unquote(value: String): String =
    if value.length >= 2 && isQuote(value.charAt(0)) && isQuote(value.charAt(value.length - 1)) then
      value.substring(1, value.length - 1)
    else value

  /** Checks whether `raw.substring(from, eq).trim` equals `name` case-insensitively without allocating a key string. */
  def keyEqualsIgnoreCase(raw: String, from: Int, eq: Int, name: String): Boolean =
    val keyStart = trimLeft(raw, from, eq)
    val keyEnd   = trimRight(raw, keyStart, eq)
    keyEnd - keyStart >= name.length &&
    keyEnd - keyStart <= name.length &&
    raw.regionMatches(true, keyStart, name, 0, name.length)

  /** Returns `value.substring(from, to).trim` without allocating an intermediate untrimmed substring. */
  def trimmedSubstring(value: String, from: Int, to: Int): String =
    val start = trimLeft(value, from, to)
    val end   = trimRight(value, start, to)
    if end <= start then "" else value.substring(start, end)

  @tailrec
  private def trimLeft(value: String, index: Int, end: Int): Int =
    if index >= end || value.charAt(index) > ' ' then index
    else trimLeft(value, index + 1, end)

  @tailrec
  private def trimRight(value: String, start: Int, end: Int): Int =
    if end <= start || value.charAt(end - 1) > ' ' then end
    else trimRight(value, start, end - 1)

  private def isQuote(char: Char): Boolean =
    char match
      case '"' => true
      case _   => false
