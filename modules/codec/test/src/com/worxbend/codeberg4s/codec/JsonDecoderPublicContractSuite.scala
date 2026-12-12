package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.repositories.actions.wire.WorkflowRunsEnvelopeDto
import com.worxbend.codeberg4s.wire.SearchEnvelopeDto

import munit.FunSuite

/** Public codec factories and primitive readers are consumer seams, independent of the checked built-in DTO readers. */
final class JsonDecoderPublicContractSuite extends FunSuite:
  private val wrongKinds =
    Vector[JsonValue](JsonValue.Null, JsonValue.Num(7), JsonValue.Arr(Vector.empty), JsonValue.Obj(Vector.empty))

  test("public string reader never coerces unrelated JSON kinds"):
    assertEquals(JsonDecoder[String].decode(JsonValue.Str("value")), Right("value"))
    (wrongKinds :+ JsonValue.Bool(true)).foreach: value =>
      assertEquals(
        JsonDecoder[String].decode(value),
        Left(DecodeFailure(JsonPath.Root, s"expected a string but found ${value.kind}"))
      )

  test("public boolean reader accepts both values and rejects non-booleans"):
    List(true, false).foreach(value => assertEquals(JsonDecoder[Boolean].decode(JsonValue.Bool(value)), Right(value)))
    (wrongKinds :+ JsonValue.Str("true")).foreach: value =>
      assertEquals(
        JsonDecoder[Boolean].decode(value),
        Left(DecodeFailure(JsonPath.Root, s"expected a boolean but found ${value.kind}"))
      )

  test("public long reader keeps int64 bounds and the documented fractional truncation"):
    List(Long.MinValue, 0L, Long.MaxValue).foreach(value =>
      assertEquals(JsonDecoder[Long].decode(JsonValue.Num(value)), Right(value))
    )
    assertEquals(JsonDecoder[Long].decode(JsonValue.Num(BigDecimal("-12.75"))), Right(-12L))
    assertEquals(
      JsonDecoder[Long].decode(JsonValue.Num(BigDecimal("9223372036854775808"))),
      Left(DecodeFailure(JsonPath.Root, "expected a number that fits an int64, but it does not"))
    )
    assertEquals(
      JsonDecoder[Long].decode(JsonValue.Str("7")),
      Left(DecodeFailure(JsonPath.Root, "expected a number but found a string"))
    )

  test("identity exposes the parsed value unchanged and map readers preserve explicit null values"):
    (wrongKinds :+ JsonValue.Str("raw")).foreach(value => assertEquals(JsonDecoder[JsonValue].decode(value), Right(value)))
    val value = JsonValue.Obj(Vector("name" -> JsonValue.Str("field"), "nullable" -> JsonValue.Null))
    assertEquals(
      JsonDecoder[Map[String, JsonValue]].decode(value),
      Right(Map("name" -> JsonValue.Str("field"), "nullable" -> JsonValue.Null))
    )
    assertEquals(
      JsonDecoder[Map[String, JsonValue]].decode(JsonValue.Null),
      Left(DecodeFailure(JsonPath.Root, "expected an object but found null"))
    )

  test("fallible object factory preserves a caller's build failure and rejects a non-object before building"):
    val failure = DecodeFailure(JsonPath.Root.field("name"), "name is absent")
    val reader  = JsonDecoder.objectOfEither(fields => fields.text("name").toRight(failure))
    assertEquals(reader.decode(JsonValue.Obj(Vector("name" -> JsonValue.Str("ready")))), Right("ready"))
    assertEquals(reader.decode(JsonValue.Obj(Vector.empty)), Left(failure))
    assertEquals(
      reader.decode(JsonValue.Arr(Vector.empty)),
      Left(DecodeFailure(JsonPath.Root, "expected an object but found an array"))
    )

  test("mapped public readers retain success and the original failure on direct decode"):
    val reader = JsonDecoder[String].map(_.length)
    assertEquals(reader.decode(JsonValue.Str("abc")), Right(3))
    assertEquals(
      reader.decode(JsonValue.Bool(false)),
      Left(DecodeFailure(JsonPath.Root, "expected a string but found a boolean"))
    )

  test("ordinary leaf readers retain their failure at root and reanchor it when placed in an array"):
    val reader = JsonDecoder.arrayOf(JsonDecoder[String])
    assertEquals(
      reader.decode(JsonValue.Arr(Vector(JsonValue.Str("first"), JsonValue.Bool(false)))),
      Left(DecodeFailure(JsonPath.Root.index(1), "expected a string but found a boolean"))
    )
    assertEquals(
      JsonDecoder[String].decodeAt(JsonValue.Bool(false), JsonPath.Root),
      Left(DecodeFailure(JsonPath.Root, "expected a string but found a boolean"))
    )

  test("legacy all projection preserves first-failure behavior and does not silently discard bad members"):
    assertEquals(JsonDecoder.all[String](Vector(JsonValue.Str("one"), JsonValue.Str("two"))), Right(Vector("one", "two")))
    assertEquals(
      JsonDecoder.all[String](Vector(JsonValue.Bool(false), JsonValue.Str("not visited"))),
      Left(DecodeFailure(JsonPath.Root, "expected a string but found a boolean"))
    )
    assertEquals(JsonDecoder.all[String](Vector.empty), Right(Vector.empty))

  test("arrayOf preserves nested field paths from objectOfEither and custom decoders"):
    val elementReader =
      JsonDecoder.objectOfEither(fields =>
        fields.text("name").toRight(DecodeFailure(JsonPath.Root.field("name"), "name is absent"))
      )
    val arrayReader   = JsonDecoder.arrayOf(elementReader)
    val valid         = JsonValue.Obj(Vector("name" -> JsonValue.Str("ok")))
    val missingName   = JsonValue.Obj(Vector.empty)

    assertEquals(
      arrayReader.decode(JsonValue.Arr(Vector(valid, missingName))),
      Left(DecodeFailure(JsonPath.Root.index(1).field("name"), "name is absent"))
    )
    assertEquals(
      arrayReader.decode(JsonValue.Arr(Vector(valid, JsonValue.Null))),
      Left(DecodeFailure(JsonPath.Root.index(1), "expected an object but found null"))
    )

    val customReader: JsonDecoder[String] = _ =>
      Left(DecodeFailure(JsonPath.of("nested", "field"), "bad nested field"))
    assertEquals(
      JsonDecoder.vector(using customReader).decode(JsonValue.Arr(Vector(JsonValue.Null, JsonValue.Null))),
      Left(DecodeFailure(JsonPath.Root.index(0).field("nested").field("field"), "bad nested field"))
    )
    assertEquals(
      elementReader.decodeAt(missingName, JsonPath.Root),
      Left(DecodeFailure(JsonPath.Root.field("name"), "name is absent"))
    )

  test("mapped contextual and non-contextual array element readers preserve path behavior"):
    val mappedLeaf    = JsonDecoder[String].map(_.toUpperCase)
    val mappedChecked =
      JsonDecoder.checkedObjectOf(_.text("k"))((fields, at) => NestedMembers.strings(fields, at, "tags")).map(identity)

    assert(!mappedLeaf.needsPath)
    assert(!mappedChecked.needsPath)
    assertEquals(
      JsonDecoder.arrayOf(mappedLeaf).decode(JsonValue.Arr(JsonValue.Str("a"), JsonValue.Bool(true))),
      Left(DecodeFailure(JsonPath.Root.index(1), "expected a string but found a boolean"))
    )
    assertEquals(
      JsonDecoder.arrayOf(mappedChecked).decode(
        JsonValue.Arr(JsonValue.Obj("k" -> JsonValue.Str("ok"), "tags" -> JsonValue.Arr(JsonValue.Int64(1))))
      ),
      Left(DecodeFailure(JsonPath.Root.index(0).field("tags").index(0), "expected a string but found a number"))
    )

  test("envelopeOf preserves container leniency, object checking, and composed element paths"):
    final case class Envelope(count: Option[Long], items: Vector[String])
    val reader = JsonDecoder.envelopeOf[String, Envelope]("items")((fields, decoded) =>
      Envelope(fields.number("count"), decoded)
    )

    assert(reader.needsPath)
    assertEquals(reader.decode(JsonValue.Null), Left(DecodeFailure(JsonPath.Root, "expected an object but found null")))
    assertEquals(
      reader.decode(JsonValue.Obj("count" -> JsonValue.Int64(2), "items" -> JsonValue.Null)),
      Right(Envelope(Some(2L), Vector.empty))
    )
    assertEquals(
      JsonDecoder.arrayOf(reader).decode(
        JsonValue.Arr(
          JsonValue.Obj("items" -> JsonValue.Arr(JsonValue.Str("ok"))),
          JsonValue.Obj("items" -> JsonValue.Arr(JsonValue.Str("ok"), JsonValue.Bool(true))),
        )
      ),
      Left(DecodeFailure(JsonPath.Root.index(1).field("items").index(1), "expected a string but found a boolean")),
    )

  test("WireModel, SearchEnvelopeDto, and WorkflowRunsEnvelopeDto are covariant in their element type"):
    val model: WireModel[String]              = (_: JsonPath) => Right("ok")
    val widenedModel: WireModel[CharSequence] = model
    assertEquals(widenedModel.toDomain, Right("ok"))

    val search: SearchEnvelopeDto[String]              = SearchEnvelopeDto(Some(true), Vector("hit"))
    val widenedSearch: SearchEnvelopeDto[CharSequence] = search
    assertEquals(widenedSearch.data, Vector("hit"))

    val runs: WorkflowRunsEnvelopeDto[String]              = WorkflowRunsEnvelopeDto(Some(1L), Vector("run"))
    val widenedRuns: WorkflowRunsEnvelopeDto[CharSequence] = runs
    assertEquals(widenedRuns.entries, Vector("run"))

  test("decodeAt at a non-root path preserves success and rebases failures for non-contextual decoders"):
    val nonRoot      = JsonPath.of("outer").index(2)
    val stringReader = JsonDecoder[String]
    val mappedReader = stringReader.map(_.length)
    val objectReader = JsonDecoder.objectOfEither(fields =>
      fields.text("name").toRight(DecodeFailure(JsonPath.Root.field("name"), "name is absent"))
    )

    assert(!stringReader.needsPath)
    assert(!mappedReader.needsPath)
    assert(!objectReader.needsPath)

    assertEquals(stringReader.decodeAt(JsonValue.Str("ok"), nonRoot), Right("ok"))
    assertEquals(
      stringReader.decodeAt(JsonValue.Bool(false), nonRoot),
      Left(DecodeFailure(nonRoot, "expected a string but found a boolean")),
    )

    assertEquals(mappedReader.decodeAt(JsonValue.Str("abc"), nonRoot), Right(3))
    assertEquals(
      mappedReader.decodeAt(JsonValue.Int64(7L), nonRoot),
      Left(DecodeFailure(nonRoot, "expected a string but found a number")),
    )

    assertEquals(objectReader.decodeAt(JsonValue.Obj("name" -> JsonValue.Str("ok")), nonRoot), Right("ok"))
    assertEquals(
      objectReader.decodeAt(JsonValue.Obj(Vector.empty), nonRoot),
      Left(DecodeFailure(nonRoot.field("name"), "name is absent")),
    )
    assertEquals(
      objectReader.decodeAt(JsonValue.Null, nonRoot),
      Left(DecodeFailure(nonRoot, "expected an object but found null")),
    )
