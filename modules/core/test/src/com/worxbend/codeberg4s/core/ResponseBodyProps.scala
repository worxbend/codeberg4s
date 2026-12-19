package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.DiagnosticText

import org.scalacheck.Prop.{AnyOperators, forAll}
import org.scalacheck.{Gen, Prop}

import java.nio.charset.{Charset, StandardCharsets}

/** [[ResponseBody.excerpt]] against its oracle: the leading `max(0, n)` characters of the fully decoded
  * [[ResponseBody.text]], stepping back one code unit when a UTF-16 surrogate pair would be split.
  *
  * The excerpt decodes a generous byte slice instead of the whole body, so the property is that the slice never shows:
  * not a split surrogate pair, not a replacement character the full decode would not produce, not a character short.
  */
final class ResponseBodyProps extends PropertyBase:

  private val Iso2022Jp: Charset = Charset.forName("ISO-2022-JP")
  private val ShiftJis: Charset  = Charset.forName("Shift_JIS")
  private val Gb18030: Charset   = Charset.forName("GB18030")
  private val Utf32: Charset     = Charset.forName("UTF-32")

  private val EscAscii: Vector[Byte] = Vector[Byte](0x1B, 0x28, 0x42)

  private val Iso2022JpKanjiAndKana: Vector[Char] =
    Vector('あ', 'い', 'う', 'ア', 'イ', 'ウ', '日', '本', '語', '雪', '漢', '字', '東', '京', '々', 'ー')

  private val decodeBoundedCharset: Gen[Charset] = Gen.oneOf(Iso2022Jp, ShiftJis, Gb18030, Utf32)

  private val utf16Charset: Gen[Charset] =
    Gen.oneOf(StandardCharsets.UTF_16BE, StandardCharsets.UTF_16LE, StandardCharsets.UTF_16)

  /** Includes the bounds either side of zero, where the excerpt must be empty. */
  private val maxChars: Gen[Int] = Gen.choose(-2, 300)

  /** Code points from every width of UTF-8 and UTF-16, controls included, and none that is a lone surrogate. */
  private val unicodeText: Gen[String] =
    val codePoint = Gen.frequency(
      3 -> Gen.choose(0x20, 0x7E),
      1 -> PropertyBase.controlCharacter.map(_.toInt),
      2 -> Gen.choose(0x80, 0x7FF),
      2 -> Gen.oneOf(Gen.choose(0x800, 0xD7FF), Gen.choose(0xE000, 0xFFFF)),
      2 -> Gen.choose(0x10000, Character.MAX_CODE_POINT),
    )
    Gen.listOf(codePoint).map(points => String(points.toArray, 0, points.size))

  private val latin1Text: Gen[String] = Gen.listOf(Gen.choose('\u0000', 'ÿ')).map(_.mkString)

  private val randomBytes: Gen[Array[Byte]] = Gen.listOf(Gen.choose(Byte.MinValue, Byte.MaxValue)).map(_.toArray)

  private val iso2022JpSegment: Gen[String] =
    val charGen = Gen.frequency(
      3 -> Gen.choose(0x20.toChar, 0x7E.toChar),
      3 -> Gen.oneOf(Iso2022JpKanjiAndKana),
    )
    Gen.choose(0, 40).flatMap(len => Gen.listOfN(len, charGen).map(_.mkString))

  private val iso2022JpPaddedBytes: Gen[Array[Byte]] =
    def escPadding(maxRepeats: Int): Gen[Vector[Byte]] =
      Gen.choose(0, maxRepeats).map(repeats => Vector.fill(repeats)(EscAscii).flatten)

    for
      leading  <- escPadding(60)
      segments <- Gen.choose(1, 4).flatMap(count => Gen.listOfN(count, iso2022JpSegment))
      infixes  <- Gen.listOfN(segments.size, escPadding(20))
    yield
      val body = segments.zip(infixes).flatMap((segment, pad) => segment.getBytes(Iso2022Jp).toVector ++ pad)
      (leading ++ body).toArray

  private val utf16CodeUnitChunk: Gen[Vector[Int]] =
    val bmpChar       = Gen.oneOf(Gen.choose(0x0020, 0x007E), Gen.choose(0x0080, 0xD7FF), Gen.choose(0xE000, 0xFFFD))
    val highSurrogate = Gen.choose(0xD800, 0xDBFF)
    val lowSurrogate  = Gen.choose(0xDC00, 0xDFFF)
    val validPair     = highSurrogate.flatMap(hi => lowSurrogate.map(lo => Vector(hi, lo)))
    val unpairedHigh  = highSurrogate.map(Vector(_))
    val unpairedLow   = lowSurrogate.map(Vector(_))
    val reversedSurrogate = lowSurrogate.flatMap(lo => highSurrogate.map(hi => Vector(lo, hi)))
    Gen.frequency(
      4 -> bmpChar.map(Vector(_)),
      3 -> validPair,
      2 -> unpairedHigh,
      2 -> unpairedLow,
      1 -> reversedSurrogate,
    )

  private def encodeUnit(unit: Int, bigEndian: Boolean): Vector[Byte] =
    val hi = ((unit >>> 8) & 0xFF).toByte
    val lo = (unit & 0xFF).toByte
    if bigEndian then Vector(hi, lo) else Vector(lo, hi)

  private def utf16SurrogateBoundaryPayload(charset: Charset): Gen[(Array[Byte], Int)] =
    val bomGen: Gen[Option[Boolean]] =
      if charset.equals(StandardCharsets.UTF_16) then Gen.oneOf(Some(true), Some(false), None)
      else Gen.frequency(4 -> Gen.const(None), 1 -> Gen.oneOf(Some(true), Some(false)))

    val boundaryChunk: Gen[Vector[Int]] =
      val high = Gen.choose(0xD800, 0xDBFF)
      val low  = Gen.choose(0xDC00, 0xDFFF)
      Gen.oneOf(
        high.flatMap(hi => low.map(lo => Vector(hi, lo))),
        high.map(Vector(_)),
        low.map(Vector(_)),
      )

    for
      bom          <- bomGen
      prefixChunks <- Gen.choose(0, 20).flatMap(count => Gen.listOfN(count, utf16CodeUnitChunk))
      boundary     <- boundaryChunk
      suffixChunks <- Gen.choose(0, 20).flatMap(count => Gen.listOfN(count, utf16CodeUnitChunk))
      trailingOdd  <- Gen.frequency(3 -> Gen.const(None), 1 -> Gen.choose(Byte.MinValue, Byte.MaxValue).map(Some(_)))
    yield
      val bigEndian   =
        if charset.equals(StandardCharsets.UTF_16BE) then true
        else if charset.equals(StandardCharsets.UTF_16LE) then false
        else bom.getOrElse(true)
      val bomBytes    = bom match
        case Some(true)  => Vector[Byte](0xFE.toByte, 0xFF.toByte)
        case Some(false) => Vector[Byte](0xFF.toByte, 0xFE.toByte)
        case None        => Vector.empty[Byte]
      val prefixUnits = prefixChunks.flatten.toVector
      val suffixUnits = suffixChunks.flatten.toVector
      val allBytes    =
        bomBytes ++
          (prefixUnits ++ boundary ++ suffixUnits).flatMap(encodeUnit(_, bigEndian)) ++
          trailingOdd.toVector
      (allBytes.toArray, prefixUnits.size)

  private def matchesOracle(bytes: Array[Byte], charset: Charset, n: Int): Prop =
    val body = ResponseBody.of(bytes, charset)
    body.excerpt(n) ?= DiagnosticText.prefix(body.text, n)

  property("a UTF-8 excerpt is the leading characters of the decoded text"):
    forAll(unicodeText, maxChars)((text, n) =>
      matchesOracle(text.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8, n)
    )

  property("an ISO-8859-1 excerpt is the leading characters of the decoded text"):
    forAll(latin1Text, maxChars) { (text, n) =>
      matchesOracle(text.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.ISO_8859_1, n)
    }

  property("a UTF-16 excerpt is the leading characters of the decoded text"):
    forAll(unicodeText, maxChars)((text, n) =>
      matchesOracle(text.getBytes(StandardCharsets.UTF_16), StandardCharsets.UTF_16, n)
    )

  property("an excerpt of arbitrary bytes declared UTF-8 is the leading characters of the decoded text"):
    forAll(randomBytes, maxChars)((bytes, n) => matchesOracle(bytes, StandardCharsets.UTF_8, n))

  property("a decodeBounded charset excerpt of encoded Unicode text matches the decoded text prefix"):
    forAll(decodeBoundedCharset, unicodeText, maxChars)((charset, text, n) =>
      matchesOracle(text.getBytes(charset), charset, n)
    )

  property("an ISO-2022-JP excerpt with ASCII, Kanji, and repeated ESC ( B padding matches the decoded text prefix"):
    forAll(iso2022JpPaddedBytes, maxChars)((bytes, n) => matchesOracle(bytes, Iso2022Jp, n))

  property("a decodeBounded charset excerpt of arbitrary raw bytes matches the decoded text prefix"):
    forAll(decodeBoundedCharset, randomBytes, maxChars)((charset, bytes, n) => matchesOracle(bytes, charset, n))

  property("a UTF-16BE, UTF-16LE, or UTF-16 excerpt of arbitrary bytes matches the decoded text prefix"):
    forAll(utf16Charset, randomBytes, maxChars)((charset, bytes, n) => matchesOracle(bytes, charset, n))

  property(
    "a UTF-16BE, UTF-16LE, or UTF-16 excerpt over malformed/unpaired surrogates matches the decoded text prefix around boundaries"
  ):
    val caseGen =
      for
        charset        <- utf16Charset
        (bytes, index) <- utf16SurrogateBoundaryPayload(charset)
        extraBound     <- maxChars
      yield (charset, bytes, index, extraBound)

    forAll(caseGen):
      case (charset, bytes, boundary, extraBound) =>
        val bounds =
          Vector(-1, 0, boundary - 1, boundary, boundary + 1, boundary + 2, boundary + 3, extraBound).distinct
        Prop.all(bounds.map(n => matchesOracle(bytes, charset, n).label(s"charset=${charset.name}, maxChars=$n"))*)
