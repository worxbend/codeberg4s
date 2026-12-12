package com.worxbend.codeberg4s.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{Json, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.organizations.wire.TeamDto

import munit.FunSuite

/** Contract tests for [[SearchEnvelopeDto]] around `ok`, `data` container leniency, non-object roots, and `$.data[n]`
  * failure paths.
  */
final class SearchEnvelopeDtoSuite extends FunSuite:

  test("EntriesKey names the data field"):
    assertEquals(SearchEnvelopeDto.EntriesKey, "data")

  test("ok decodes booleans and folds absent, null, and non-boolean values to None"):
    assertEquals(decodeStrings("""{"ok":true,"data":[]}"""), SearchEnvelopeDto(Some(true), Vector.empty))
    assertEquals(decodeStrings("""{"ok":false,"data":[]}"""), SearchEnvelopeDto(Some(false), Vector.empty))
    Vector(
      """{"data":[]}""",
      """{"ok":null,"data":[]}""",
      """{"ok":"true","data":[]}""",
      """{"ok":1,"data":[]}""",
      """{"ok":[],"data":[]}""",
      """{"ok":{},"data":[]}""",
    ).foreach: body =>
      assertEquals(decodeStrings(body), SearchEnvelopeDto(None, Vector.empty))

  test("data returns Vector.empty when empty, absent, null, or of a non-array kind"):
    Vector(
      """{"ok":true,"data":[]}""",
      """{"ok":true}""",
      """{"ok":true,"data":null}""",
      """{"ok":true,"data":"not-an-array"}""",
      """{"ok":true,"data":7}""",
      """{"ok":true,"data":true}""",
      """{"ok":true,"data":{}}""",
    ).foreach: body =>
      assertEquals(decodeStrings(body), SearchEnvelopeDto(Some(true), Vector.empty))

  test("data decodes elements in order when present"):
    assertEquals(
      decodeStrings("""{"ok":true,"data":["first","second"]}"""),
      SearchEnvelopeDto(Some(true), Vector("first", "second")),
    )

  test("non-object roots fail at JsonPath.Root with the observed kind"):
    Vector(
      "[]"     -> "expected an object but found an array",
      "null"   -> "expected an object but found null",
      "7"      -> "expected an object but found a number",
      "true"   -> "expected an object but found a boolean",
      "\"ok\"" -> "expected an object but found a string",
    ).foreach: (body, expectedMessage) =>
      assertEquals(
        Json.decode[SearchEnvelopeDto[String]](body),
        Left(DecodeFailure(JsonPath.Root, expectedMessage)),
      )

  test("element decode failures inside data report $.data[n] and retain nested member paths"):
    assertEquals(
      Json.decode[SearchEnvelopeDto[String]]("""{"ok":true,"data":["ok",7]}"""),
      Left(DecodeFailure(JsonPath.Root.field("data").index(1), "expected a string but found a number")),
    )

    assertEquals(
      Json
        .decode[SearchEnvelopeDto[TeamDto]]("""{"ok":true,"data":[{"id":1,"name":"a"},null]}""")
        .swap
        .toOption
        .map(_.path.render),
      Some("$.data[1]"),
    )

    assertEquals(
      Json
        .decode[SearchEnvelopeDto[TeamDto]](
          """{"ok":true,"data":[{"id":1,"name":"a"},{"id":2,"name":"b","units":["repo.code",false]}]}"""
        )
        .swap
        .toOption
        .map(_.path.render),
      Some("$.data[1].units[1]"),
    )

  test("WireModel conversion of decoded data preserves $.data[n] failure paths"):
    val converted = Json
      .decode[SearchEnvelopeDto[TeamDto]]("""{"ok":true,"data":[{"id":1,"name":"a"},{"id":2}]}""")
      .flatMap(envelope => WireModel.all(JsonPath.Root.field(SearchEnvelopeDto.EntriesKey), envelope.data))

    assertEquals(converted.swap.toOption.map(_.path.render), Some("$.data[1].name"))

  private def decodeStrings(body: String): SearchEnvelopeDto[String] =
    Json.decode[SearchEnvelopeDto[String]](body) match
      case Right(envelope) => envelope
      case Left(failure)   => fail(s"expected envelope to decode, got ${failure.path.render}: ${failure.message}")
