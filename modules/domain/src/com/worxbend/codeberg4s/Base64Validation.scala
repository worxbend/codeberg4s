package com.worxbend.codeberg4s

import scala.annotation.tailrec

/** Zero-allocation padded standard Base64 validation shared by [[AvatarImage]] and
  * [[com.worxbend.codeberg4s.repositories.FileContent]].
  */
private[codeberg4s] object Base64Validation:

  /** Whether `value` is padded standard Base64 with no line breaks allowed. */
  def isPadded(value: String): Boolean = (value.length & 3) match
    case 0 => isValidPadded(value, allowLineBreaks = false)
    case _ => false

  /** Whether `value` is padded standard Base64, skipping CR and LF line breaks. */
  def isPaddedWithLineBreaks(value: String): Boolean =
    isValidPadded(value, allowLineBreaks = true)

  /** Whether `ch` is CR or LF, the line breaks Go's `base64.StdEncoding` ignores. */
  def isLineBreak(ch: Char): Boolean =
    ch match
      case '\r' | '\n' => true
      case _ => false

  /** The 6-bit index (`0..63`) of `ch` in the standard Base64 alphabet, or `-1` when outside it. */
  def alphabetValue(ch: Char): Int =
    if ch >= 'A' && ch <= 'Z' then ch - 'A'
    else if ch >= 'a' && ch <= 'z' then ch - 'a' + 26
    else if ch >= '0' && ch <= '9' then ch - '0' + 52
    else
      ch match
        case '+' => 62
        case '/' => 63
        case _   => -1

  private def isValidPadded(value: String, allowLineBreaks: Boolean): Boolean =
    val len = value.length

    @tailrec def nextIndex(at: Int): Int =
      if !allowLineBreaks || at >= len then at
      else if isLineBreak(value.charAt(at)) then nextIndex(at + 1)
      else at

    def hasValidSinglePad(c2: Char, i3: Int): Boolean =
      val v2 = alphabetValue(c2)
      v2 >= 0 &&
      ((v2 & 0x03) match
        case 0 => nextIndex(i3 + 1) >= len
        case _ => false)

    def hasValidDoublePad(v1: Int, c3: Char, i3: Int): Boolean =
      c3 match
        case '=' =>
          (v1 & 0x0F) match
            case 0 => nextIndex(i3 + 1) >= len
            case _ => false
        case _   => false

    @tailrec def scan(at: Int): Boolean =
      val i0 = nextIndex(at)
      if i0 >= len then true
      else
        val i1 = nextIndex(i0 + 1)
        val i2 = if i1 < len then nextIndex(i1 + 1) else len
        val i3 = if i2 < len then nextIndex(i2 + 1) else len
        if i3 >= len then false
        else
          val v0 = alphabetValue(value.charAt(i0))
          val v1 = alphabetValue(value.charAt(i1))
          if v0 < 0 || v1 < 0 then false
          else
            val c2 = value.charAt(i2)
            val c3 = value.charAt(i3)
            c2 match
              case '=' => hasValidDoublePad(v1, c3, i3)
              case _   =>
                c3 match
                  case '=' => hasValidSinglePad(c2, i3)
                  case _   => alphabetValue(c2) >= 0 && alphabetValue(c3) >= 0 && scan(i3 + 1)

    scan(0)
