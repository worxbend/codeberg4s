package com.worxbend.codeberg4s.client

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.WireModel
import com.worxbend.codeberg4s.core.{Decode, DecodeFailure, ListEnvelope, ResponseBody}
import com.worxbend.codeberg4s.wire.SearchEnvelopeDto

import munit.FunSuite

final class WireDecodeSuite extends FunSuite:

  private final case class Item(value: String) extends WireModel[String]:
    override def toDomainAt(at: JsonPath): Either[DecodeFailure, String] = Right(value)

  private def sensitiveDecode[A](result: Either[DecodeFailure, A]): Decode[A] =
    new Decode[A]:
      override def apply(body: ResponseBody): Either[DecodeFailure, A] = result
      override def sensitive: Boolean                                  = true

  test("single preserves sensitive flag and maps domain conversion"):
    val decoder = WireDecode.single(sensitiveDecode(Right(Item("ok"))))(_.toDomain)

    assert(decoder.sensitive)
    assertEquals(decoder(ResponseBody.utf8("{}")), Right("ok"))

  test("model preserves sensitive flag and converts WireModel via toDomain"):
    val okDecoder   = WireDecode.model(sensitiveDecode(Right(Item("ok"))))
    val failDecoder = WireDecode.model(sensitiveDecode(Right(FailingItem())))

    assert(okDecoder.sensitive)
    assert(failDecoder.sensitive)
    assertEquals(okDecoder(ResponseBody.utf8("{}")), Right("ok"))
    assertEquals(failDecoder(ResponseBody.utf8("{}")), Left(DecodeFailure(JsonPath.Root.field("id"), "missing id")))

  test("pure preserves sensitive flag and maps total conversion"):
    val decoder = WireDecode.pure(sensitiveDecode(Right(Item("ok"))))(_.value.length)

    assert(decoder.sensitive)
    assertEquals(decoder(ResponseBody.utf8("{}")), Right(2))

  test("vector and searchResults preserve sensitive flag"):
    val vecDecoder = WireDecode.vector(sensitiveDecode(Right(Vector(Item("a")))))
    val searchDecoder = WireDecode.searchResults(sensitiveDecode(Right(SearchEnvelopeDto(Some(true), Vector(Item("b"))))))

    assert(vecDecoder.sensitive)
    assert(searchDecoder.sensitive)
    assertEquals(vecDecoder(ResponseBody.utf8("[]")), Right(Vector("a")))
    assertEquals(searchDecoder(ResponseBody.utf8("{}")), Right(Vector("b")))

  private final case class FailingItem() extends WireModel[String]:

    override def toDomainAt(at: JsonPath): Either[DecodeFailure, String] =
      Left(DecodeFailure(at.field("id"), "missing id"))

  test("envelope preserves sensitive flag and roots element conversion failures at entriesKey"):
    final case class Entries(items: Vector[FailingItem])
    val decoder = WireDecode.envelope(sensitiveDecode(Right(Entries(Vector(FailingItem())))), "entries")(_.items)

    assert(decoder.sensitive)
    assertEquals(
      decoder(ResponseBody.utf8("{}")),
      Left(DecodeFailure(JsonPath.Root.field("entries").index(0).field("id"), "missing id")),
    )

  test("listEnvelope preserves sensitive flag, extracts bounded totalCount, and roots failures at entriesKey"):
    final case class PagedEntries[A](items: Vector[A], total: Option[Long])
    val okDecoder       = WireDecode.listEnvelope(
      sensitiveDecode(Right(PagedEntries(Vector(Item("a")), Some(42L)))),
      "entries",
    )(_.items, _.total)
    val overflowDecoder = WireDecode.listEnvelope(
      sensitiveDecode(Right(PagedEntries(Vector(Item("a")), Some(Long.MaxValue)))),
      "entries",
    )(_.items, _.total)
    val failDecoder     = WireDecode.listEnvelope(
      sensitiveDecode(Right(PagedEntries(Vector(FailingItem()), Some(1L)))),
      "entries",
    )(_.items, _.total)

    assert(okDecoder.sensitive)
    assertEquals(okDecoder(ResponseBody.utf8("{}")), Right(ListEnvelope(Vector("a"), Some(42))))
    assertEquals(overflowDecoder(ResponseBody.utf8("{}")), Right(ListEnvelope(Vector("a"), None)))
    assertEquals(
      failDecoder(ResponseBody.utf8("{}")),
      Left(DecodeFailure(JsonPath.Root.field("entries").index(0).field("id"), "missing id")),
    )

  test("optional preserves sensitive flag and treats blank body as None"):
    val decoder = WireDecode.optional(sensitiveDecode(Right("token-secret")))

    assert(decoder.sensitive)
    assertEquals(decoder(ResponseBody.utf8("   \t\n ")), Right(None))
    assertEquals(decoder(ResponseBody.utf8("payload")), Right(Some("token-secret")))
