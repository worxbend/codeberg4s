package com.worxbend.codeberg4s.repositories.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, JsonValue, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.repositories.RepositoryContent

import scala.annotation.tailrec

/** The two shapes `GET /repos/{owner}/{repo}/contents/{filepath}` answers with, plus the one it must not.
  *
  * '''Why this is an enum and not a case class.''' The response is an untagged union discriminated only by the JSON
  * kind of the top-level value: an object for a single entry, an array for a directory. `docs/HAZARDS.md` §3 measured
  * both against the live instance and showed the pinned spec declaring only the object arm, which is why every
  * generated client gets this endpoint wrong. There is no discriminator field to read — the decision is made by looking
  * at what kind of JSON value arrived, and by nothing else.
  *
  * [[RepositoryContentDto.Unexpected]] exists because the public [[RepositoryContentDto.fromJson]] projection is total.
  * A third top-level shape (null, a string, a number, a boolean) becomes a value naming its kind, and [[toDomain]]
  * turns it into a [[com.worxbend.codeberg4s.core.DecodeFailure]] — the same failure any other unusable payload
  * produces, at the same place in the pipeline.
  */
enum RepositoryContentDto:

  /** The body was a JSON object: the path addressed one entry. */
  case Single(entry: ContentEntryDto)

  /** The body was a JSON array: the path addressed a directory. */
  case Listing(entries: Vector[ContentEntryDto])

  /** The body was neither, or was an array holding something that is not an entry.
    *
    * @param shape
    *   a short description of what arrived, for the failure message. Never the payload itself — bounding a body excerpt
    *   is [[com.worxbend.codeberg4s.core.ApiPipeline]]'s job, and it does it once for every endpoint
    */
  case Unexpected(shape: String)

  /** Converts to the domain.
    *
    * Fails when the body was neither a JSON object nor a JSON array of objects, and when any entry could not be
    * converted — the latter at the entry's own path, index included for a directory.
    */
  def toDomain: Either[DecodeFailure, RepositoryContent] =
    this match
      case Single(entry)     =>
        entry.toDomainAt(JsonPath.Root).map(RepositoryContent.File.apply)
      case Listing(entries)  =>
        WireModel
          .all(JsonPath.Root, entries)
          .map(RepositoryContent.Directory.apply)
      case Unexpected(shape) =>
        Left(DecodeFailure(JsonPath.Root, s"expected a contents object or an array of them, got $shape"))

object RepositoryContentDto:

  /** Reads whichever arm arrived.
    *
    * Branches on the parsed JSON kind, because that is the only discriminator the endpoint offers. Array members are
    * decoded at their original positions before projection; a non-object member fails at its own path. The public
    * [[fromJson]] projection remains infallible, including its `Unexpected` arm. The raw value goes no further than
    * this object: what leaves is a typed DTO, so no `JsonValue` reaches the domain or a caller.
    */
  given JsonDecoder[RepositoryContentDto] =
    JsonDecoder.contextual: (value, at) =>
      value match
        case JsonValue.Arr(elements) => JsonDecoder.allAt[ContentEntryDto](at, elements).map(Listing.apply)
        case other                   => Right(fromJson(other))

  /** Branches on the JSON kind of an already-parsed body. Total by construction — every shape maps to a case. */
  def fromJson(value: JsonValue): RepositoryContentDto =
    value match
      case obj: JsonValue.Obj      => Single(ContentEntryDto.fromFields(JsonFields.from(obj)))
      case JsonValue.Arr(elements) => listing(elements)
      case other                   => Unexpected(other.kind)

  /** An array is a directory only if every element is an object; anything else is a shape this endpoint does not have. */
  private def listing(elements: Vector[JsonValue]): RepositoryContentDto =
    if elements.isEmpty then Listing(Vector.empty)
    else
      val builder = Vector.newBuilder[ContentEntryDto]
      builder.sizeHint(elements.size)

      @tailrec def loop(at: Int): RepositoryContentDto =
        if at >= elements.size then Listing(builder.result())
        else
          elements(at) match
            case obj: JsonValue.Obj =>
              builder.addOne(ContentEntryDto.fromFields(JsonFields.from(obj)))
              loop(at + 1)
            case _                  =>
              Unexpected("an array holding a value that is not an object")

      loop(0)
