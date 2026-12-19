package com.worxbend.codeberg4s.users.account.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, NestedMembers, Timestamps, Wire, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.users.account.{ClientSecret, OAuth2Application, OAuth2ApplicationId}

import scala.util.hashing.MurmurHash3

/** Forgejo's `OAuth2Application` model, field for field.
  *
  * '''Derived from `spec/swagger.v1.json`, not from a capture.''' Every `/user/applications/oauth2` route requires a
  * token and the golden harvest behind `modules/codec/test/resources/golden` was anonymous, so no fixture exists for
  * this shape; the field set below is the spec's `OAuth2Application` definition read literally.
  *
  * ==This DTO holds a credential in the clear, for as long as a conversion takes==
  *
  * `clientSecret` is a raw `String` here, because a DTO is the shape of the wire and the wire carries a string. It
  * becomes a [[com.worxbend.codeberg4s.users.account.ClientSecret]] — which masks itself — in [[toDomainAt]], and
  * nothing between the two logs, renders or copies it. The DTO and its decoder are public, so a caller can hold one;
  * its `toString` therefore renders a present secret as
  * [[com.worxbend.codeberg4s.users.account.ClientSecret.Redacted]], and the clear value is reachable only through the
  * `clientSecret` field and conversion. The same discipline
  * [[com.worxbend.codeberg4s.repositories.actions.wire.RegisteredRunnerDto]] applies to a registration token.
  *
  * '''The key is absent on every read.''' The `201` of `POST /user/applications/oauth2` carries `client_secret`, and so
  * does an update response if the instance re-issues one; the single-application read and the listing do not, because
  * Forgejo stores it hashed. That is why the field is optional in the domain model too — see
  * [[com.worxbend.codeberg4s.users.account.OAuth2Application.clientSecret]].
  */
final case class OAuth2ApplicationDto(
    id: Option[Long],
    name: Option[String],
    clientId: Option[String],
    clientSecret: Option[String],
    redirectUris: Vector[String],
    confidentialClient: Option[Boolean],
    created: Option[String],
) extends WireModel[OAuth2Application]:

  /** Renders the fields with a present secret masked, so logging the DTO cannot leak the once-only credential. */
  override def toString: String =
    s"OAuth2ApplicationDto($id,$name,$clientId,${clientSecret.map(_ => ClientSecret.Redacted)},$redirectUris,$confidentialClient,$created)"

  /** Hashes the fields while routing `clientSecret` through [[com.worxbend.codeberg4s.SecretHash.of]] instead of raw
    * `String.hashCode`.
    */
  override def hashCode(): Int =
    val h0 = MurmurHash3.mix(MurmurHash3.productSeed, "OAuth2ApplicationDto".hashCode)
    val h1 = MurmurHash3.mix(h0, id.##)
    val h2 = MurmurHash3.mix(h1, name.##)
    val h3 = MurmurHash3.mix(h2, clientId.##)
    val h4 = MurmurHash3.mix(h3, clientSecret.map(com.worxbend.codeberg4s.SecretHash.of).##)
    val h5 = MurmurHash3.mix(h4, redirectUris.##)
    val h6 = MurmurHash3.mix(h5, confidentialClient.##)
    val h7 = MurmurHash3.mix(h6, created.##)
    MurmurHash3.finalizeHash(h7, 7)

  /** Converts to the domain, reporting failure paths relative to `at`.
    *
    * `id` is the only required field, because it is the only thing that addresses the application: one that cannot be
    * named cannot be read again, updated or deleted, so a payload without one is a decoding failure rather than an
    * application with a hole in it. Everything else is absence-tolerant, per rule 2 of
    * [[com.worxbend.codeberg4s.codec.WireConventions]].
    *
    * '''A refused `client_secret` becomes absence, not a failure.''' The value goes through
    * [[com.worxbend.codeberg4s.users.account.ClientSecret.from]], and any value it refuses — a blank one, or one with a
    * control character at either edge — becomes `None`. A refusal here must not cost the caller the application,
    * because an instance that echoes `"client_secret": ""` on a read is saying "there is no secret in this response",
    * which is exactly what `None` means. A creation that genuinely produced no usable secret is therefore reported as
    * an application without one; [[com.worxbend.codeberg4s.users.account.OAuth2Application.carriesSecret]] is how a
    * caller checks.
    */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, OAuth2Application] =
    Wire
      .validated(at, "id", id)(OAuth2ApplicationId.from)
      .map: identifier =>
        OAuth2Application(
          id                   = identifier,
          name                 = name,
          clientId             = clientId,
          clientSecret         = clientSecret.flatMap(secret => ClientSecret.from(secret).toOption),
          redirectUris         = redirectUris,
          isConfidentialClient = confidentialClient.getOrElse(false),
          createdAt            = Timestamps.parseOptional(created),
        )

object OAuth2ApplicationDto:

  /** Validates only consumed array members before lenient projection. */
  private[codeberg4s] def validateMembers(fields: JsonFields, at: JsonPath): Either[DecodeFailure, Unit] =
    NestedMembers.strings(fields, at, AccountOptionDto.RedirectUrisKey)

  /** Reads an `OAuth2Application` object. Absent and `null` are the same thing for every field; see
    * [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[OAuth2ApplicationDto] =
    JsonDecoder.checkedObjectOf(fromFields)(validateMembers)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): OAuth2ApplicationDto =
    OAuth2ApplicationDto(
      id                 = fields.number("id"),
      name               = fields.text(AccountOptionDto.ApplicationNameKey),
      clientId           = fields.text("client_id"),
      clientSecret       = fields.text("client_secret"),
      redirectUris       = fields.texts(AccountOptionDto.RedirectUrisKey),
      confidentialClient = fields.boolean(AccountOptionDto.ConfidentialClientKey),
      created            = fields.text("created"),
    )
