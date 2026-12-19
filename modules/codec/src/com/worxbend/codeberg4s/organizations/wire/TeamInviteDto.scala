package com.worxbend.codeberg4s.organizations.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{
  Json,
  JsonDecoder,
  JsonFields,
  JsonValue,
  NestedMembers,
  Timestamps,
  Wire,
  WireModel,
  WireValues
}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.organizations.{AcceptTeamInvite, TeamId, TeamInvite, TeamInviteId, TeamInviteToken}
import com.worxbend.codeberg4s.users.wire.UserDto

import scala.annotation.tailrec
import scala.util.hashing.MurmurHash3

/** Forgejo's `TeamInvite` response model — returned by `/teams/{teamid}/invitations*` and `/user/team_invitations*`.
  *
  * '''Holds a credential in the clear when `token` is populated.''' `toString` masks `token` via
  * [[TeamInviteToken.Redacted]], and the client decoders reading this DTO are marked sensitive so decode failures never
  * echo a body excerpt.
  *
  * `expires_at` is declared `type: array` of `date-time` in Forgejo's Swagger 2.0 document (a go-swagger artefact of
  * Go's `optional.Option[time.Time]`), while live JSON may send either a single RFC-3339 string or a one-element array.
  * [[TeamInviteDto.readExpiresAt]] tolerates both shapes.
  */
final case class TeamInviteDto(
    id: Option[Long],
    orgId: Option[Long],
    teamId: Option[Long],
    inviter: Option[UserDto],
    invited: Option[UserDto],
    email: Option[String],
    token: Option[String],
    isExpired: Option[Boolean],
    createdAt: Option[String],
    expiresAt: Option[String],
) extends WireModel[TeamInvite]:

  /** Renders the fields with any present token masked, so logging the DTO cannot leak the invitation credential. */
  override def toString: String =
    s"TeamInviteDto($id,$orgId,$teamId,$inviter,$invited,$email,${token.map(_ => TeamInviteToken.Redacted)},$isExpired,$createdAt,$expiresAt)"

  /** Hashes the fields while routing `token` through [[com.worxbend.codeberg4s.SecretHash.of]] instead of raw
    * `String.hashCode`.
    */
  override def hashCode(): Int =
    val h0  = MurmurHash3.mix(MurmurHash3.productSeed, "TeamInviteDto".hashCode)
    val h1  = MurmurHash3.mix(h0, id.##)
    val h2  = MurmurHash3.mix(h1, orgId.##)
    val h3  = MurmurHash3.mix(h2, teamId.##)
    val h4  = MurmurHash3.mix(h3, inviter.##)
    val h5  = MurmurHash3.mix(h4, invited.##)
    val h6  = MurmurHash3.mix(h5, email.##)
    val h7  = MurmurHash3.mix(h6, token.map(com.worxbend.codeberg4s.SecretHash.of).##)
    val h8  = MurmurHash3.mix(h7, isExpired.##)
    val h9  = MurmurHash3.mix(h8, createdAt.##)
    val h10 = MurmurHash3.mix(h9, expiresAt.##)
    MurmurHash3.finalizeHash(h10, 10)

  /** Converts to the domain, reporting failure paths relative to `at`. */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, TeamInvite] =
    for
      identifier  <- Wire.validated(at, "id", id)(TeamInviteId.from)
      inviterUser <- Wire.nestedModel(at, "inviter", inviter)
      invitedUser <- Wire.nestedModel(at, "invited", invited)
      inviteToken <- Wire.optional(at, "token", token)(TeamInviteToken.from)
    yield TeamInvite(
      id        = identifier,
      orgId     = orgId.filter(_ > 0L),
      teamId    = teamId.flatMap(value => TeamId.from(value).toOption),
      inviter   = inviterUser,
      invited   = invitedUser,
      email     = email,
      token     = inviteToken,
      isExpired = isExpired.getOrElse(false),
      createdAt = Timestamps.parseOptional(createdAt),
      expiresAt = Timestamps.parseOptional(expiresAt),
    )

object TeamInviteDto:

  /** Validates consumed array members before lenient projection. */
  private[codeberg4s] def validateMembers(fields: JsonFields, at: JsonPath): Either[DecodeFailure, Unit] =
    NestedMembers.strings(fields, at, "expires_at")

  /** Reads a `TeamInvite` object. Absent and `null` are the same thing for every field. */
  given JsonDecoder[TeamInviteDto] =
    JsonDecoder.checkedObjectOf(fromFields)(validateMembers)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): TeamInviteDto =
    TeamInviteDto(
      id        = fields.number("id"),
      orgId     = fields.number("org_id"),
      teamId    = fields.number("team_id"),
      inviter   = fields.nested("inviter").map(UserDto.fromFields),
      invited   = fields.nested("invited").map(UserDto.fromFields),
      email     = fields.text("email"),
      token     = fields.text("token"),
      isExpired = fields.boolean("is_expired"),
      createdAt = fields.text("created_at"),
      expiresAt = readExpiresAt(fields),
    )

  private def readExpiresAt(fields: JsonFields): Option[String] =
    fields.value("expires_at") match
      case Some(JsonValue.Str(text)) if JsonFields.hasVisibleText(text, 0) => Some(text)
      case Some(JsonValue.Arr(items))                                      => firstVisibleString(items, 0)
      case _                                                               => None

  @tailrec
  private def firstVisibleString(items: Vector[JsonValue], index: Int): Option[String] =
    if index >= items.size then None
    else
      items(index) match
        case JsonValue.Str(text) if JsonFields.hasVisibleText(text, 0) => Some(text)
        case _                                                         => firstVisibleString(items, index + 1)

/** Forgejo's `AcceptTeamInviteOptions` request model — the body of `POST /user/team_invitations/{inviteid}/accept`. */
private[codeberg4s] object AcceptTeamInviteOptionDto:

  /** Renders `command` as JSON (`{}` when `hideMembership` is absent, or `{"hide_membership": ...}`). */
  def render(command: AcceptTeamInvite): String =
    command.hideMembership match
      case Some(hidden) => Json.render(JsonValue.Obj("hide_membership" -> WireValues.bool(hidden)))
      case None         => WireValues.EmptyObjJson
