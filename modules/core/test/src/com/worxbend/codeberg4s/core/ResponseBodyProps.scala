package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.DiagnosticText

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.AnyOperators
import org.scalacheck.Prop.forAll

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/** [[ResponseBody.excerpt]] against its oracle: the leading `max(0, n)` characters of the fully decoded
  * [[ResponseBody.text]], stepping back one code unit when a UTF-16 surrogate pair would be split.
  *
  * The excerpt decodes a generous byte slice instead of the whole body, so the property is that the slice never shows:
  * not a split surrogate pair, not a replacement character the full decode would not produce, not a character short.
  */
final class ResponseBodyProps extends PropertyBase:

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
