package com.worxbend.codeberg4s.repositories.actions.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, Wire, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.repositories.actions.{RegisteredRunner, RunnerId, RunnerRegistrationToken}

import scala.util.hashing.MurmurHash3

/** Forgejo's `RegisterRunnerResponse` model — what a successful runner registration hands back.
  *
  * '''Derived from the spec, not from a capture'''; see [[ActionArtifactDto]].
  *
  * '''This DTO holds a credential in the clear.''' `token` stays a raw `String` here, because a DTO is the shape of the
  * wire and the wire carries a string; it becomes a
  * [[com.worxbend.codeberg4s.repositories.actions.RunnerRegistrationToken]] — which masks itself — in conversion, and
  * nothing between the two logs, renders or copies it. The DTO and its decoder are public, so a caller can hold one;
  * its `toString` therefore renders a present token as
  * [[com.worxbend.codeberg4s.repositories.actions.RunnerRegistrationToken.Redacted]], and the clear value is reachable
  * only through the `token` field and conversion.
  */
final case class RegisteredRunnerDto(
    id: Option[Long],
    uuid: Option[String],
    token: Option[String],
) extends WireModel[RegisteredRunner]:

  /** Renders the fields with a present token masked, so logging the DTO cannot leak the one-shot credential. */
  override def toString: String =
    s"RegisteredRunnerDto($id,$uuid,${token.map(_ => RunnerRegistrationToken.Redacted)})"

  /** Hashes the fields while routing `token` through [[com.worxbend.codeberg4s.SecretHash.of]] instead of raw
    * `String.hashCode`.
    */
  override def hashCode(): Int =
    val h0 = MurmurHash3.mix(MurmurHash3.productSeed, "RegisteredRunnerDto".hashCode)
    val h1 = MurmurHash3.mix(h0, id.##)
    val h2 = MurmurHash3.mix(h1, uuid.##)
    val h3 = MurmurHash3.mix(h2, token.map(com.worxbend.codeberg4s.SecretHash.of).##)
    MurmurHash3.finalizeHash(h3, 3)

  /** Converts to the domain, reporting failure paths relative to `at`.
    *
    * `token` is the one required field, and it is required for a reason worth stating: the entire point of the call is
    * to obtain it, and a `RegisteredRunner` with an absent token would be a value whose only use is to be checked for
    * emptiness. A blank token is rejected by
    * [[com.worxbend.codeberg4s.repositories.actions.RunnerRegistrationToken.from]] and reported at `$.token`.
    *
    * `id` is optional and becomes a [[com.worxbend.codeberg4s.repositories.actions.RunnerId]] when present, per the
    * argument on that type; a present `id` that is not a positive number is reported at `$.id`.
    */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, RegisteredRunner] =
    for
      credential <- Wire.validated(at, "token", token)(RunnerRegistrationToken.from)
      identifier <- Wire.optional(at, "id", id)(RunnerId.of)
    yield RegisteredRunner(
      id    = identifier,
      uuid  = uuid,
      token = credential,
    )

object RegisteredRunnerDto:

  /** Reads a `RegisterRunnerResponse` object. Absent and `null` are the same thing for every field; see
    * [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[RegisteredRunnerDto] =
    JsonFields.reader(fromFields)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): RegisteredRunnerDto =
    RegisteredRunnerDto(
      id    = fields.number("id"),
      uuid  = fields.text("uuid"),
      token = fields.text("token"),
    )
