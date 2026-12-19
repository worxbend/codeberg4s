package com.worxbend.codeberg4s.organizations

import com.worxbend.codeberg4s.users.User
import com.worxbend.codeberg4s.{PositiveId, SecretHash, TrimmedText, ValidationError}

import java.time.Instant

/** The instance-wide identifier of a team invitation (`{inviteid}` in `/teams/{teamid}/invitations/{inviteid}` and
  * `/user/team_invitations/{inviteid}`).
  */
opaque type TeamInviteId = Long

object TeamInviteId:

  /** Parses a team invitation identifier. Rejects zero and negatives.
    *
    * @return
    *   the identifier, or a [[ValidationError]] on the `"teamInviteId"` field
    */
  def from(value: Long): Either[ValidationError, TeamInviteId] =
    PositiveId.from("teamInviteId", value)

  extension (id: TeamInviteId)

    /** The identifier as a `Long`, ready to be rendered into a path segment. */
    def value: Long = id

/** An invitation token that lets an invited person accept a team invitation.
  *
  * Treated as a credential on the same terms as
  * [[com.worxbend.codeberg4s.repositories.actions.RunnerRegistrationToken]] and
  * [[com.worxbend.codeberg4s.auth.ApiToken]]: a final class overriding `toString` to the constant mask so string
  * interpolation and logs never emit it, hashed via [[SecretHash]] rather than `String.hashCode`, with [[reveal]] as
  * the single sanctioned observation point. The decoders that read [[TeamInvite]] are marked sensitive so a decode
  * failure never includes a body excerpt carrying the token.
  */
final class TeamInviteToken private (private val material: String):

  /** The raw invitation token. */
  def reveal: String = material

  /** The constant mask, safe to log and embed anywhere. */
  def redacted: String = TeamInviteToken.Redacted

  /** Always the mask — a `TeamInviteToken` never renders its material. */
  override def toString: String = TeamInviteToken.Redacted

  /** Structural equality on the underlying material; not constant-time. */
  override def equals(other: Any): Boolean =
    other match
      case that: TeamInviteToken => material.equals(that.material)
      case _                     => false

  /** A hash of a digest of the material, never `String.hashCode`; see [[SecretHash]]. */
  override def hashCode(): Int = SecretHash.of(material)

object TeamInviteToken:

  /** The mask returned by [[TeamInviteToken.redacted]] and by `toString`. */
  val Redacted: String = "***"

  /** Parses an invitation token, trimming surrounding whitespace and rejecting blank values (including Unicode-only
    * whitespace) or control characters.
    *
    * The returned [[ValidationError]] reports on `"teamInviteToken"` and never echoes the rejected input.
    */
  def from(value: String): Either[ValidationError, TeamInviteToken] =
    TrimmedText.from("teamInviteToken", value).flatMap: trimmed =>
      if trimmed.isBlank then Left(ValidationError("teamInviteToken", "must not be blank"))
      else Right(new TeamInviteToken(trimmed))

/** An invitation of a user (or email address) to join a team — Forgejo's `TeamInvite` model.
  *
  * '''Carries a credential when [[token]] is populated.''' `toString` is safe because [[TeamInviteToken]] masks itself,
  * and the client decoders for this model are marked sensitive.
  *
  * @param id
  *   the invitation's database identifier
  * @param orgId
  *   the organisation identifier the invitation belongs to, when positive
  * @param teamId
  *   the team identifier the invitation belongs to, when positive
  * @param inviter
  *   the user who issued the invitation, when present
  * @param invited
  *   the invited user account, absent when invited by email before account creation
  * @param email
  *   the invited email address, when present
  * @param token
  *   the redacting acceptance token, when present and non-blank
  * @param isExpired
  *   whether the invitation has already expired (`false` when absent on the wire)
  * @param createdAt
  *   when the invitation was created
  * @param expiresAt
  *   when the invitation expires, if it has an expiration
  */
final case class TeamInvite private[codeberg4s] (
    id: TeamInviteId,
    orgId: Option[Long],
    teamId: Option[TeamId],
    inviter: Option[User],
    invited: Option[User],
    email: Option[String],
    token: Option[TeamInviteToken],
    isExpired: Boolean,
    createdAt: Option[Instant],
    expiresAt: Option[Instant],
)

/** Options for `POST /user/team_invitations/{inviteid}/accept` — Forgejo's `AcceptTeamInviteOptions`.
  *
  * @param hideMembership
  *   whether to hide membership in the organisation containing this team; `None` takes Forgejo's server-side default
  */
final case class AcceptTeamInvite(hideMembership: Option[Boolean]):

  /** Sets `hide_membership` explicitly. */
  def withHideMembership(hidden: Boolean): AcceptTeamInvite = copy(hideMembership = Some(hidden))

  /** Accepts the invitation with private (hidden) organisation membership. */
  def hidingMembership: AcceptTeamInvite = withHideMembership(true)

  /** Accepts the invitation with public organisation membership. */
  def showingMembership: AcceptTeamInvite = withHideMembership(false)

object AcceptTeamInvite:

  /** Accept with Forgejo's default visibility (`{}`). */
  val Empty: AcceptTeamInvite = AcceptTeamInvite(None)
