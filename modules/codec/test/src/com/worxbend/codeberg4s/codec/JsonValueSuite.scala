package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.JsonPath

import munit.FunSuite

/** Negative and boundary tests for [[JsonValue]] parsing (`readNumber`, `readArray`, `readObject`, and scalar tokens). */
final class JsonValueSuite extends FunSuite:

  test("readNumber rejects non-numeric and malformed numeric tokens at the root path"):
    val malformed = Vector("NaN", "Infinity", "+1", ".5", "-", "x", "}", "]", ",", "1.", "1e", "1e+")

    malformed.foreach: raw =>
      Json.parse(raw) match
        case Left(failure) =>
          assertEquals(failure.path, JsonPath.Root, raw)
          assert(failure.message.trim.nonEmpty, raw)
        case Right(value)  =>
          fail(s"expected failure for '$raw', got $value")

  test("readArray rejects malformed, unclosed, and bad-delimiter arrays at the root path"):
    val malformed = Vector("[", "[1", "[1,", "[1,]", "[1 2]", "[1,2", "[,]")

    malformed.foreach: raw =>
      Json.parse(raw) match
        case Left(failure) =>
          assertEquals(failure.path, JsonPath.Root, raw)
          assert(failure.message.trim.nonEmpty, raw)
        case Right(value)  =>
          fail(s"expected failure for '$raw', got $value")

    assertEquals(Json.parse("[]"), Right(JsonValue.Arr(Vector.empty)))

  test("readObject rejects malformed, unclosed, non-string-key, and bad-delimiter objects at the root path"):
    val malformed = Vector(
      "{",
      """{"a"""",
      """{"a":""",
      """{"a":1""",
      """{"a":1,""",
      """{"a":1,}""",
      """{"a":1 "b":2}""",
      """{1:2}""",
      """{"a" 1}""",
      """{,}""",
    )

    malformed.foreach: raw =>
      Json.parse(raw) match
        case Left(failure) =>
          assertEquals(failure.path, JsonPath.Root, raw)
          assert(failure.message.trim.nonEmpty, raw)
        case Right(value)  =>
          fail(s"expected failure for '$raw', got $value")

    assertEquals(Json.parse("{}"), Right(JsonValue.Obj(Vector.empty)))

  test("scalar token readers reject malformed literals and unclosed strings without throwing"):
    val malformed = Vector("n", "nu", "nul", "nuxl", "t", "tr", "tru", "f", "fal", "fals", "\"", "\"unterminated")

    malformed.foreach: raw =>
      Json.parse(raw) match
        case Left(failure) =>
          assertEquals(failure.path, JsonPath.Root, raw)
          assert(failure.message.trim.nonEmpty, raw)
        case Right(value)  =>
          fail(s"expected failure for '$raw', got $value")

  test("container builders and kind descriptions agree across variants"):
    val obj = JsonValue.Obj("a" -> JsonValue.Int64(1L), "b" -> JsonValue.Bool(true))
    val arr = JsonValue.Arr(JsonValue.Null, JsonValue.Str("x"), JsonValue.Decimal(BigDecimal("1.5")))

    assertEquals(obj.kind, "an object")
    assertEquals(arr.kind, "an array")
    assertEquals(JsonValue.Null.kind, "null")
    assertEquals(JsonValue.Bool(false).kind, "a boolean")
    assertEquals(JsonValue.Str("s").kind, "a string")
    assertEquals(arr.arrOpt, Some(Vector(JsonValue.Null, JsonValue.Str("x"), JsonValue.Decimal(BigDecimal("1.5")))))
    assertEquals(obj.arrOpt, None)

  test("Json.render preserves order across consecutive scalars, empty containers, and nested containers"):
    val doc = JsonValue.Obj(
      "n"      -> JsonValue.Null,
      "flag"   -> JsonValue.Bool(true),
      "id"     -> JsonValue.Int64(42L),
      "dec"    -> JsonValue.Decimal(BigDecimal("1.25")),
      "text"   -> JsonValue.Str("hello"),
      "emptyA" -> JsonValue.Arr(Vector.empty),
      "emptyO" -> JsonValue.Obj(Vector.empty),
      "arr"    -> JsonValue.Arr(
        JsonValue.Int64(1L),
        JsonValue.Str("a"),
        JsonValue.Arr(Vector.empty),
        JsonValue.Obj(Vector.empty),
        JsonValue.Obj("inner" -> JsonValue.Bool(false), "num" -> JsonValue.Int64(9L)),
        JsonValue.Arr(JsonValue.Int64(2L), JsonValue.Int64(3L)),
        JsonValue.Null,
      ),
      "tail"   -> JsonValue.Int64(99L),
    )

    val rendered = Json.render(doc)
    assertEquals(
      rendered,
      """{"n":null,"flag":true,"id":42,"dec":1.25,"text":"hello","emptyA":[],"emptyO":{},""" +
        """"arr":[1,"a",[],{},{"inner":false,"num":9},[2,3],null],"tail":99}""",
    )
    assertEquals(Json.parse(rendered), Right(doc))

  test("Json.render handles nesting deeper than MaxDepth without overflowing the stack"):
    val depth    = JsonValue.MaxDepth + 200
    val nested   = (0 until depth).foldLeft[JsonValue](JsonValue.Int64(7L))((acc, _) => JsonValue.Arr(Vector(acc)))
    val rendered = Json.render(nested)
    assert(rendered.startsWith("[".repeat(depth)))
    assert(rendered.endsWith("7" + "]".repeat(depth)))

  test("Decimal.longOpt handles zero, sub-unit values, and huge-scale decimals accurately"):
    assertEquals(JsonValue.Decimal(BigDecimal("0.0")).longOpt, Some(0L))
    assertEquals(JsonValue.Decimal(BigDecimal("0e100")).longOpt, Some(0L))
    assertEquals(JsonValue.Decimal(BigDecimal("0.5")).longOpt, Some(0L))
    assertEquals(JsonValue.Decimal(BigDecimal("-0.5")).longOpt, Some(0L))
    assertEquals(JsonValue.Decimal(BigDecimal("12." + "0" * 25 + "1")).longOpt, Some(12L))
    assertEquals(JsonValue.Decimal(BigDecimal("-12." + "0" * 25 + "1")).longOpt, Some(-12L))

  test("readObject rejects repeated keys on narrow objects with duplicated field message"):
    Vector(
      """{"a":1,"a":2}""",
      """{"k0":0,"k1":1,"k2":2,"k3":3,"k4":4,"k5":5,"k6":6,"k3":7}""",
    ).foreach: raw =>
      Json.parse(raw) match
        case Left(failure) =>
          assertEquals(failure.path, JsonPath.Root)
          assert(failure.message.contains("duplicated field"), failure.message)
        case Right(value)  =>
          fail(s"expected duplicate key failure for '$raw', got $value")

  test("trailing root tokens are rejected at the root path"):
    val trailing = Vector(
      """{"a":1}{"b":2}""",
      """{"a":1} trailing""",
      """[1] 2""",
      """true false""",
      """123 456""",
      """"ok" "extra"""",
      """null 0""",
    )

    trailing.foreach: raw =>
      Json.parse(raw) match
        case Left(failure) =>
          assertEquals(failure.path, JsonPath.Root, raw)
          assert(failure.message.trim.nonEmpty, raw)
        case Right(value)  =>
          fail(s"expected trailing-token failure for '$raw', got $value")

  test("escaped surrogate pairs decode while escaped unpaired surrogates fail at the root path"):
    assertEquals(Json.parse(""""\uD83D\uDE00""""), Right(JsonValue.Str("😀")))
    assertEquals(Json.parse("""{"k":"\uD83D\uDE00"}"""), Right(JsonValue.Obj("k" -> JsonValue.Str("😀"))))

    val unpaired = Vector(
      """"\uD800"""",
      """"\uD800a"""",
      """"\uDC00"""",
      """"a\uDC00"""",
      """"\uDC00\uD800"""",
      """{"\uD800":"v"}""",
    )

    unpaired.foreach: raw =>
      Json.parse(raw) match
        case Left(failure) =>
          assertEquals(failure.path, JsonPath.Root, raw)
          assert(failure.message.trim.nonEmpty, raw)
        case Right(value)  =>
          fail(s"expected unpaired-surrogate failure for '$raw', got $value")
