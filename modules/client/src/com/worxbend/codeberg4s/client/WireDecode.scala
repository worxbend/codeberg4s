package com.worxbend.codeberg4s.client

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.WireModel
import com.worxbend.codeberg4s.core.{Decode, DecodeFailure, ListEnvelope, ResponseBody}
import com.worxbend.codeberg4s.wire.SearchEnvelopeDto

/** Joins the two halves of reading a response: parse the wire DTO, then project it into the domain.
  *
  * `modules/codec` deliberately splits those steps — `Json.decoder[D]` knows the JSON shape and `D.toDomain` knows what
  * the domain cannot do without — and every endpoint in this module needs them composed the same way. Doing that once
  * here keeps the composition, and therefore the failure contract, identical for every operation: a failure from either
  * half arrives as the same [[com.worxbend.codeberg4s.core.DecodeFailure]], which
  * [[com.worxbend.codeberg4s.core.ApiPipeline]] lifts into [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]]
  * with a bounded body snippet.
  *
  * Internal: this is the seam every future endpoint wave uses, not something a caller of the library ever names.
  */
private[codeberg4s] object WireDecode:

  /** A decoder that reads one wire document as `D` and converts it, stopping at the first failure.
    *
    * "Single" describes the wire side, not the domain side: the body is one JSON value handed to one projection. That
    * covers the endpoints answering with a single object, and equally the envelope-shaped ones whose one object carries
    * a list, because there the projection — not this helper — decides the base path of the nested array.
    *
    * @param wire
    *   the codec module's reader for the wire DTO
    * @param toDomain
    *   the DTO's own projection, which reports the JSON path of whatever the domain required and did not get
    */
  def single[D, A](wire: Decode[D])(toDomain: D => Either[DecodeFailure, A]): Decode[A] =
    new Decode[A]:
      override def apply(body: ResponseBody): Either[DecodeFailure, A] = wire(body).flatMap(toDomain)
      override def sensitive: Boolean                                  = wire.sensitive

  /** A decoder that reads one [[com.worxbend.codeberg4s.codec.WireModel]] document as `D` and converts it via
    * [[com.worxbend.codeberg4s.codec.WireModel.toDomain]].
    */
  def model[D <: WireModel[A], A](wire: Decode[D]): Decode[A] =
    single(wire)(_.toDomain)

  /** A decoder that reads one wire document as `D` and converts it with a total projection. */
  def pure[D, A](wire: Decode[D])(convert: D => A): Decode[A] =
    new Decode[A]:
      override def apply(body: ResponseBody): Either[DecodeFailure, A] = wire(body).map(convert)
      override def sensitive: Boolean                                  = wire.sensitive

  /** A decoder for a response whose whole body is a JSON array, converted element by element.
    *
    * This is [[single]] with the one detail every list endpoint would otherwise repeat filled in: the array is the
    * whole body, so the base path handed to each element is [[com.worxbend.codeberg4s.JsonPath.Root]] and the paths the
    * elements report read as `[0].name` rather than something rooted at a field that does not exist. Writing that once
    * means a list endpoint names its DTO and nothing else.
    *
    * The conversion itself needs no argument because [[com.worxbend.codeberg4s.codec.WireModel.toDomainAt]] is what
    * `D <: WireModel[A]` promises. That is also what fixes `A`: naming the DTO names the domain model it converts into.
    *
    * Use [[searchResults]] for the `{"ok", "data"}` search envelope, and [[single]] for any other envelope object,
    * because then the base path is that envelope's field, not the root — see
    * [[com.worxbend.codeberg4s.codec.WireModel.all]], which takes the path.
    *
    * @param wire
    *   the codec module's reader for the array of wire DTOs
    */
  def vector[D <: WireModel[A], A](wire: Decode[Vector[D]]): Decode[Vector[A]] =
    single(wire)(dtos => WireModel.all(JsonPath.Root, dtos))

  /** A decoder for an envelope object carrying a list of DTOs under `entriesKey`.
    *
    * Unwraps the envelope's entries through [[WireModel.all]] rooted at `JsonPath.Root.field(entriesKey)`, so element
    * failures report `$.<entriesKey>[n]...` consistently across envelope shapes.
    */
  def envelope[E, D <: WireModel[A], A](wire: Decode[E], entriesKey: String)(
      entries: E => Vector[D]
  ): Decode[Vector[A]] =
    val entriesPath = JsonPath.Root.field(entriesKey)
    single(wire)(envelope => WireModel.all(entriesPath, entries(envelope)))

  /** A decoder for a paged-envelope object carrying a list of DTOs under `entriesKey` and an optional body total.
    *
    * Unwraps the envelope's entries through [[WireModel.all]] rooted at `JsonPath.Root.field(entriesKey)`, and converts
    * the body total via [[ListEnvelope.countOf]].
    */
  def listEnvelope[E, D <: WireModel[A], A](wire: Decode[E], entriesKey: String)(
      entries: E => Vector[D],
      totalCount: E => Option[Long],
  ): Decode[ListEnvelope[A]] =
    val entriesPath = JsonPath.Root.field(entriesKey)
    single(wire): envelope =>
      WireModel
        .all(entriesPath, entries(envelope))
        .map(items => ListEnvelope(items, ListEnvelope.countOf(totalCount(envelope))))

  /** A decoder for the `{"ok", "data"}` envelope Forgejo's search endpoints return, converted element by element.
    *
    * This is [[vector]] for the one envelope several groups share: the base path handed to each element is
    * [[com.worxbend.codeberg4s.wire.SearchEnvelopeDto.EntriesKey]] under the root, the same key the codec reader takes
    * the array from, so an element failure reads as `$.data[1].login` and the two can never disagree.
    *
    * @param wire
    *   the codec module's reader for the search envelope of wire DTOs
    */
  def searchResults[D <: WireModel[A], A](wire: Decode[SearchEnvelopeDto[D]]): Decode[Vector[A]] =
    envelope(wire, SearchEnvelopeDto.EntriesKey)(_.data)

  /** A decoder for an endpoint that declares `204` beside `200`/`201`, where an absent body is a success.
    *
    * Both statuses are `2xx`, so both reach the decoder; reading a blank body as `None` lets one method serve both
    * without the caller knowing in advance which status the instance will send. Blank means empty or whitespace-only,
    * so an instance that pads a `204` is still understood. Anything else goes to `present`, so a malformed body still
    * fails rather than being read as "nothing".
    *
    * @param present
    *   the decoder for the body when there is one
    */
  def optional[A](present: Decode[A]): Decode[Option[A]] =
    new Decode[Option[A]]:
      override def apply(body: ResponseBody): Either[DecodeFailure, Option[A]] =
        if body.isBlank then Right(None) else present(body).map(Some.apply)
      override def sensitive: Boolean                                          = present.sensitive
