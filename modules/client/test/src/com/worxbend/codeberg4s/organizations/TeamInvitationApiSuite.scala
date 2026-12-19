package com.worxbend.codeberg4s.organizations

import com.worxbend.codeberg4s.core.ApiPipeline
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.{ClientSuiteHarness, CodebergError, JsonPath}

import sttp.client4.Backend
import sttp.client4.testing.RecordingBackend
import sttp.model.Header

import munit.FunSuite

import scala.concurrent.Future

import java.nio.charset.StandardCharsets

/** [[TeamInvitationApi]] over a `BackendStub`, exercising all seven invitation routes on both rails. */
final class TeamInvitationApiSuite extends FunSuite with ClientSuiteHarness:

  private val Team: TeamId         = orFail(TeamId.from(15L))
  private val Invite: TeamInviteId = orFail(TeamInviteId.from(88L))

  private def onApi[A](backend: Backend[Future])(body: TeamInvitationApi => Future[A]): Future[A] =
    onPipeline(backend)(pipeline => body(OrganizationApi(pipeline).invitations))

  test("teamInvitations pages GET /teams/{teamid}/invitations, retries 503, and agrees across rails on error"):
    val headers  = List(
      Header("Link", s"""<$Root/teams/15/invitations?page=3&limit=10>; rel="next""""),
      Header("X-Total-Count", "25"),
    )
    val backend  = RecordingBackend(responding(200, s"[${TeamInvitationApiSuite.InviteBody}]", headers))
    val flaky    = RecordingBackend(flakyThen(200, s"[${TeamInvitationApiSuite.InviteBody}]"))
    val notFound = responding(404, """{"message":"team not found"}""")
    for
      _ <- onApi(backend): api =>
             for
               page   <- api.teamInvitations(Team, window(2, 10))
               either <- api.attempt.teamInvitations(Team, window(2, 10))
             yield
               assertEquals(methodOf(backend), "GET")
               assertEquals(pathOf(backend), s"$Root/teams/15/invitations")
               assertEquals(queryOf(backend), List("page" -> "2", "limit" -> "10"))
               assertEquals(page.items.map(_.id.value), Vector(88L))
               assertEquals(page.nextPage.map(_.value), Some(3))
               assertEquals(page.totalCount, Some(25))
               assertEquals(either, Right(page))
      _ <- onApi(flaky): api =>
             api.teamInvitations(Team, window(2, 10)).map: page =>
               assertEquals(page.items.map(_.id.value), Vector(88L))
               assertEquals(attemptsOn(flaky), 2)
      _ <- onApi(notFound): api =>
             for
               raised <- api.teamInvitations(Team, PageParams.First).failed
               typed  <- api.attempt.teamInvitations(Team, PageParams.First)
             yield assertRailsAgree(raised, typed, (TeamInvitationApi.ListTeamInvitationsOperation, 404, None))
    yield ()

  test("teamInvitation reads GET /teams/{teamid}/invitations/{inviteid}, retries 503, and agrees on error"):
    val backend  = RecordingBackend(responding(200, TeamInvitationApiSuite.InviteBody))
    val flaky    = RecordingBackend(flakyThen(200, TeamInvitationApiSuite.InviteBody))
    val notFound = responding(404, """{"message":"invite not found"}""")
    for
      _ <- onApi(backend): api =>
             for
               invite <- api.teamInvitation(Team, Invite)
               either <- api.attempt.teamInvitation(Team, Invite)
             yield
               assertEquals(methodOf(backend), "GET")
               assertEquals(pathOf(backend), s"$Root/teams/15/invitations/88")
               assertEquals(invite.id.value, 88L)
               assertEquals(invite.token.map(_.reveal), Some(TeamInvitationApiSuite.SecretToken))
               assertEquals(either, Right(invite))
      _ <- onApi(flaky): api =>
             api.teamInvitation(Team, Invite).map: invite =>
               assertEquals(invite.id.value, 88L)
               assertEquals(attemptsOn(flaky), 2)
      _ <- onApi(notFound): api =>
             for
               raised <- api.teamInvitation(Team, Invite).failed
               typed  <- api.attempt.teamInvitation(Team, Invite)
             yield assertRailsAgree(raised, typed, (TeamInvitationApi.GetTeamInvitationOperation, 404, None))
    yield ()

  test("removeTeamInvitation DELETEs /teams/{teamid}/invitations/{inviteid}, retries 503, and agrees on error"):
    val flaky     = RecordingBackend(flakyThen(204, ""))
    val ok        = RecordingBackend(responding(204, ""))
    val forbidden = responding(403, """{"message":"forbidden"}""")
    for
      _ <- onApi(flaky): api =>
             api.removeTeamInvitation(Team, Invite).map: _ =>
               assertEquals(methodOf(flaky), "DELETE")
               assertEquals(pathOf(flaky), s"$Root/teams/15/invitations/88")
               assertEquals(attemptsOn(flaky), 2)
      _ <- onApi(ok): api =>
             api.attempt.removeTeamInvitation(Team, Invite).map(res => assertEquals(res, Right(())))
      _ <- onApi(forbidden): api =>
             for
               raised <- api.removeTeamInvitation(Team, Invite).failed
               typed  <- api.attempt.removeTeamInvitation(Team, Invite)
             yield assertRailsAgree(
               raised,
               typed,
               (TeamInvitationApi.RemoveTeamInvitationOperation, 403, Some("forbidden")),
             )
    yield ()

  test("myInvitations and myInvitation target /user/team_invitations, retry 503, and agree on error"):
    val listHeaders = List(
      Header("Link", s"""<$Root/user/team_invitations?page=3&limit=10>; rel="next""""),
      Header("X-Total-Count", "25"),
    )
    val listBackend = RecordingBackend(responding(200, s"[${TeamInvitationApiSuite.InviteBody}]", listHeaders))
    val listFlaky   = RecordingBackend(flakyThen(200, s"[${TeamInvitationApiSuite.InviteBody}]"))
    val listErr     = responding(401, """{"message":"token required"}""")
    val getBackend  = RecordingBackend(responding(200, TeamInvitationApiSuite.InviteBody))
    val getFlaky    = RecordingBackend(flakyThen(200, TeamInvitationApiSuite.InviteBody))
    val getErr      = responding(404, """{"message":"invite not found"}""")
    for
      _ <- onApi(listBackend): api =>
             for
               page   <- api.myInvitations(window(2, 10))
               either <- api.attempt.myInvitations(window(2, 10))
             yield
               assertEquals(methodOf(listBackend), "GET")
               assertEquals(pathOf(listBackend), s"$Root/user/team_invitations")
               assertEquals(queryOf(listBackend), List("page" -> "2", "limit" -> "10"))
               assertEquals(page.items.map(_.id.value), Vector(88L))
               assertEquals(page.nextPage.map(_.value), Some(3))
               assertEquals(page.totalCount, Some(25))
               assertEquals(either, Right(page))
      _ <- onApi(listFlaky): api =>
             api.myInvitations(PageParams.First).map: page =>
               assertEquals(page.items.size, 1)
               assertEquals(attemptsOn(listFlaky), 2)
      _ <- onApi(listErr): api =>
             for
               raised <- api.myInvitations(PageParams.First).failed
               typed  <- api.attempt.myInvitations(PageParams.First)
             yield assertRailsAgree(raised, typed, (TeamInvitationApi.ListMyInvitationsOperation, 401, None))
      _ <- onApi(getBackend): api =>
             for
               invite <- api.myInvitation(Invite)
               either <- api.attempt.myInvitation(Invite)
             yield
               assertEquals(pathOf(getBackend), s"$Root/user/team_invitations/88")
               assertEquals(either, Right(invite))
      _ <- onApi(getFlaky): api =>
             api.myInvitation(Invite).map: invite =>
               assertEquals(invite.id.value, 88L)
               assertEquals(attemptsOn(getFlaky), 2)
      _ <- onApi(getErr): api =>
             for
               raised <- api.myInvitation(Invite).failed
               typed  <- api.attempt.myInvitation(Invite)
             yield assertRailsAgree(raised, typed, (TeamInvitationApi.GetMyInvitationOperation, 404, None))
    yield ()

  test(
    "accept POSTs hidingMembership, showingMembership, and Empty bodies, never retries on 503, and propagates 422 across rails"
  ):
    val flaky   = RecordingBackend(flakyThen(204, ""))
    val okShow  = RecordingBackend(responding(204, ""))
    val okEmpty = RecordingBackend(responding(204, ""))
    val expired = responding(422, """{"message":"invitation has expired"}""")
    for
      _ <- onApi(flaky): api =>
             api.attempt.accept(Invite, AcceptTeamInvite.Empty.hidingMembership).map: res =>
               assertEquals(methodOf(flaky), "POST")
               assertEquals(pathOf(flaky), s"$Root/user/team_invitations/88/accept")
               assertEquals(bodyOf(flaky), """{"hide_membership":true}""")
               assertAttemptNotRetried(flaky, res, "TeamInvitationApi.accept must not retry")
      _ <- onApi(okShow): api =>
             for
               _ <- api.accept(Invite, AcceptTeamInvite.Empty.showingMembership)
               r <- api.attempt.accept(Invite, AcceptTeamInvite.Empty.showingMembership)
             yield
               assertEquals(methodOf(okShow), "POST")
               assertEquals(pathOf(okShow), s"$Root/user/team_invitations/88/accept")
               assertEquals(bodyOf(okShow), """{"hide_membership":false}""")
               assertEquals(r, Right(()))
      _ <- onApi(okEmpty): api =>
             for
               _ <- api.accept(Invite, AcceptTeamInvite.Empty)
               r <- api.attempt.accept(Invite, AcceptTeamInvite.Empty)
             yield
               assertEquals(bodyOf(okEmpty), "{}")
               assertEquals(r, Right(()))
      _ <- onApi(expired): api =>
             for
               raised <- api.accept(Invite, AcceptTeamInvite.Empty).failed
               typed  <- api.attempt.accept(Invite, AcceptTeamInvite.Empty)
             yield assertRailsAgree(
               raised,
               typed,
               (TeamInvitationApi.AcceptInvitationOperation, 422, Some("invitation has expired")),
             )
    yield ()

  test("decline POSTs bodiless request, never retries on 503, and propagates 422 across rails"):
    val flaky   = RecordingBackend(flakyThen(204, ""))
    val ok      = RecordingBackend(responding(204, ""))
    val expired = responding(422, """{"message":"invitation has expired"}""")
    for
      _ <- onApi(flaky): api =>
             api.attempt.decline(Invite).map: res =>
               assertEquals(methodOf(flaky), "POST")
               assertEquals(pathOf(flaky), s"$Root/user/team_invitations/88/decline")
               assertEquals(bodyOf(flaky), NoBody)
               assertAttemptNotRetried(flaky, res, "TeamInvitationApi.decline must not retry")
      _ <- onApi(ok): api =>
             for
               _ <- api.decline(Invite)
               r <- api.attempt.decline(Invite)
             yield assertEquals(r, Right(()))
      _ <- onApi(expired): api =>
             for
               raised <- api.decline(Invite).failed
               typed  <- api.attempt.decline(Invite)
             yield assertRailsAgree(
               raised,
               typed,
               (TeamInvitationApi.DeclineInvitationOperation, 422, Some("invitation has expired")),
             )
    yield ()

  test("TeamInvite decode failures (single, list, and truncated JSON) redact raw payloads and tokens"):
    val poisonedSingle  = s"""{"id":0,"token":"${TeamInvitationApiSuite.SecretToken}"}"""
    val poisonedList    = s"""[$poisonedSingle]"""
    val truncatedSingle = s"""{"id":88,"token":"${TeamInvitationApiSuite.SecretToken}"""
    val truncatedList   = s"""[$truncatedSingle"""
    def assertRedacted(payload: String, result: Either[CodebergError, ?]): Unit =
      result match
        case Left(err: CodebergError.DecodingFailed) =>
          val expectedSnippet = ApiPipeline.redactedSnippet(payload.getBytes(StandardCharsets.UTF_8).length)
          assertEquals(err.snippet, expectedSnippet)
          assertEquals(err.path, JsonPath.Root)
          assert(!err.snippet.contains(TeamInvitationApiSuite.SecretToken), s"token leaked in snippet: ${err.snippet}")
          assert(!err.cause.contains(TeamInvitationApiSuite.SecretToken), s"token leaked in cause: ${err.cause}")
          assert(!err.toString.contains(TeamInvitationApiSuite.SecretToken), s"token leaked in error: $err")
        case other                                   =>
          fail(s"expected DecodingFailed, got $other")

    for
      _ <- onApi(responding(200, poisonedSingle)): api =>
             api.attempt.teamInvitation(Team, Invite).map(assertRedacted(poisonedSingle, _))
      _ <- onApi(responding(200, poisonedSingle)): api =>
             api.attempt.myInvitation(Invite).map(assertRedacted(poisonedSingle, _))
      _ <- onApi(responding(200, poisonedList)): api =>
             api.attempt.teamInvitations(Team, PageParams.First).map(assertRedacted(poisonedList, _))
      _ <- onApi(responding(200, poisonedList)): api =>
             api.attempt.myInvitations(PageParams.First).map(assertRedacted(poisonedList, _))
      _ <- onApi(responding(200, truncatedSingle)): api =>
             api.attempt.teamInvitation(Team, Invite).map(assertRedacted(truncatedSingle, _))
      _ <- onApi(responding(200, truncatedSingle)): api =>
             api.attempt.myInvitation(Invite).map(assertRedacted(truncatedSingle, _))
      _ <- onApi(responding(200, truncatedList)): api =>
             api.attempt.teamInvitations(Team, PageParams.First).map(assertRedacted(truncatedList, _))
      _ <- onApi(responding(200, truncatedList)): api =>
             api.attempt.myInvitations(PageParams.First).map(assertRedacted(truncatedList, _))
    yield ()

object TeamInvitationApiSuite:

  private val SecretToken: String = "invite-live-secret-999"

  private val InviteBody: String =
    s"""{"id":88,"org_id":3,"team_id":15,"email":"dev@example.org","token":"$SecretToken","is_expired":false,"created_at":"2026-12-01T00:00:00Z"}"""
