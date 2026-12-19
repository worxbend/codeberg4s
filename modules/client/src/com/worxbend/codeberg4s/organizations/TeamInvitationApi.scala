package com.worxbend.codeberg4s.organizations

import com.worxbend.codeberg4s.codec.PagingQuery
import com.worxbend.codeberg4s.core.{ApiPipeline, CodebergRequest, Exec, RetryEligibility}
import com.worxbend.codeberg4s.organizations.wire.AcceptTeamInviteOptionDto
import com.worxbend.codeberg4s.paging.{Page, PageParams}
import com.worxbend.codeberg4s.users.account.AccountRequests
import com.worxbend.codeberg4s.{CodebergError, HttpMethod}

import scala.concurrent.Future

/** Team invitations: inspecting or revoking a team's pending invitations, and listing, reading, accepting, or declining
  * invitations addressed to the authenticated user.
  *
  * Reached as `client.organizations.invitations`. Both error rails are here (ADR-0005): the methods on this class fail
  * the `Future` with [[com.worxbend.codeberg4s.CodebergException]], and the same operations on
  * [[TeamInvitationApi.attempt]] return library failures as an `Either` instead; defects and lifecycle failures still
  * fail the `Future`, see [[com.worxbend.codeberg4s.CodebergClient]].
  *
  * ==Security==
  *
  * A [[TeamInvite]] can carry a live acceptance credential in [[TeamInvite.token]]. [[TeamInviteToken]] masks itself in
  * `toString`, and the decoders reading single and listed invitations are marked
  * [[com.worxbend.codeberg4s.core.Decode.sensitive]] so decode failures never include a body excerpt, and sensitive
  * reads withhold non-2xx server error fields, response request-ids and transport failure details.
  *
  * ==Failures==
  *
  *   - [[com.worxbend.codeberg4s.CodebergError.Api]] with `401` when unauthenticated, `403` when the token lacks scope,
  *     `404` when the team or invitation does not exist or is invisible, and `422` when accepting/declining an invalid
  *     or expired invitation. On reads ([[teamInvitations]], [[teamInvitation]], [[myInvitations]], [[myInvitation]]),
  *     error body fields and response request-ids are withheld because their decoders are
  *     [[com.worxbend.codeberg4s.core.Decode.sensitive]].
  *   - [[com.worxbend.codeberg4s.CodebergError.Transport]] when nothing reached the instance; detail text is withheld
  *     on sensitive reads.
  *   - [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] when a `2xx` payload did not match the model; `path` is
  *     reported as `$` and the reason is a fixed placeholder, because every decoder in this group is
  *     [[com.worxbend.codeberg4s.core.Decode.sensitive]]; the status, operation, timing and withheld byte count remain.
  *   - [[com.worxbend.codeberg4s.CodebergError.RetriesExhausted]] when a retryable failure outlived the policy.
  *
  * ==Retries==
  *
  * Reads use [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]]. [[removeTeamInvitation]] uses
  * [[com.worxbend.codeberg4s.core.RetryEligibility.AlwaysRetry]] because both `teamId` and `inviteId` are non-reusable
  * database row ids. [[accept]] and [[decline]] are `POST` mutations and use
  * [[com.worxbend.codeberg4s.core.RetryEligibility.Never]].
  */
final class TeamInvitationApi private[codeberg4s] (pipeline: ApiPipeline[Future])(using exec: Exec[Future]):

  /** The same operations, with failures as values instead of as a failed `Future`. */
  val attempt: TeamInvitationApi.Attempt = TeamInvitationApi.Attempt(this)

  // --- team-scoped invitations ----------------------------------------------

  /** Lists pending invitations to a team — `GET /teams/{teamid}/invitations`.
    *
    * '''Paging.''' Ends where the response's `Link` header says it ends.
    *
    * '''Failures.''' The group contract above.
    */
  def teamInvitations(teamId: TeamId, params: PageParams): Future[Page[TeamInvite]] =
    pipeline.callPage(TeamInvitationApi.teamInvitationsRequest(teamId, params), params)(using
      OrganizationDecoders.teamInvites)

  /** Reads one invitation to a team — `GET /teams/{teamid}/invitations/{inviteid}`.
    *
    * '''Failures.''' The group contract above.
    */
  def teamInvitation(teamId: TeamId, inviteId: TeamInviteId): Future[TeamInvite] =
    pipeline.call(TeamInvitationApi.teamInvitationRequest(teamId, inviteId), RetryEligibility.IdempotentOnly)(using
      OrganizationDecoders.teamInvite)

  /** Removes a pending invitation to a team — `DELETE /teams/{teamid}/invitations/{inviteid}`.
    *
    * '''Retried''', because both ids are server-issued row identifiers Forgejo never reuses; a retry after a lost `204`
    * answers `404`.
    *
    * '''Answers `204`.'''
    *
    * '''Failures.''' The group contract above.
    */
  def removeTeamInvitation(teamId: TeamId, inviteId: TeamInviteId): Future[Unit] =
    pipeline.callUnit(TeamInvitationApi.removeTeamInvitationRequest(teamId, inviteId), RetryEligibility.AlwaysRetry)

  // --- current user's invitations -------------------------------------------

  /** Lists team invitations addressed to the authenticated user — `GET /user/team_invitations`.
    *
    * '''Paging.''' Ends where the response's `Link` header says it ends.
    *
    * '''Failures.''' The group contract above.
    */
  def myInvitations(params: PageParams): Future[Page[TeamInvite]] =
    pipeline.callPage(TeamInvitationApi.myInvitationsRequest(params), params)(using OrganizationDecoders.teamInvites)

  /** Reads one team invitation addressed to the authenticated user — `GET /user/team_invitations/{inviteid}`.
    *
    * '''Failures.''' The group contract above.
    */
  def myInvitation(inviteId: TeamInviteId): Future[TeamInvite] =
    pipeline.call(TeamInvitationApi.myInvitationRequest(inviteId), RetryEligibility.IdempotentOnly)(using
      OrganizationDecoders.teamInvite)

  /** Accepts a team invitation for the authenticated user — `POST /user/team_invitations/{inviteid}/accept`.
    *
    * '''Never retried''', because it is a `POST` mutation.
    *
    * '''Answers `204`.'''
    *
    * '''Failures.''' The group contract above, including `422` for an expired or invalid invitation.
    */
  def accept(inviteId: TeamInviteId, command: AcceptTeamInvite): Future[Unit] =
    pipeline.callUnit(TeamInvitationApi.acceptRequest(inviteId, command), RetryEligibility.Never)

  /** Declines a team invitation for the authenticated user — `POST /user/team_invitations/{inviteid}/decline`.
    *
    * '''Never retried''', because it is a `POST` mutation.
    *
    * '''Answers `204`.'''
    *
    * '''Failures.''' The group contract above, including `422` for an expired or invalid invitation.
    */
  def decline(inviteId: TeamInviteId): Future[Unit] =
    pipeline.callUnit(TeamInvitationApi.declineRequest(inviteId), RetryEligibility.Never)

/** The requests this group issues, its operation ids, and its typed rail. */
object TeamInvitationApi:

  /** The stable operation id of [[TeamInvitationApi.teamInvitations]]. */
  val ListTeamInvitationsOperation: String = "orgs.teams.invitations.list"

  /** The stable operation id of [[TeamInvitationApi.teamInvitation]]. */
  val GetTeamInvitationOperation: String = "orgs.teams.invitations.get"

  /** The stable operation id of [[TeamInvitationApi.removeTeamInvitation]]. */
  val RemoveTeamInvitationOperation: String = "orgs.teams.invitations.remove"

  /** The stable operation id of [[TeamInvitationApi.myInvitations]]. */
  val ListMyInvitationsOperation: String = "users.teamInvitations.list"

  /** The stable operation id of [[TeamInvitationApi.myInvitation]]. */
  val GetMyInvitationOperation: String = "users.teamInvitations.get"

  /** The stable operation id of [[TeamInvitationApi.accept]]. */
  val AcceptInvitationOperation: String = "users.teamInvitations.accept"

  /** The stable operation id of [[TeamInvitationApi.decline]]. */
  val DeclineInvitationOperation: String = "users.teamInvitations.decline"

  /** The typed rail of [[TeamInvitationApi]]: every operation, with [[CodebergError]] as a value. */
  final class Attempt private[codeberg4s] (rail: TeamInvitationApi)(using exec: Exec[Future]):

    /** [[TeamInvitationApi.teamInvitations]] with its failure as a value. */
    def teamInvitations(teamId: TeamId, params: PageParams): Future[Either[CodebergError, Page[TeamInvite]]] =
      exec.attempt(rail.teamInvitations(teamId, params))

    /** [[TeamInvitationApi.teamInvitation]] with its failure as a value. */
    def teamInvitation(teamId: TeamId, inviteId: TeamInviteId): Future[Either[CodebergError, TeamInvite]] =
      exec.attempt(rail.teamInvitation(teamId, inviteId))

    /** [[TeamInvitationApi.removeTeamInvitation]] with its failure as a value. */
    def removeTeamInvitation(teamId: TeamId, inviteId: TeamInviteId): Future[Either[CodebergError, Unit]] =
      exec.attempt(rail.removeTeamInvitation(teamId, inviteId))

    /** [[TeamInvitationApi.myInvitations]] with its failure as a value. */
    def myInvitations(params: PageParams): Future[Either[CodebergError, Page[TeamInvite]]] =
      exec.attempt(rail.myInvitations(params))

    /** [[TeamInvitationApi.myInvitation]] with its failure as a value. */
    def myInvitation(inviteId: TeamInviteId): Future[Either[CodebergError, TeamInvite]] =
      exec.attempt(rail.myInvitation(inviteId))

    /** [[TeamInvitationApi.accept]] with its failure as a value. */
    def accept(inviteId: TeamInviteId, command: AcceptTeamInvite): Future[Either[CodebergError, Unit]] =
      exec.attempt(rail.accept(inviteId, command))

    /** [[TeamInvitationApi.decline]] with its failure as a value. */
    def decline(inviteId: TeamInviteId): Future[Either[CodebergError, Unit]] =
      exec.attempt(rail.decline(inviteId))

  private def teamInvitationsRequest(teamId: TeamId, params: PageParams): CodebergRequest =
    CodebergRequest.read(ListTeamInvitationsOperation, teamInvitationsPath(teamId), PagingQuery.window(params))

  private def teamInvitationRequest(teamId: TeamId, inviteId: TeamInviteId): CodebergRequest =
    CodebergRequest.read(GetTeamInvitationOperation, teamInvitationsPath(teamId) :+ inviteId.value.toString, Nil)

  private def removeTeamInvitationRequest(teamId: TeamId, inviteId: TeamInviteId): CodebergRequest =
    CodebergRequest.remove(RemoveTeamInvitationOperation, teamInvitationsPath(teamId) :+ inviteId.value.toString)

  private def myInvitationsRequest(params: PageParams): CodebergRequest =
    CodebergRequest.read(ListMyInvitationsOperation, MyInvitationsPath, PagingQuery.window(params))

  private def myInvitationRequest(inviteId: TeamInviteId): CodebergRequest =
    CodebergRequest.read(GetMyInvitationOperation, myInvitationPath(inviteId), Nil)

  private def acceptRequest(inviteId: TeamInviteId, command: AcceptTeamInvite): CodebergRequest =
    CodebergRequest.write(
      AcceptInvitationOperation,
      HttpMethod.Post,
      myInvitationPath(inviteId) :+ "accept",
      AcceptTeamInviteOptionDto.render(command),
    )

  private def declineRequest(inviteId: TeamInviteId): CodebergRequest =
    CodebergRequest.bodiless(DeclineInvitationOperation, HttpMethod.Post, myInvitationPath(inviteId) :+ "decline")

  private def teamInvitationsPath(teamId: TeamId): List[String] =
    OrganizationRequests.teamPath(teamId) :+ "invitations"

  private val MyInvitationsPath: List[String] =
    AccountRequests.path("team_invitations")

  private def myInvitationPath(inviteId: TeamInviteId): List[String] =
    MyInvitationsPath :+ inviteId.value.toString
