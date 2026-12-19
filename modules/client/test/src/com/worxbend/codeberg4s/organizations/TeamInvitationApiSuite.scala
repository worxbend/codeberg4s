package com.worxbend.codeberg4s.organizations

import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.{ClientSuiteHarness, CodebergError}

import sttp.client4.Backend
import sttp.client4.testing.RecordingBackend

import munit.FunSuite

import scala.concurrent.Future

/** [[TeamInvitationApi]] over a `BackendStub`, exercising all seven invitation routes on both rails. */
final class TeamInvitationApiSuite extends FunSuite with ClientSuiteHarness:

  private val Team: TeamId         = orFail(TeamId.from(15L))
  private val Invite: TeamInviteId = orFail(TeamInviteId.from(88L))

  private def onApi[A](backend: Backend[Future])(body: TeamInvitationApi => Future[A]): Future[A] =
    onPipeline(backend)(pipeline => body(OrganizationApi(pipeline).invitations))

  test("teamInvitations pages GET /teams/{teamid}/invitations on both rails"):
    val backend = RecordingBackend(responding(200, s"[${TeamInvitationApiSuite.InviteBody}]"))
    onApi(backend): api =>
      for
        page   <- api.teamInvitations(Team, window(2, 10))
        either <- api.attempt.teamInvitations(Team, window(2, 10))
      yield
        assertEquals(methodOf(backend), "GET")
        assertEquals(pathOf(backend), s"$Root/teams/15/invitations")
        assertEquals(queryOf(backend), List("page" -> "2", "limit" -> "10"))
        assertEquals(page.items.map(_.id.value), Vector(88L))
        assertEquals(either.map(_.items), Right(page.items))

  test("teamInvitation reads GET /teams/{teamid}/invitations/{inviteid} on both rails"):
    val backend = RecordingBackend(responding(200, TeamInvitationApiSuite.InviteBody))
    onApi(backend): api =>
      for
        invite <- api.teamInvitation(Team, Invite)
        either <- api.attempt.teamInvitation(Team, Invite)
      yield
        assertEquals(methodOf(backend), "GET")
        assertEquals(pathOf(backend), s"$Root/teams/15/invitations/88")
        assertEquals(invite.id.value, 88L)
        assertEquals(invite.token.map(_.reveal), Some(TeamInvitationApiSuite.SecretToken))
        assertEquals(either, Right(invite))

  test("removeTeamInvitation DELETEs /teams/{teamid}/invitations/{inviteid} and retries transient 503"):
    val backend = RecordingBackend(flakyThen(204, ""))
    onApi(backend): api =>
      api.removeTeamInvitation(Team, Invite).map: _ =>
        assertEquals(methodOf(backend), "DELETE")
        assertEquals(pathOf(backend), s"$Root/teams/15/invitations/88")
        assertEquals(attemptsOn(backend), 2)

  test("removeTeamInvitation attempt mirror delegates cleanly"):
    val backend = RecordingBackend(responding(204, ""))
    onApi(backend): api =>
      api.attempt.removeTeamInvitation(Team, Invite).map(res => assertEquals(res, Right(())))

  test("myInvitations and myInvitation target /user/team_invitations on both rails"):
    val listBackend = RecordingBackend(responding(200, s"[${TeamInvitationApiSuite.InviteBody}]"))
    val getBackend  = RecordingBackend(responding(200, TeamInvitationApiSuite.InviteBody))
    for
      _ <- onApi(listBackend): api =>
             for
               page   <- api.myInvitations(PageParams.First)
               either <- api.attempt.myInvitations(PageParams.First)
             yield
               assertEquals(pathOf(listBackend), s"$Root/user/team_invitations")
               assertEquals(page.items.size, 1)
               assertEquals(either.map(_.items), Right(page.items))
      _ <- onApi(getBackend): api =>
             for
               invite <- api.myInvitation(Invite)
               either <- api.attempt.myInvitation(Invite)
             yield
               assertEquals(pathOf(getBackend), s"$Root/user/team_invitations/88")
               assertEquals(either, Right(invite))
    yield ()

  test("accept POSTs AcceptTeamInviteOptions and never retries on 503"):
    val backend = RecordingBackend(flakyThen(204, ""))
    onApi(backend): api =>
      api.attempt.accept(Invite, AcceptTeamInvite.Empty.hidingMembership).map: res =>
        assertEquals(methodOf(backend), "POST")
        assertEquals(pathOf(backend), s"$Root/user/team_invitations/88/accept")
        assertEquals(bodyOf(backend), """{"hide_membership":true}""")
        assertEquals(attemptsOn(backend), 1)
        assert(res.isLeft)

  test("accept succeeds on 204 on both rails"):
    val backend = RecordingBackend(responding(204, ""))
    onApi(backend): api =>
      for
        _ <- api.accept(Invite, AcceptTeamInvite.Empty)
        r <- api.attempt.accept(Invite, AcceptTeamInvite.Empty)
      yield assertEquals(r, Right(()))

  test("decline POSTs /user/team_invitations/{inviteid}/decline without body and never retries"):
    val flaky = RecordingBackend(flakyThen(204, ""))
    val ok    = RecordingBackend(responding(204, ""))
    for
      _ <- onApi(flaky): api =>
             api.attempt.decline(Invite).map: res =>
               assertEquals(methodOf(flaky), "POST")
               assertEquals(pathOf(flaky), s"$Root/user/team_invitations/88/decline")
               assertEquals(bodyOf(flaky), NoBody)
               assertEquals(attemptsOn(flaky), 1)
               assert(res.isLeft)
      _ <- onApi(ok): api =>
             for
               _ <- api.decline(Invite)
               r <- api.attempt.decline(Invite)
             yield assertEquals(r, Right(()))
    yield ()

  test("TeamInvite decode failure redacts raw payload so token never leaks into DecodingFailed"):
    val poisoned = s"""{"id":0,"token":"${TeamInvitationApiSuite.SecretToken}"}"""
    val backend  = RecordingBackend(responding(200, poisoned))
    onApi(backend): api =>
      api.attempt.myInvitation(Invite).map:
        case Left(err: CodebergError.DecodingFailed) =>
          assert(!err.snippet.contains(TeamInvitationApiSuite.SecretToken), s"token leaked in snippet: ${err.snippet}")
          assert(!err.cause.contains(TeamInvitationApiSuite.SecretToken), s"token leaked in cause: ${err.cause}")
        case other                                   =>
          fail(s"expected DecodingFailed, got $other")

object TeamInvitationApiSuite:

  private val SecretToken: String = "invite-live-secret-999"

  private val InviteBody: String =
    s"""{"id":88,"org_id":3,"team_id":15,"email":"dev@example.org","token":"$SecretToken","is_expired":false,"created_at":"2026-12-01T00:00:00Z"}"""
