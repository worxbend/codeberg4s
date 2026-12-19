package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.core.DecodeFailure

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.AnyOperators
import org.scalacheck.Prop.forAll
import org.scalacheck.Prop.forAllNoShrink

import scala.annotation.tailrec

import java.math.BigInteger
import java.nio.charset.StandardCharsets

/** The one promise `Json` makes: decoding is total.
  *
  * `Json.decode` is the single door between a response body and a wire DTO, and ADR-0003 turns on it never letting an a
  * `JsonReaderException` escape into a caller's `Future`. That is a claim about '''every''' body a Forgejo instance or
  * a proxy in front of one could send — a truncated payload, a `text/plain` gateway error, a `null`, an empty string —
  * and it is therefore exactly the claim an example test cannot establish and a property test can.
  *
  * The generator feeds it random JSON punctuation, bodies observed in the wild, and truncations of well-formed
  * documents at every cut point, and the properties assert two things at once: that nothing escapes, and that the
  * failure value which comes back is usable — a non-empty reason, bounded at `Json.MaxReasonLength`, and a path that
  * renders as a JSONPath rooted at `$`. A decoder that answered with an unbounded message would turn a bug report into
  * a payload dump, which is the failure mode the bound exists for.
  */
final class JsonProps extends PropertyBase:

  /** What every failure `Json.decode` produces has to look like, whatever it was given. */
  private def isUsableFailure(failure: DecodeFailure): Prop =
    Prop.propBoolean(failure.message.trim.nonEmpty).label("a failure has to say something") &&
    Prop
      .propBoolean(failure.message.length <= Json.MaxReasonLength + 3)
      .label(s"the reason must stay bounded, was ${failure.message.length} characters") &&
    Prop
      .propBoolean(failure.path.render.startsWith("$"))
      .label(s"the path must be a JSONPath, was '${failure.path.render}'")

  private def decodesOrFailsCleanly[A: JsonDecoder](raw: String): Prop =
    Json.decode[A](raw) match
      case Right(_)      => Prop.passed
      case Left(failure) => isUsableFailure(failure)

  property("decoding an arbitrary body yields a usable failure value, never an exception".tag(Property)):
    forAll(PropertyBase.body) { raw =>
      decodesOrFailsCleanly[JsonValue](raw).label(s"as a JSON value: '$raw'") &&
      decodesOrFailsCleanly[Map[String, JsonValue]](raw).label(s"as an object: '$raw'") &&
      decodesOrFailsCleanly[Long](raw).label(s"as a number: '$raw'") &&
      decodesOrFailsCleanly[Vector[String]](raw).label(s"as an array of strings: '$raw'")
    }

  property("a document Json.render wrote decodes back to the value it was written from".tag(Property)):
    forAll(PropertyBase.value)(document => Json.decode[JsonValue](Json.render(document)) ?= Right(document))

  property("a string Json.render escaped parses back unchanged, as a key and as a value".tag(Property)):
    forAll(PropertyBase.escapingText) { text =>
      val document = JsonValue.Obj(Vector(text -> JsonValue.Str(text)))

      Json.parse(Json.render(document)) ?= Right(document)
    }

  property("surrounding whitespace does not change what a document decodes to".tag(Property)):
    forAll(PropertyBase.value, PropertyBase.whitespace, PropertyBase.whitespace) { (document, before, after) =>
      val written = Json.render(document)

      Json.decode[JsonValue](s"$before$written$after") ?= Json.decode[JsonValue](written)
    }

  property("no proper prefix of an object or array document decodes".tag(Property)):
    forAll(PropertyBase.container, Gen.choose(0, 1000)) { (document, offset) =>
      val written = Json.render(document)
      val prefix  = written.take(offset % written.length)

      Prop
        .propBoolean(Json.decode[JsonValue](prefix).isLeft)
        .label(s"'$prefix' is an incomplete '$written' and must not decode")
    }

  property("the bare literal null is a failure, not a null reference".tag(Property)):
    forAll(PropertyBase.whitespace, PropertyBase.whitespace) { (before, after) =>
      val raw = s"${before}null$after"

      Prop
        .propBoolean(Json.decode[Map[String, JsonValue]](raw).isLeft)
        .label(s"'$raw' decoded into something for a type that cannot represent absence") &&
      (Json.decode[JsonValue](raw) ?= Right(JsonValue.Null))
        .label("a type that models absence itself is unaffected")
    }

  property("a decoder's explanation never becomes a payload dump".tag(Property)):
    forAllNoShrink(PropertyBase.longStringBody) { raw =>
      Json.decode[Long](raw) match
        case Right(number) => Prop.falsified.label(s"a ${raw.length}-character string decoded into $number")
        case Left(failure) =>
          Prop
            .propBoolean(raw.length > Json.MaxReasonLength)
            .label("the body has to be longer than the bound for this to mean anything") &&
          isUsableFailure(failure)
    }

  property("a document of the wrong shape fails rather than decoding into nonsense".tag(Property)):
    forAll(PropertyBase.container) { document =>
      Json.decode[Long](Json.render(document)) match
        case Left(failure) => isUsableFailure(failure)
        case Right(number) => Prop.falsified.label(s"'${Json.render(document)}' decoded into the number $number")
    }

  private val hostileByte: Gen[Byte] =
    Gen.oneOf(
      0x00.toByte,
      0x80.toByte,
      0xBF.toByte,
      0xC0.toByte,
      0xC1.toByte,
      0xE0.toByte,
      0xED.toByte,
      0xF4.toByte,
      0xF5.toByte,
      0xFE.toByte,
      0xFF.toByte,
    )

  private val mutatedUtf8Bytes: Gen[Array[Byte]] =
    for
      raw      <- PropertyBase.body
      base      = raw.getBytes(StandardCharsets.UTF_8)
      cut      <- Gen.choose(0, base.length)
      truncated = base.take(cut)
      mutate   <- Gen.oneOf(true, false)
      bom      <- Gen.oneOf(true, false)
      badByte  <- hostileByte
      pos      <- if truncated.nonEmpty then Gen.choose(0, truncated.length - 1) else Gen.const(0)
    yield
      val mutated =
        if mutate && truncated.nonEmpty then
          val copy = truncated.clone()
          copy(pos) = badByte
          copy
        else truncated
      if bom then Array[Byte](0xEF.toByte, 0xBB.toByte, 0xBF.toByte) ++ mutated else mutated

  private val rawBodyBytes: Gen[Array[Byte]] =
    Gen.frequency(
      2 -> Gen.listOf(Gen.choose(Byte.MinValue, Byte.MaxValue)).map(_.toArray),
      3 -> mutatedUtf8Bytes,
      1 -> PropertyBase.value.map(doc => Json.render(doc).getBytes(StandardCharsets.UTF_8)),
    )

  property(
    "Json.parse(Array[Byte]) and Json.decode[JsonValue](Array[Byte]) are total with usable failures".tag(Property)
  ):
    forAll(rawBodyBytes) { bytes =>
      val parsed  = Json.parse(bytes)
      val decoded = Json.decode[JsonValue](bytes)

      val parseProp = parsed match
        case Right(_)      => Prop.passed
        case Left(failure) =>
          isUsableFailure(failure) && (failure.path ?= JsonPath.Root)

      val objProp = Json.decode[Map[String, JsonValue]](bytes) match
        case Right(_)      => Prop.passed
        case Left(failure) => isUsableFailure(failure)

      (decoded ?= parsed) && parseProp && objProp
    }

  private val surrogateMixedText: Gen[String] =
    Gen
      .listOf(
        Gen.oneOf(
          "a",
          "z",
          "0",
          "\"",
          "\\",
          "\n",
          "\t",
          "\u0000",
          "\u2028",
          "é",
          "中",
          "\uD83D\uDE00",
          "\uD83D\uDE80",
          "\uD800\uDC00",
          "\uDBFF\uDFFF",
          "\uD800",
          "\uD83D",
          "\uDBFF",
          "\uDC00",
          "\uDE00",
          "\uDFFF",
        )
      )
      .map(_.mkString)

  /** Independent UTF-16 repair oracle using `String.codePointAt` to replace every unpaired surrogate with U+FFFD. */
  private def repairSurrogatesOracle(text: String): String =
    val out = new java.lang.StringBuilder(text.length)

    @tailrec def loop(index: Int): String =
      if index >= text.length then out.toString
      else
        val cp = text.codePointAt(index)
        if Character.isSupplementaryCodePoint(cp) then
          val _ = out.appendCodePoint(cp)
          loop(index + 2)
        else if Character.isSurrogate(text.charAt(index)) then
          val _ = out.append('\uFFFD')
          loop(index + 1)
        else
          val _ = out.append(text.charAt(index))
          loop(index + 1)

    loop(0)

  property("Json.render repairs lone surrogates to U+FFFD and preserves valid pairs in strings and keys".tag(Property)):
    forAll(surrogateMixedText, surrogateMixedText) { (keyText, valueText) =>
      val repairedKey   = repairSurrogatesOracle(keyText)
      val repairedValue = repairSurrogatesOracle(valueText)
      val document      = JsonValue.Obj(Vector(keyText -> JsonValue.Str(valueText)))
      val expected      = JsonValue.Obj(Vector(repairedKey -> JsonValue.Str(repairedValue)))

      (Json.parse(Json.render(document)) ?= Right(expected)) &&
      (Json.parse(Json.render(JsonValue.Str(valueText))) ?= Right(JsonValue.Str(repairedValue)))
    }

  private val BigIntMinLong: BigInteger = BigInteger.valueOf(Long.MinValue)
  private val BigIntMaxLong: BigInteger = BigInteger.valueOf(Long.MaxValue)

  private def wholePartOracle(value: BigDecimal): Option[Long] =
    val truncated = value.bigDecimal.toBigInteger
    if truncated.compareTo(BigIntMinLong) >= 0 && truncated.compareTo(BigIntMaxLong) <= 0 then
      Some(truncated.longValueExact())
    else None

  private val boundaryDecimals: Gen[BigDecimal] =
    Gen.oneOf(
      BigDecimal("0"),
      BigDecimal("0.0"),
      BigDecimal("0.0000000000000000000000"),
      BigDecimal("-0.0"),
      BigDecimal("0e10"),
      BigDecimal("0e-40"),
      BigDecimal("0.9999999999999999999999"),
      BigDecimal("-0.9999999999999999999999"),
      BigDecimal("1e-50"),
      BigDecimal("-1e-50"),
      BigDecimal("9223372036854775807"),
      BigDecimal("9223372036854775807.999999999999999999999"),
      BigDecimal("9223372036854775808"),
      BigDecimal("9223372036854775808.000000000000000000001"),
      BigDecimal("-9223372036854775808"),
      BigDecimal("-9223372036854775808.999999999999999999999"),
      BigDecimal("-9223372036854775809"),
      BigDecimal("-9223372036854775809.000000000000000000001"),
      BigDecimal("92233720368547758e2"),
      BigDecimal("-92233720368547758e2"),
      BigDecimal("1e19"),
      BigDecimal("-1e19"),
    )

  private val highScaleDecimal: Gen[BigDecimal] =
    for
      sign  <- Gen.oneOf("", "-")
      whole <- Gen.oneOf(
                 Gen.const("0"),
                 Gen.choose(0L, 1000L).map(_.toString),
                 Gen.choose(0L, Long.MaxValue).map(_.toString),
                 Gen.const("9223372036854775807"),
                 Gen.const("9223372036854775808"),
                 Gen.const("9223372036854775809"),
               )
      zeros <- Gen.choose(18, 60)
      tail  <- Gen.choose(1, 999)
    yield BigDecimal(s"$sign$whole.${"0" * zeros}$tail")

  private val scaledDecimal: Gen[BigDecimal] =
    for
      unscaled <- Gen.frequency(
                    2 -> Gen.choose(-1000L, 1000L).map(BigInt(_)),
                    2 -> Gen.choose(Long.MinValue, Long.MaxValue).map(BigInt(_)),
                    1 -> Gen.choose(-1000L, 1000L).map(n => BigInt(n) * BigInt(10).pow(18)),
                  )
      scale    <- Gen.choose(-15, 25)
    yield BigDecimal(new java.math.BigDecimal(unscaled.bigInteger, scale))

  private val wholePartInputs: Gen[BigDecimal] =
    Gen.frequency(
      2 -> boundaryDecimals,
      2 -> highScaleDecimal,
      3 -> scaledDecimal,
    )

  property(
    "wholePartAsLong and JsonDecoder[Long] match BigInteger truncation across scales and boundaries".tag(Property)
  ):
    forAll(wholePartInputs) { value =>
      val expected = wholePartOracle(value)
      val asNum    = JsonValue.Num(value)
      val asDec    = JsonValue.Decimal(value)
      val decoded  = JsonDecoder[Long].decode(asDec)
      val decProp  = expected match
        case Some(expectedLong) => decoded ?= Right(expectedLong)
        case None               =>
          decoded match
            case Left(failure) => isUsableFailure(failure)
            case Right(other)  => Prop.falsified.label(s"out-of-range $value decoded to $other")

      (JsonValue.wholePartAsLong(value) ?= expected) &&
      (asNum.longOpt ?= expected) &&
      (asDec.longOpt ?= expected) &&
      (JsonDecoder[Long].decode(asNum).toOption ?= expected) &&
      decProp
    }
