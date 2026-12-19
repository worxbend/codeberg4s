package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.core.ResponseBody
import com.worxbend.codeberg4s.repositories.admin.wire.LanguageStatisticsDto
import com.worxbend.codeberg4s.repositories.hooks.wire.IssueFormFieldDto
import com.worxbend.codeberg4s.{CodebergConfig, JsonPath}

import munit.FunSuite

import scala.collection.immutable.{TreeMap, VectorBuilder}

import java.nio.charset.StandardCharsets

/** `Json` is the only place in the library that calls jsoniter, so this suite is where "no codec exception ever
  * escapes" is proved. Every case below is a body that makes the parser throw.
  *
  * Decoding is two steps — parse into [[JsonValue]], then assemble the DTO — and only the first can fail structurally.
  * That is why the failures here carry [[JsonPath.Root]]: the problem is the document, not a field. A field the domain
  * needs is reported by the DTO's own `toDomain`, which knows which field it wanted; those paths are asserted in the
  * DTO suites, not here.
  */
final class JsonSuite extends FunSuite:

  private final case class Leaf(name: Option[String])

  private given JsonDecoder[Leaf] = JsonFields.reader(fields => Leaf(fields.text("name")))

  private val leaf: String = """{"name":"a"}"""

  test("a well-formed body decodes"):
    assertEquals(Json.decode[Leaf](leaf), Right(Leaf(Some("a"))))

  test("a truncated body is a failure, not an exception"):
    assert(Json.decode[Leaf]("""{"name":""").isLeft)

  test("a body that is not JSON at all is a failure"):
    assert(Json.decode[Leaf]("not json").isLeft)

  test("an empty body is a failure"):
    assert(Json.decode[Leaf]("").isLeft)

  test("a body of the wrong JSON kind is a failure"):
    assert(Json.decode[Leaf]("""[1,2,3]""").isLeft)

  test("a wrong-kind failure says what it found rather than only what it wanted"):
    Json.decode[Leaf]("""[1,2,3]""") match
      case Left(failure) => assert(failure.message.contains("an array"), failure.message)
      case Right(value)  => fail(s"expected a failure, got $value")

  test("a document-level failure reports the root path"):
    Json.decode[Leaf]("not json") match
      case Left(failure) => assertEquals(failure.path, JsonPath.Root)
      case Right(value)  => fail(s"expected a failure, got $value")

  test("a document-level failure carries the parser's own explanation, not an empty string"):
    Json.decode[Leaf]("not json") match
      case Left(failure) => assert(failure.message.trim.nonEmpty)
      case Right(value)  => fail(s"expected a failure, got $value")

  test("the failure message is bounded so a decoder cannot dump a payload into a log line"):
    val huge = s"""{"name":"${"x" * 100_000}"""

    Json.decode[Leaf](huge) match
      case Left(failure) => assert(failure.message.length <= Json.MaxReasonLength + 3, failure.message.length)
      case Right(value)  => fail(s"expected a failure, got $value")

  test("the failure message carries no hex dump of the body"):
    // jsoniter appends one by default. A response body is payload, and this
    // library's failures are logged.
    Json.decode[Leaf]("""{"name":"secret-value-in-body""") match
      case Left(failure) => assert(!failure.message.contains("secret"), failure.message)
      case Right(value)  => fail(s"expected a failure, got $value")

  test("a body that is the JSON literal null is a failure, not a null reference"):
    assert(Json.decode[Leaf]("null").isLeft)

  test("a null body is rejected for a list too"):
    assert(Json.decode[Vector[Leaf]]("null").isLeft)

  test("a list body decodes element by element"):
    assertEquals(
      Json.decode[Vector[Leaf]]("""[{"name":"a"},{"name":"b"}]"""),
      Right(Vector(Leaf(Some("a")), Leaf(Some("b")))),
    )

  test("an element of the wrong kind fails the page and names its position"):
    Json.decode[Vector[Leaf]]("""[{"name":"a"},7]""") match
      case Left(failure) => assertEquals(failure.path, JsonPath.Root.index(1))
      case Right(value)  => fail(s"expected a failure, got $value")

  test("an empty list decodes"):
    assertEquals(Json.decode[Vector[Leaf]]("[]"), Right(Vector.empty))

  test("decoder produces a Decode port that agrees with decode"):
    assertEquals(Json.decoder[Leaf].apply(ResponseBody.utf8(leaf)), Json.decode[Leaf](leaf))

  test("decoder never throws either"):
    assert(Json.decoder[Leaf].apply(ResponseBody.utf8("not json")).isLeft)

  test("the two decode overloads agree, so a caller holding text is not on a different code path"):
    assertEquals(Json.decode[Leaf](leaf.getBytes(StandardCharsets.UTF_8)), Json.decode[Leaf](leaf))

  test("decoder reads a body the response declared as something other than UTF-8"):
    // Nothing Forgejo serves looks like this. The point is that the charset on
    // the body is honoured rather than ignored: the same characters encoded as
    // ISO-8859-1 must decode to the same value, not to mojibake.
    val accented = """{"name":"café"}"""
    val latin1   = ResponseBody.of(accented.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.ISO_8859_1)

    assertEquals(Json.decoder[Leaf].apply(latin1), Json.decode[Leaf](accented))

  test("a document nested past the depth bound is a failure, not a stack overflow"):
    // Remote input must not be able to exhaust the caller's stack.
    val deep = ("[" * (JsonValue.MaxDepth + 50)) + ("]" * (JsonValue.MaxDepth + 50))

    assert(Json.parse(deep).isLeft)

  test("a document within the depth bound still parses"):
    val shallow = ("[" * 10) + ("]" * 10)

    assert(Json.parse(shallow).isRight)

  // The root is read at depth 0, so N nested arrays put the innermost at depth N - 1.
  test("a document nested exactly to the depth bound still parses"):
    val atBound = ("[" * (JsonValue.MaxDepth + 1)) + ("]" * (JsonValue.MaxDepth + 1))

    assert(Json.parse(atBound).isRight)

  test("a document nested one level past the depth bound is a root failure naming the bound"):
    val pastBound = ("[" * (JsonValue.MaxDepth + 2)) + ("]" * (JsonValue.MaxDepth + 2))

    Json.parse(pastBound) match
      case Left(failure) =>
        assertEquals(failure.path, JsonPath.Root)
        assert(failure.message.contains("the document nests deeper than 128 levels"), failure.message)
      case Right(value)  => fail(s"expected a failure, got $value")

  test("render round-trips a parsed document"):
    val body = """{"a":1,"b":[true,null,"x"],"c":{"d":2.5}}"""

    assertEquals(Json.parse(body).map(Json.render), Right(body))

  test("render keeps object fields in the order they were written"):
    val document = JsonValue.Obj("z" -> JsonValue.Str("1"), "a" -> JsonValue.Str("2"))

    assertEquals(Json.render(document), """{"z":"1","a":"2"}""")

  test("render writes an unpaired surrogate as U+FFFD rather than throwing, as Go's encoding/json does"):
    assertEquals(Json.render(JsonValue.Str("a\uD800b")), "\"a�b\"")
    assertEquals(Json.render(JsonValue.Str("\uDC00x")), "\"�x\"")
    assertEquals(Json.render(JsonValue.Str("x\uD800")), "\"x�\"")
    assertEquals(Json.render(JsonValue.Str("\uDC00\uD800")), "\"��\"")

  test("render keeps a valid surrogate pair intact"):
    assertEquals(Json.render(JsonValue.Str("😀")), "\"😀\"")

  test("render repairs mixed valid surrogate pairs and lone surrogates in strings and object keys"):
    assertEquals(
      Json.render(JsonValue.Str("a\uD83D\uDE00\uD800b\uDC00\uD83D\uDE00\uD800")),
      "\"a😀\uFFFDb\uFFFD😀\uFFFD\"",
    )
    val document = JsonValue.Obj("k\uD83D\uDE00\uDC00\uD800" -> JsonValue.Str("\uD800\uD83D\uDE00\uDC00"))
    assertEquals(Json.render(document), "{\"k😀\uFFFD\uFFFD\":\"\uFFFD😀\uFFFD\"}")

  test("render replaces an unpaired surrogate in an object key too"):
    val document = JsonValue.Obj("k\uD800" -> JsonValue.Str("v"))

    assertEquals(Json.render(document), "{\"k�\":\"v\"}")

  test("a document that names a field twice is rejected rather than quietly resolved"):
    // JsonValue.Obj argues the decision. In short: the three ways of reading an
    // object disagreed about {"id":1,"id":2} — first, last, and both — and only
    // one of the available answers loses no data, which is to refuse it.
    assert(Json.parse("""{"id":1,"id":2}""").isLeft)

  test("the repeated-field failure names the field that was repeated"):
    Json.parse("""{"id":1,"id":2}""") match
      case Left(failure) => assert(failure.message.contains("""duplicated field "id""""), failure.message)
      case Right(value)  => fail(s"expected a failure, got $value")

  test("a repeated field fails at the root, like every other structural failure"):
    Json.parse("""{"id":1,"id":2}""") match
      case Left(failure) => assertEquals(failure.path, JsonPath.Root)
      case Right(value)  => fail(s"expected a failure, got $value")

  test("a repeated field is rejected whichever door the body is decoded through"):
    // This is the disagreement that made the decision necessary: JsonValue.field
    // answered 1, and a DTO assembled from the same object answered 2.
    assert(Json.decode[Leaf]("""{"name":"a","name":"b"}""").isLeft)
    assert(Json.decode[Map[String, JsonValue]]("""{"id":1,"id":2}""").isLeft)

  test("a repeated field is rejected wherever in the document it sits"):
    assert(Json.parse("""{"owner":{"id":1,"id":2}}""").isLeft)
    assert(Json.parse("""[{"id":1},{"id":2,"id":3}]""").isLeft)

  test("the same field name in two sibling objects is not a repeat"):
    // The rule is about one object naming a field twice. Every element of a page
    // carrying an "id" is what a page looks like.
    assertEquals(Json.parse("""[{"id":1},{"id":2}]""").map(Json.render), Right("""[{"id":1},{"id":2}]"""))

  test("a repeated field at or below the 128-char allowlist is echoed verbatim and fits below MaxReasonLength"):
    val boundaryKey = "k" * 128
    val body        = s"""{"$boundaryKey":1,"$boundaryKey":2}"""

    Json.parse(body) match
      case Left(failure) =>
        assertEquals(failure.path, JsonPath.Root)
        assert(failure.message.startsWith(s"""duplicated field "$boundaryKey""""), failure.message)
        assert(failure.message.length < Json.MaxReasonLength, failure.message.length)
      case Right(value)  => fail(s"expected a failure, got $value")

  test("a repeated field with an oversized key fails closed without echoing the key"):
    val justOver = "k" * 129
    val hugeKey  = "s" * 100_000

    Vector(justOver, hugeKey).foreach: key =>
      val body = s"""{"$key":1,"$key":2}"""
      Json.parse(body) match
        case Left(failure) =>
          assertEquals(failure.path, JsonPath.Root)
          assert(failure.message.startsWith("duplicated field (key omitted)"), failure.message)
          assert(!failure.message.contains("kkkk"), failure.message)
          assert(!failure.message.contains("ssss"), failure.message)
          assert(failure.message.length <= Json.MaxReasonLength + 3, failure.message.length)
        case Right(value)  => fail(s"expected a failure, got $value")

  test("a repeated field with quotes, backslashes, C0/DEL/C1 controls, or Unicode separators fails closed"):
    val cases = Vector(
      ("newline", """{"secret\nb":1,"secret\nb":2}"""),
      ("carriage return", """{"secret\rb":1,"secret\rb":2}"""),
      ("tab", """{"secret\tb":1,"secret\tb":2}"""),
      ("nul control char", """{"secret\u0000b":1,"secret\u0000b":2}"""),
      ("escape control char", """{"secret\u001bb":1,"secret\u001bb":2}"""),
      ("del control char", """{"secret\u007fb":1,"secret\u007fb":2}"""),
      ("C1 NEL control char", """{"secret\u0085b":1,"secret\u0085b":2}"""),
      ("C1 0x80 control char", """{"secret\u0080b":1,"secret\u0080b":2}"""),
      ("C1 0x9F control char", """{"secret\u009fb":1,"secret\u009fb":2}"""),
      ("Unicode line separator", """{"secret\u2028b":1,"secret\u2028b":2}"""),
      ("Unicode paragraph separator", """{"secret\u2029b":1,"secret\u2029b":2}"""),
      ("quote", """{"secret\"b":1,"secret\"b":2}"""),
      ("backslash", """{"secret\\b":1,"secret\\b":2}"""),
    )

    cases.foreach: (label, body) =>
      Json.parse(body) match
        case Left(failure) =>
          assertEquals(failure.path, JsonPath.Root, label)
          assert(failure.message.startsWith("duplicated field (key omitted)"), s"$label: ${failure.message}")
          assert(!failure.message.contains("secret"), s"$label echoed key: ${failure.message}")
          assert(!failure.message.contains('\n'), s"$label leaked newline: ${failure.message}")
          assert(!failure.message.contains('\r'), s"$label leaked CR: ${failure.message}")
          assert(!failure.message.contains('\u0000'), s"$label leaked NUL: ${failure.message}")
          assert(!failure.message.contains('\u001B'), s"$label leaked ESC: ${failure.message}")
          assert(!failure.message.contains('\u0085'), s"$label leaked NEL: ${failure.message}")
          assert(!failure.message.contains('\u2028'), s"$label leaked LS: ${failure.message}")
          assert(!failure.message.contains('\u2029'), s"$label leaked PS: ${failure.message}")
        case Right(value)  => fail(s"expected failure for $label, got $value")

  test("a repeated field is caught in a wide object, where the check hashes instead of comparing"):
    // Objects this wide are checked by a different branch than the narrow ones
    // above — a repository response has 64 keys, so both branches carry real
    // traffic and both need a test. 200 keeps this clear of the width the two
    // branches split at without the test having to know that width.
    val distinct = (1 to 200).map(index => s""""k$index":$index""").mkString("{", ",", "}")
    val repeated = distinct.replace(""""k137":137""", """"k42":137""")

    assert(Json.parse(distinct).isRight)
    assert(Json.parse(repeated).isLeft)

  test("rendering stays faithful, so a document built with a repeated field is one parse refuses"):
    // Json.render writes the fields it is given, and Obj says not to hand it a
    // repeated key. This pins the consequence rather than hiding it: render does
    // not quietly drop a field, and the parser does not quietly accept one, so
    // the two never disagree about a document — they only ever both refuse.
    val document = JsonValue.Obj("id" -> JsonValue.Num(1), "id" -> JsonValue.Num(2))

    assertEquals(Json.render(document), """{"id":1,"id":2}""")
    assert(Json.parse(Json.render(document)).isLeft)

  test("a large integer survives the round trip, which a Double would not"):
    // 2^53 + 1 is the first integer a Double cannot represent.
    val body = """{"id":9007199254740993}"""

    assertEquals(Json.parse(body).map(Json.render), Right(body))

  test("a whole number parses into the Long case and nothing else does"):
    // The split is what keeps a BigDecimal off the path every row id takes.
    // Both parse and Num.apply normalize scale-zero Long-range values to Int64,
    // while non-zero scales and out-of-range values remain Decimal.
    assertEquals(Json.parse("7"), Right(JsonValue.Int64(7L)))
    assertEquals(Json.parse("-7"), Right(JsonValue.Int64(-7L)))
    assertEquals(Json.parse("9223372036854775807"), Right(JsonValue.Int64(Long.MaxValue)))
    assertEquals(Json.parse("-9223372036854775808"), Right(JsonValue.Int64(Long.MinValue)))
    assertEquals(Json.parse("2.5"), Right(JsonValue.Decimal(BigDecimal("2.5"))))
    assertEquals(Json.parse("7.0"), Right(JsonValue.Decimal(BigDecimal("7.0"))))
    assertEquals(Json.parse("7e2"), Right(JsonValue.Decimal(BigDecimal("7E+2"))))

  test("small Int64 values in -128..127 reuse cached singletons across parse and Num.apply"):
    (-128 to 127).foreach: n =>
      val cached = JsonValue.int64(n.toLong)
      assertEquals(cached.value, n.toLong)
      assert(Json.parse(n.toString).exists(_ eq cached), s"parse($n) did not reuse singleton")
      assert(JsonValue.Num(n) eq cached, s"Num($n: Int) did not reuse singleton")
      assert(JsonValue.Num(n.toLong) eq cached, s"Num($n: Long) did not reuse singleton")
      assert(JsonValue.Num(BigDecimal(n)) eq cached, s"Num(BigDecimal($n)) did not reuse singleton")

    assert(Json.parse("1.2e1").exists(_ eq JsonValue.int64(12L)))
    assert(Json.parse("-129").exists(_ ne JsonValue.int64(-129L)))
    assert(Json.parse("128").exists(_ ne JsonValue.int64(128L)))

  test("small Some[Long] values in -128..127 reuse cached singletons across longOpt, wholePartAsLong, and number"):
    (-128 to 127).foreach: n =>
      val value  = n.toLong
      val cached = JsonValue.someLong(value)
      assertEquals(cached, Some(value))
      assert(JsonValue.int64(value).longOpt eq cached, s"Int64($n).longOpt did not reuse singleton")
      assert(JsonValue.Decimal(BigDecimal(s"$n.5")).longOpt eq cached, s"Decimal($n.5).longOpt did not reuse singleton")
      assert(JsonValue.wholePartAsLong(BigDecimal(s"$n.0")) eq cached, s"wholePartAsLong($n.0) did not reuse singleton")
      val fields = JsonFields(Vector("i" -> JsonValue.int64(value), "d" -> JsonValue.Decimal(BigDecimal(s"$n.9"))))
      assert(fields.number("i") eq cached, s"JsonFields.number Int64($n) did not reuse singleton")
      assert(fields.number("d") eq cached, s"JsonFields.number Decimal($n.9) did not reuse singleton")

    assert(JsonValue.wholePartAsLong(BigDecimal("0.0")) eq JsonValue.someLong(0L))
    assert(JsonValue.wholePartAsLong(BigDecimal("0.99")) eq JsonValue.someLong(0L))
    assert(JsonValue.wholePartAsLong(BigDecimal("1e2")) eq JsonValue.someLong(100L))
    assert(JsonValue.wholePartAsLong(BigDecimal("1." + ("0" * 30) + "1")) eq JsonValue.someLong(1L))
    assert(JsonValue.wholePartAsLong(BigDecimal("-1." + ("0" * 30) + "1")) eq JsonValue.someLong(-1L))
    assert(JsonValue.int64(-129L).longOpt ne JsonValue.someLong(-129L))
    assert(JsonValue.int64(128L).longOpt ne JsonValue.someLong(128L))

  test("WireValues reuses EmptyStr for empty strings and cached Int64 for small identifiers"):
    WireValues.strings(Vector("", "a")) match
      case JsonValue.Arr(items) =>
        assertEquals(items.size, 2)
        assert(items(0) eq JsonValue.EmptyStr)
        assertEquals(items(1), JsonValue.Str("a"))
      case other                => fail(s"expected Arr, got $other")

    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendStr(builder, "empty", Some(""))
    WireValues.appendStrOf(builder, "mapped", Some(0))(_ => "")
    val built   = builder.result()
    assert(built(0)._2 eq JsonValue.EmptyStr)
    assert(built(1)._2 eq JsonValue.EmptyStr)

    WireValues.identifiers(Vector(0L, 42L, 127L)) match
      case JsonValue.Arr(items) =>
        assert(items(0) eq JsonValue.int64(0L))
        assert(items(1) eq JsonValue.int64(42L))
        assert(items(2) eq JsonValue.int64(127L))
      case other                => fail(s"expected Arr, got $other")

  test("JsonDecoder.objectWithMembers validates single and multiple object-array fields"):
    val singleDecoder = JsonDecoder.objectWithMembers(_.entries.map(_._1), "items")
    assertEquals(Json.decode("""{"items":[{}]}""")(using singleDecoder), Right(Vector("items")))
    assertEquals(
      Json.decode("""{"items":[42]}""")(using singleDecoder).left.toOption.map(_.path.render),
      Some("$.items[0]"),
    )

    val multiDecoder = JsonDecoder.objectWithMembers(_.entries.map(_._1), "first", "second")
    assertEquals(Json.decode("""{"first":[{}],"second":[{}]}""")(using multiDecoder), Right(Vector("first", "second")))
    assertEquals(
      Json.decode("""{"first":[{}],"second":["bad"]}""")(using multiDecoder).left.toOption.map(_.path.render),
      Some("$.second[0]"),
    )

  test("scale-zero exponent numbers normalize to Int64 when in Long range and round-trip identically"):
    val inRange = Vector(
      "1.2e1"                    -> 12L,
      "0.0e1"                    -> 0L,
      "9.223372036854775807e18"  -> Long.MaxValue,
      "-9.223372036854775808e18" -> Long.MinValue,
    )
    inRange.foreach: (raw, expected) =>
      val parsed = Json.parse(raw)
      assertEquals(parsed, Right(JsonValue.Int64(expected)), raw)
      assertEquals(parsed, Right(JsonValue.Num(BigDecimal(raw))), raw)
      assertEquals(parsed.flatMap(value => Json.parse(Json.render(value))), parsed, raw)

    val outOfRange = "9.223372036854775808e18"
    val parsedBig  = Json.parse(outOfRange)
    assertEquals(parsedBig, Right(JsonValue.Decimal(BigDecimal("9223372036854775808"))))
    assertEquals(parsedBig, Right(JsonValue.Num(BigDecimal(outOfRange))))
    assertEquals(parsedBig.flatMap(value => Json.parse(Json.render(value))), parsedBig)

  test("a whole number past the Long range is exact rather than rounded"):
    // One past Long.MaxValue, so the Long case cannot hold it. jsoniter hands
    // this back as a BigInteger; losing it to a Double or clamping it to
    // Long.MaxValue are both silent corruptions of an identifier.
    val body = """{"id":9223372036854775808}"""

    assertEquals(Json.parse("9223372036854775808"), Right(JsonValue.Decimal(BigDecimal("9223372036854775808"))))
    assertEquals(Json.parse(body).map(Json.render), Right(body))

  test("both number cases say they are a number when a failure has to name a kind"):
    assertEquals(JsonValue.Int64(7L).kind, "a number")
    assertEquals(JsonValue.Decimal(BigDecimal("2.5")).kind, "a number")

  test("Num builds whichever case renders the text back unchanged"):
    // Forgejo's integer fields reject 102.0, so a whole value must never pick up
    // a fractional part on its way to a request body — whichever of the three
    // ways of writing it down the caller reached for. There is no fourth: Num
    // takes no Double, because NaN has no JSON spelling and every constructor
    // on the model is total.
    assertEquals(Json.render(JsonValue.Num(102)), "102")
    assertEquals(Json.render(JsonValue.Num(102L)), "102")
    assertEquals(Json.render(JsonValue.Num(BigDecimal(102))), "102")
    assertEquals(Json.render(JsonValue.Num(BigDecimal("102.5"))), "102.5")
    assertEquals(Json.render(JsonValue.Num(BigDecimal("102.0"))), "102.0")

  test("a number Num built parses back to the same value"):
    // The two cases are only telling apart if one constructor decides between
    // them: Decimal(BigDecimal(102)) would render 102 and then not equal the
    // Int64(102) that parsing 102 produces. Num is that constructor.
    val built = Vector(JsonValue.Num(102), JsonValue.Num(102L), JsonValue.Num(BigDecimal(102)))

    built.foreach(number => assertEquals(Json.parse(Json.render(number)), Right(number)))

  test("a Double with a whole value goes through the exact-decimal constructor without growing a fractional part"):
    // The route a caller who really does hold a Double takes, now that there is
    // no Double overload: BigDecimal.exact(102.0) is 102 at scale zero, so it
    // lands in the Long case and renders 102, not 102.0. (BigDecimal.decimal
    // would not do: it goes through Double.toString and keeps the ".0".)
    assertEquals(Json.render(JsonValue.Num(BigDecimal.exact(102.0))), "102")
    assertEquals(Json.render(JsonValue.Num(BigDecimal.exact(102.5))), "102.5")

  test("Num matches either case and hands back an exact decimal"):
    // Kept so that a call site written when Num was one case class holding a
    // BigDecimal still compiles and still means the same thing.
    assertEquals(JsonValue.Int64(7L).numOpt, Some(BigDecimal(7)))
    assertEquals(JsonValue.Decimal(BigDecimal("2.5")).numOpt, Some(BigDecimal("2.5")))
    assertEquals(JsonValue.Str("7").numOpt, None)

    val matched = Json.parse("""[7,2.5,"7"]""").map(_.arrOpt.toVector.flatten.collect { case JsonValue.Num(n) => n })

    assertEquals(matched, Right(Vector(BigDecimal(7), BigDecimal("2.5"))))

  test("a number read as a Long truncates toward zero, whichever case it is in"):
    assertEquals(Json.decode[Long]("7"), Right(7L))
    assertEquals(Json.decode[Long]("2.9"), Right(2L))
    assertEquals(Json.decode[Long]("-2.9"), Right(-2L))
    assertEquals(JsonValue.Int64(7L).longOpt, Some(7L))
    assertEquals(JsonValue.Decimal(BigDecimal("2.9")).longOpt, Some(2L))
    assertEquals(JsonValue.Bool(true).longOpt, None)

  test("a Decimal with a huge positive or negative exponent does not allocate an unbounded BigInteger"):
    assertEquals(JsonValue.Decimal(BigDecimal("1e1000000000")).longOpt, None)
    assertEquals(JsonValue.Decimal(BigDecimal("-1e1000000000")).longOpt, None)
    assertEquals(JsonValue.Decimal(BigDecimal("1e-1000000000")).longOpt, Some(0L))
    assertEquals(Json.decode[Long]("1e6178").isLeft, true)

  test("a Decimal with a large positive scale extracts its whole part without computing 10^scale"):
    val largePositive = BigDecimal("1." + ("0" * 500_000) + "1")
    val largeNegative = BigDecimal("-1." + ("0" * 500_000) + "1")
    val maxBoundary   = BigDecimal("9223372036854775807." + ("0" * 100) + "9")
    val minBoundary   = BigDecimal("-9223372036854775808." + ("0" * 100) + "9")
    val pastMax       = BigDecimal("9223372036854775808." + ("0" * 100) + "1")
    val pastMin       = BigDecimal("-9223372036854775809." + ("0" * 100) + "1")
    val subUnitPos    = BigDecimal("0." + ("9" * 100))
    val subUnitNeg    = BigDecimal("-0." + ("9" * 100))

    assertEquals(JsonValue.Decimal(largePositive).longOpt, Some(1L))
    assertEquals(JsonValue.Decimal(largeNegative).longOpt, Some(-1L))
    assertEquals(JsonDecoder[Long].decode(JsonValue.Decimal(largePositive)), Right(1L))
    assertEquals(JsonValue.Decimal(maxBoundary).longOpt, Some(Long.MaxValue))
    assertEquals(JsonValue.Decimal(minBoundary).longOpt, Some(Long.MinValue))
    assertEquals(JsonValue.Decimal(pastMax).longOpt, None)
    assertEquals(JsonValue.Decimal(pastMin).longOpt, None)
    assertEquals(JsonValue.Decimal(subUnitPos).longOpt, Some(0L))
    assertEquals(JsonValue.Decimal(subUnitNeg).longOpt, Some(0L))

  test("a whole number past the Long range is refused as a Long rather than wrapped"):
    // BigDecimal.toLong keeps the low 64 bits, so without the check one past
    // Long.MaxValue read as Long.MinValue and 1e30 as whatever its low bits
    // were — a different identifier from the one the instance sent, with
    // nothing to say so.
    val onePastMax   = "9223372036854775808"
    val onePastMin   = "-9223372036854775809"
    val exponentForm = "1e30"

    assertEquals(
      Json.decode[Long](onePastMax).left.map(_.message),
      Left("expected a number that fits an int64, but it does not")
    )
    assert(Json.decode[Long](onePastMin).isLeft)
    assert(Json.decode[Long](exponentForm).isLeft)
    assertEquals(Json.parse(onePastMax).map(_.longOpt), Right(None))
    assertEquals(Json.parse(onePastMin).map(_.longOpt), Right(None))
    assertEquals(Json.parse(exponentForm).map(_.longOpt), Right(None))

  test("the Long boundary is inclusive, and a fractional part past it is truncated before the range check"):
    // Both ends of the range fit, however they were written; a number whose
    // whole part is Long.MaxValue fits too, because truncation comes first.
    assertEquals(Json.decode[Long]("9223372036854775807"), Right(Long.MaxValue))
    assertEquals(Json.decode[Long]("-9223372036854775808"), Right(Long.MinValue))
    assertEquals(Json.decode[Long]("9223372036854775807.0"), Right(Long.MaxValue))
    assertEquals(Json.decode[Long]("9223372036854775807.5"), Right(Long.MaxValue))
    assertEquals(Json.decode[Long]("-9223372036854775808.5"), Right(Long.MinValue))
    assertEquals(Json.decode[Long]("1e2"), Right(100L))
    assertEquals(Json.decode[Long]("9.223372036854775807e18"), Right(Long.MaxValue))

  test("the hash index is the smallest power of two at least twice the field count at every width"):
    assertEquals(JsonValue.indexSize(1), 2)
    assertEquals(JsonValue.indexSize(15), 32)
    assertEquals(JsonValue.indexSize(16), 32)
    assertEquals(JsonValue.indexSize(31), 64)
    assertEquals(JsonValue.indexSize(32), 64)
    assertEquals(JsonValue.indexSize(64), 128)
    assertEquals(JsonValue.indexSize(0x20000000), 0x40000000)

    Vector(1, 2, 8, 15, 16, 17, 31, 32, 33, 64, 500).foreach: fields =>
      val slots = JsonValue.indexSize(fields)

      assert(slots >= 2 * fields, s"$fields fields got $slots slots")
      assert(slots / 2 < 2 * fields || fields <= 1, s"$fields fields over-allocated $slots slots")
      assertEquals(Integer.bitCount(slots), 1, s"$slots slots is not a power of two")

  test("parsed empty containers, empty strings, and booleans reuse cached singletons"):
    assert(Json.parse("true").exists(_ eq JsonValue.True))
    assert(Json.parse("false").exists(_ eq JsonValue.False))
    assert(Json.parse("\"\"").exists(_ eq JsonValue.EmptyStr))
    assert(Json.parse("[]").exists(_ eq JsonValue.EmptyArr))
    assert(Json.parse("{}").exists(_ eq JsonValue.EmptyObj))
    assert(JsonValue.True.boolOpt eq JsonValue.SomeTrue)
    assert(JsonValue.False.boolOpt eq JsonValue.SomeFalse)
    val fields = JsonFields(Vector("t" -> JsonValue.True, "f" -> JsonValue.False))
    assert(fields.boolean("t") eq JsonValue.SomeTrue)
    assert(fields.boolean("f") eq JsonValue.SomeFalse)

  test("a string of five million characters decodes, because the transport's body bound is what limits size"):
    // jsoniter's own default caps one string at 4,194,304 characters, which a
    // contents or blob response — one base64 string holding a whole file —
    // reached at about three mebibytes of file, well inside the 16 MiB the
    // transport allows. The failure it produced said nothing about size.
    val text = "a" * 5_000_000

    assertEquals(Json.decode[Leaf](s"""{"name":"$text"}""").map(_.name.map(_.length)), Right(Some(5_000_000)))

  test("a body of about six mebibytes decodes through both entry points"):
    // Twice what the previous configuration named as its byte bound, so this
    // also shows that bound never applied to a body handed over as an array —
    // jsoniter adopts the array as its buffer and only checks maxBufSize when
    // it grows one while streaming.
    val element = s"""{"name":"${"x" * 1_000}"}"""
    val body    = Vector.fill(6_500)(element).mkString("[", ",", "]")

    assert(body.length > 6 * 1024 * 1024, s"the fixture is only ${body.length} bytes")
    assertEquals(Json.decode[Vector[Leaf]](body).map(_.size), Right(6_500))
    assertEquals(Json.decode[Vector[Leaf]](body.getBytes(StandardCharsets.UTF_8)).map(_.size), Right(6_500))

  test("the parser's size bound covers the transport's default body bound"):
    // A string can never hold more characters than the body held bytes, so a
    // character bound at least the byte bound covers every string the
    // transport lets through. The two constants are coupled, and this is the
    // direction the coupling has to hold in.
    assert(Json.MaxParsedBytes >= CodebergConfig.DefaultMaxResponseBodyBytes, Json.MaxParsedBytes)

  test("a parser exception with an empty or blank message is reported by its class, not by a second exception"):
    // reasonOf runs inside the catch that exists to stop exceptions escaping.
    // An earlier version took linesIterator.next() of the trimmed message,
    // which on "" throws NoSuchElementException from inside that handler.
    assertEquals(Json.reasonOf(new RuntimeException("")), "java.lang.RuntimeException")
    assertEquals(Json.reasonOf(new RuntimeException("  \n\t ")), "java.lang.RuntimeException")
    assertEquals(Json.reasonOf(new RuntimeException("\u0085")), "java.lang.RuntimeException")
    assertEquals(Json.reasonOf(new RuntimeException("\u00A0\u2028\u0085")), "java.lang.RuntimeException")
    assertEquals(Json.reasonOf(new RuntimeException()), "java.lang.RuntimeException")

  test("a parser exception's reason is its first line, stopping at ASCII and Unicode line terminators, bounded"):
    assertEquals(Json.reasonOf(new RuntimeException("first line\nsecond line")), "first line")
    assertEquals(Json.reasonOf(new RuntimeException("first line\rsecond line")), "first line")
    assertEquals(Json.reasonOf(new RuntimeException("first line\r\nsecond line")), "first line")
    assertEquals(Json.reasonOf(new RuntimeException("first line\u0085second line")), "first line")
    assertEquals(Json.reasonOf(new RuntimeException("first line\u2028second line")), "first line")
    assertEquals(Json.reasonOf(new RuntimeException("first line\u2029second line")), "first line")
    assertEquals(Json.reasonOf(new RuntimeException("\u2028actual")), "actual")
    assertEquals(Json.reasonOf(new RuntimeException("\u2029actual")), "actual")
    assertEquals(Json.reasonOf(new RuntimeException("\u0085actual")), "actual")
    assertEquals(Json.reasonOf(new RuntimeException("  \u2028actual")), "actual")
    assertEquals(Json.reasonOf(new RuntimeException("\u00A0\u2028actual")), "actual")
    assertEquals(Json.reasonOf(new RuntimeException("actual \u00A0\nsecond line")), "actual")
    assertEquals(Json.reasonOf(new RuntimeException("  padded  ")), "padded")
    assertEquals(Json.reasonOf(new RuntimeException("y" * 500)), ("y" * Json.MaxReasonLength) + "...")

  test("bound does not split a UTF-16 surrogate pair at MaxReasonLength"):
    val prefix  = "a" * (Json.MaxReasonLength - 1)
    val bounded = Json.bound(s"$prefix😀tail")

    assertEquals(bounded, s"$prefix...")

  test("codec map projections use collision-safe ordered maps for colliding keys"):
    val family = (0 until 12).foldLeft(Vector(""))((prefixes, _) =>
      prefixes.flatMap(prefix => Vector(s"${prefix}Aa", s"${prefix}BB")),
    )
    assertEquals(family.distinct.size, 4096)
    assertEquals(family.map(_.hashCode).distinct.size, 1)

    val entries       = family.zipWithIndex.map((key, index) => key -> JsonValue.Int64(index.toLong))
    val fields        = JsonFields(entries)
    val stringEntries =
      family.dropRight(1).zipWithIndex.map((key, index) => key -> JsonValue.Str(index.toString)) :+
        (family.last -> JsonValue.Int64(99L))
    val wrapper = JsonFields(Vector("cfg" -> JsonValue.Obj(stringEntries), "attrs" -> JsonValue.Obj(stringEntries)))

    val asMap     = fields.toMap
    val decoded   = Json.decode[Map[String, JsonValue]](Json.render(JsonValue.Obj(entries)))
    val strings   = wrapper.stringMap("cfg")
    val stats     = LanguageStatisticsDto.fromFields(fields).counts
    val formTexts =
      IssueFormFieldDto.fromFields(JsonFields(Vector("attributes" -> JsonValue.Obj(stringEntries)))).attributes

    assert(asMap.match
      case _: TreeMap[?, ?] => true;
      case _                => false)
    assert(strings.match
      case _: TreeMap[?, ?] => true;
      case _                => false)
    assert(stats.match
      case _: TreeMap[?, ?] => true;
      case _                => false)
    assert(formTexts.match
      case _: TreeMap[?, ?] => true;
      case _                => false)

    val emptyProjected = JsonFields.projectMap(Vector.empty[(String, JsonValue)])(_.longOpt)
    val emptyOrdered   = JsonFields.orderedMap(Vector.empty[(String, Long)])
    val emptyToMap     = JsonFields.Empty.toMap
    val emptyStringMap = wrapper.stringMap("absent")
    assert(emptyProjected.match
      case _: TreeMap[?, ?] => true;
      case _                => false)
    assertEquals(emptyProjected, Map.empty[String, Long])
    assert(emptyProjected eq emptyOrdered)
    assert(emptyProjected eq emptyToMap)
    assert(emptyProjected eq emptyStringMap)

    assertEquals(decoded, Right(asMap))
    assertEquals(asMap.keysIterator.toVector, family.sorted)
    assertEquals(asMap.get(family.head), Some(JsonValue.Int64(0L)))
    assertEquals(asMap.get(s"${family.head}Aa"), None)
    assertEquals(strings.size, 4095)
    assertEquals(strings.get(family.last), None)
    assertEquals(stats.get(family.last), Some(4095L))
    assertEquals(formTexts.get(family.last), Some("99"))

  test("render handles deeply nested arrays and objects iteratively without overflowing the stack"):
    val depth    = 20_000
    val nested   = (0 until depth).foldLeft[JsonValue](JsonValue.Int64(1L)): (inner, level) =>
      if level % 2 == 0 then JsonValue.Arr(Vector(inner))
      else JsonValue.Obj("n" -> inner)
    val expected =
      val prefix = StringBuilder()
      val suffix = StringBuilder()
      (depth - 1 to 0 by -1).foreach: level =>
        if level % 2 == 0 then prefix.append('[')
        else prefix.append("""{"n":""")
      (0 until depth).foreach: level =>
        if level % 2 == 0 then suffix.append(']')
        else suffix.append('}')
      s"${prefix.toString}1${suffix.toString}"

    assertEquals(Json.render(nested), expected)

    val deepArrays = (0 until 10_000).foldLeft[JsonValue](JsonValue.Int64(1L))((inner, _) => JsonValue.Arr(Vector(inner)))
    assertEquals(Json.render(deepArrays), ("[" * 10_000) + "1" + ("]" * 10_000))

    val deepObjects = (0 until 10_000).foldLeft[JsonValue](JsonValue.Int64(1L))((inner, _) =>
      JsonValue.Obj(Vector("a" -> inner))
    )
    assertEquals(Json.render(deepObjects), ("""{"a":""" * 10_000) + "1" + ("}" * 10_000))

  test("isNum identifies both number cases and rejects every non-number"):
    assert(JsonValue.Int64(1L).isNum)
    assert(JsonValue.Decimal(BigDecimal("1.5")).isNum)
    assert(JsonValue.Num(42).isNum)
    assert(!JsonValue.Null.isNum)
    assert(!JsonValue.Bool(true).isNum)
    assert(!JsonValue.Str("1").isNum)
    assert(!JsonValue.Arr(Vector.empty).isNum)
    assert(!JsonValue.Obj(Vector.empty).isNum)

  test("keys preserves object field order and returns empty for non-objects"):
    val obj = JsonValue.Obj("z" -> JsonValue.Int64(1L), "a" -> JsonValue.Str("two"))
    assertEquals(obj.keys, Vector("z", "a"))
    assertEquals(JsonValue.Obj(Vector.empty).keys, Vector.empty)
    assertEquals(JsonValue.Null.keys, Vector.empty)
    assertEquals(JsonValue.Bool(false).keys, Vector.empty)
    assertEquals(JsonValue.Int64(7L).keys, Vector.empty)
    assertEquals(JsonValue.Str("z").keys, Vector.empty)
    assertEquals(JsonValue.Arr(Vector.empty).keys, Vector.empty)

  test("Arr varargs apply builds single and multi-element arrays"):
    assertEquals(JsonValue.Arr(JsonValue.Int64(1L)), JsonValue.Arr(Vector(JsonValue.Int64(1L))))
    assertEquals(
      JsonValue.Arr(JsonValue.Int64(1L), JsonValue.Str("two"), JsonValue.Bool(true)),
      JsonValue.Arr(Vector(JsonValue.Int64(1L), JsonValue.Str("two"), JsonValue.Bool(true))),
    )
    assertEquals(Json.render(JsonValue.Arr(JsonValue.Int64(1L), JsonValue.Str("two"))), """[1,"two"]""")

  test("malformed containers missing commas fail at root without throwing"):
    Vector("[1 2]", """{"a":1 "b":2}""").foreach: body =>
      Json.parse(body) match
        case Left(failure) => assertEquals(failure.path, JsonPath.Root)
        case Right(value)  => fail(s"expected failure for $body, got $value")

  test("isNull identifies Null and rejects every other JsonValue variant"):
    assert(JsonValue.Null.isNull)
    Vector[JsonValue](
      JsonValue.Bool(true),
      JsonValue.Bool(false),
      JsonValue.Int64(1L),
      JsonValue.Decimal(BigDecimal("1.5")),
      JsonValue.Str("null"),
      JsonValue.Arr(Vector.empty),
      JsonValue.Obj(Vector.empty),
    ).foreach: value =>
      assert(!value.isNull, s"expected isNull to be false for $value")

  test("strOpt, boolOpt, objOpt, and field return None on non-matching variants and absent or null fields"):
    val fields     = Vector("present" -> JsonValue.Int64(1L), "nulled" -> JsonValue.Null)
    val obj        = JsonValue.Obj(fields)
    val nonObjects = Vector[JsonValue](
      JsonValue.Null,
      JsonValue.Bool(true),
      JsonValue.Bool(false),
      JsonValue.Int64(1L),
      JsonValue.Decimal(BigDecimal("1.5")),
      JsonValue.Str("text"),
      JsonValue.Arr(Vector.empty),
    )

    assertEquals(JsonValue.Str("text").strOpt, Some("text"))
    (nonObjects.filterNot(_.strOpt.isDefined) :+ obj).foreach: value =>
      assertEquals(value.strOpt, None)

    assertEquals(JsonValue.Bool(true).boolOpt, Some(true))
    assertEquals(JsonValue.Bool(false).boolOpt, Some(false))
    Vector[JsonValue](
      JsonValue.Null,
      JsonValue.Int64(1L),
      JsonValue.Decimal(BigDecimal("1.5")),
      JsonValue.Str("true"),
      JsonValue.Arr(Vector.empty),
      obj,
    ).foreach: value =>
      assertEquals(value.boolOpt, None)

    assertEquals(obj.objOpt, Some(fields))
    nonObjects.foreach: value =>
      assertEquals(value.objOpt, None)

    assertEquals(obj.field("present"), Some(JsonValue.Int64(1L)))
    assertEquals(obj.field("absent"), None)
    assertEquals(obj.field("nulled"), None)
    nonObjects.foreach: value =>
      assertEquals(value.field("present"), None)

  test("decimals wider than 34 digits preserve exact precision and round-trip without DECIMAL128 rounding"):
    val samples = Vector(
      "0." + ("9" * 40),
      "-0." + ("9" * 40),
      "123." + ("9" * 40),
      "-123." + ("9" * 40),
      "1234567890123456789012345678901234567890.12345678901234567890",
      "9223372036854775807." + ("9" * 40),
      "-9223372036854775808." + ("9" * 40),
    )

    samples.foreach: raw =>
      val expected = JsonValue.Decimal(BigDecimal(raw))
      assertEquals(Json.parse(raw), Right(expected), raw)
      assertEquals(Json.parse(raw).map(Json.render), Right(raw), raw)

  test("decimals wider than 34 digits truncate toward zero at 0, 123, Long.MaxValue, and Long.MinValue"):
    val zeroPos = "0." + ("9" * 40)
    val zeroNeg = "-0." + ("9" * 40)
    val midPos  = "123." + ("9" * 40)
    val midNeg  = "-123." + ("9" * 40)
    val maxPos  = "9223372036854775807." + ("9" * 40)
    val minNeg  = "-9223372036854775808." + ("9" * 40)
    val pastMax = "9223372036854775808." + ("0" * 40) + "1"
    val pastMin = "-9223372036854775809." + ("0" * 40) + "1"

    assertEquals(Json.decode[Long](zeroPos), Right(0L))
    assertEquals(Json.decode[Long](zeroNeg), Right(0L))
    assertEquals(Json.decode[Long](midPos), Right(123L))
    assertEquals(Json.decode[Long](midNeg), Right(-123L))
    assertEquals(Json.decode[Long](maxPos), Right(Long.MaxValue))
    assertEquals(Json.decode[Long](minNeg), Right(Long.MinValue))
    assertEquals(Json.parse(pastMax).map(_.longOpt), Right(None))
    assertEquals(Json.parse(pastMin).map(_.longOpt), Right(None))
    assert(Json.decode[Long](pastMax).isLeft)
    assert(Json.decode[Long](pastMin).isLeft)

  test("adversarial decimals exceeding jsoniter digit or scale limits remain rejected at root"):
    val tooManyDigits = "1." + ("1" * 310)
    val hugeScale     = "1e6179"
    val hugeNegScale  = "1e-6179"

    Vector(tooManyDigits, hugeScale, hugeNegScale).foreach: raw =>
      Json.parse(raw) match
        case Left(failure) =>
          assertEquals(failure.path, JsonPath.Root, raw)
          assert(failure.message.trim.nonEmpty, raw)
        case Right(value)  =>
          fail(s"expected digit/scale limit rejection for '$raw', got $value")

  test("invalid UTF-8 bytes and a leading UTF-8 BOM fail cleanly at root without throwing"):
    val badInputs: Vector[(String, Array[Byte])] = Vector(
      "invalid 0xFF byte in string" -> Array[Byte]('"', 0xFF.toByte, '"'),
      "truncated 2-byte UTF-8"      -> Array[Byte]('"', 0xC3.toByte, '"'),
      "overlong 2-byte UTF-8"       -> Array[Byte]('"', 0xC0.toByte, 0xAF.toByte, '"'),
      "UTF-8 BOM before object"     -> Array[Byte](0xEF.toByte, 0xBB.toByte, 0xBF.toByte, '{', '}'),
    )

    badInputs.foreach: (label, bytes) =>
      Json.parse(bytes) match
        case Left(failure) =>
          assertEquals(failure.path, JsonPath.Root, label)
          assert(failure.message.trim.nonEmpty, label)
        case Right(value)  =>
          fail(s"expected failure for $label, got $value")
