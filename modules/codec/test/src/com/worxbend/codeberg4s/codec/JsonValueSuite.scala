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
