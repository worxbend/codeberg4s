package com.worxbend.codeberg4s.organizations

import com.worxbend.codeberg4s.AvatarImage
import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.CodebergException
import com.worxbend.codeberg4s.RepoName
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.repositories.admin.ActivityOperation
import com.worxbend.codeberg4s.repositories.admin.CreateRepository
import com.worxbend.codeberg4s.users.UserVisibility

import sttp.client4.testing.RecordingBackend
import sttp.client4.testing.ResponseStub
import sttp.model.Header
import sttp.model.StatusCode

import munit.FunSuite

import scala.concurrent.Future

import java.time.LocalDate

/** The organisation resource itself: creating, editing, renaming and deleting it, its avatar, its members, its blocks,
  * its repositories and its two cross-account reads.
  *
  * The ten operations `OrganizationApiSuite` covers are not repeated here.
  */
final class OrganizationAdminApiSuite extends FunSuite with OrganizationStubs:

  // --- create, edit, delete -------------------------------------------------

  test("orgs.create posts to the collection and sends the handle under username, as CreateOrgOption spells it"):
    val backend = RecordingBackend(responding(201, OrganizationAdminApiSuite.OrgBody))

    onApi(backend): api =>
      api
        .create(CreateOrganization.named(Org).displayedAs("Forgejo").visibleAs(UserVisibility.Public))
        .map: organization =>
          assertEquals(methodOf(backend), "POST")
          assertEquals(pathOf(backend), "https://forge.example/api/v1/orgs")
          assertEquals(
            bodyOf(backend),
            """{"username":"forgejo","full_name":"Forgejo","visibility":"public"}""",
          )
          assertEquals(organization.name.value, "forgejo")

  test("orgs.create is never retried, because a repeat answers 422 for a handle now taken"):
    val backend = RecordingBackend(flakyThen(201, OrganizationAdminApiSuite.OrgBody))

    onApi(backend): api =>
      api.attempt
        .create(CreateOrganization.named(Org))
        .map(outcome => assertAttemptNotRetried(backend, outcome, "the create was repeated"))

  test("orgs.edit patches the organisation and never sends a name"):
    val backend = RecordingBackend(responding(200, OrganizationAdminApiSuite.OrgBody))

    onApi(backend): api =>
      api
        .edit(Org, EditOrganization.Empty.describedAs("we forge"))
        .map: _ =>
          assertEquals(methodOf(backend), "PATCH")
          assertEquals(pathOf(backend), "https://forge.example/api/v1/orgs/forgejo")
          assertEquals(bodyOf(backend), """{"description":"we forge"}""")

  test("orgs.edit is never retried, because the handle in its path is one rename can move"):
    val backend = RecordingBackend(flakyThen(200, OrganizationAdminApiSuite.OrgBody))

    onApi(backend): api =>
      api.attempt
        .edit(Org, EditOrganization.Empty.describedAs("we forge"))
        .map(outcome => assertAttemptNotRetried(backend, outcome, "the edit was repeated"))

  test("orgs.delete sends a bodiless DELETE"):
    val backend = RecordingBackend(responding(204, ""))

    onApi(backend): api =>
      api
        .delete(Org)
        .map: _ =>
          assertEquals(methodOf(backend), "DELETE")
          assertEquals(pathOf(backend), "https://forge.example/api/v1/orgs/forgejo")
          assertEquals(bodyOf(backend), NoBody)

  test("orgs.delete is never retried, because a retry after a lost success could delete a recreated organisation"):
    val backend = RecordingBackend(flakyThen(204, ""))

    onApi(backend): api =>
      api.attempt.delete(Org).map(outcome => assertAttemptNotRetried(backend, outcome, "the delete was repeated"))

  // --- rename ---------------------------------------------------------------

  test("orgs.rename posts the new handle to the rename sub-resource"):
    val backend = RecordingBackend(responding(204, ""))

    onApi(backend): api =>
      api
        .rename(Org, orFail(OrgName.from("forgejo-forge")))
        .map: _ =>
          assertEquals(methodOf(backend), "POST")
          assertEquals(pathOf(backend), "https://forge.example/api/v1/orgs/forgejo/rename")
          assertEquals(bodyOf(backend), """{"new_name":"forgejo-forge"}""")

  test("orgs.rename is never retried, because a repeat would rename whatever now holds the old handle"):
    val backend = RecordingBackend(flakyThen(204, ""))

    onApi(backend): api =>
      api.attempt
        .rename(Org, orFail(OrgName.from("forgejo-forge")))
        .map(outcome => assertAttemptNotRetried(backend, outcome, "the rename was repeated"))

  // --- avatar ---------------------------------------------------------------

  test("orgs.avatar.update posts base64 JSON, not a multipart upload"):
    val backend = RecordingBackend(responding(204, ""))

    onApi(backend): api =>
      api
        .updateAvatar(Org, AvatarImage.ofBytes("forge".getBytes("UTF-8")))
        .map: _ =>
          assertEquals(methodOf(backend), "POST")
          assertEquals(pathOf(backend), "https://forge.example/api/v1/orgs/forgejo/avatar")
          assertEquals(bodyOf(backend), """{"image":"Zm9yZ2U="}""")

  test("orgs.avatar.delete sends a bodiless DELETE and is retried, because it asserts a state"):
    val backend = RecordingBackend(flakyThen(204, ""))

    onApi(backend): api =>
      api
        .deleteAvatar(Org)
        .map: _ =>
          assertEquals(methodOf(backend), "DELETE")
          assertEquals(pathOf(backend), "https://forge.example/api/v1/orgs/forgejo/avatar")
          assertEquals(bodyOf(backend), NoBody)
          assertEquals(attemptsOn(backend), 2, "the 503 was not retried")

  // --- repositories ---------------------------------------------------------

  test("orgs.repos.create posts CreateRepoOption to the organisation's repository collection"):
    val backend = RecordingBackend(responding(201, OrganizationAdminApiSuite.RepoBody))

    onApi(backend): api =>
      api
        .createRepository(Org, CreateRepository.named(orFail(RepoName.from("codeberg4s"))).initialised)
        .map: repository =>
          assertEquals(methodOf(backend), "POST")
          assertEquals(pathOf(backend), "https://forge.example/api/v1/orgs/forgejo/repos")
          assertEquals(
            bodyOf(backend),
            """{"name":"codeberg4s","private":false,"auto_init":true,"template":false}""",
          )
          assertEquals(repository.slug.value, "forgejo/forgejo")

  // --- membership probes ----------------------------------------------------

  test("orgs.members.check reads a 204 as membership"):
    onApi(responding(204, "")): api =>
      api.members.isMember(Org, Account).map(member => assertEquals(member, true))

  test("orgs.members.check reads a 404 as an answer, not as a failure"):
    onApi(responding(404, "")): api =>
      api.members.isMember(Org, Account).map(member => assertEquals(member, false))

  test("a 404 from the membership probe is a Right(false) on the typed rail too"):
    onApi(responding(404, "")): api =>
      api.members.attempt.isMember(Org, Account).map(result => assertEquals(result, Right(false)))

  test("a 403 from the membership probe still fails, so an unreadable organisation is not a non-member"):
    onApi(responding(403, OrganizationStubs.UnauthorizedBody)): api =>
      api.members.attempt.isMember(Org, Account).map:
        case Left(CodebergError.Api(_, status, _, _)) => assertEquals(status, 403)
        case other                                    => fail(s"expected an Api failure, got $other")

  test("the two membership probes are different paths, not one with a flag"):
    val member       = RecordingBackend(responding(204, ""))
    val publicMember = RecordingBackend(responding(204, ""))

    for
      _ <- onApi(member)(api => api.members.isMember(Org, Account))
      _ <- onApi(publicMember)(api => api.members.isPublicMember(Org, Account))
    yield
      assertEquals(pathOf(member), "https://forge.example/api/v1/orgs/forgejo/members/earl-warren")
      assertEquals(pathOf(publicMember), "https://forge.example/api/v1/orgs/forgejo/public_members/earl-warren")

  // --- membership writes ----------------------------------------------------

  test("removing a member, publicising one and concealing one are three methods on two paths"):
    val removed    = RecordingBackend(responding(204, ""))
    val publicised = RecordingBackend(responding(204, ""))
    val concealed  = RecordingBackend(responding(204, ""))

    for
      _ <- onApi(removed)(api => api.members.removeMember(Org, Account))
      _ <- onApi(publicised)(api => api.members.publicizeMember(Org, Account))
      _ <- onApi(concealed)(api => api.members.concealMember(Org, Account))
    yield
      assertEquals(
        (methodOf(removed), pathOf(removed)),
        ("DELETE", "https://forge.example/api/v1/orgs/forgejo/members/earl-warren"),
      )
      assertEquals(
        (methodOf(publicised), pathOf(publicised)),
        ("PUT", "https://forge.example/api/v1/orgs/forgejo/public_members/earl-warren"),
      )
      assertEquals(
        (methodOf(concealed), pathOf(concealed)),
        ("DELETE", "https://forge.example/api/v1/orgs/forgejo/public_members/earl-warren"),
      )

  test("every membership write carries no body, because the path is the whole statement"):
    val backend = RecordingBackend(responding(204, ""))

    onApi(backend): api =>
      api.members.publicizeMember(Org, Account).map(_ => assertEquals(bodyOf(backend), NoBody))

  test("every membership toggle keyed by a username is retried, because a repeat re-asserts the same state"):
    val publicized = RecordingBackend(flakyThen(204, ""))
    val concealed  = RecordingBackend(flakyThen(204, ""))
    val removed    = RecordingBackend(flakyThen(204, ""))

    for
      _ <- onApi(publicized)(api => api.members.publicizeMember(Org, Account))
      _ <- onApi(concealed)(api => api.members.concealMember(Org, Account))
      _ <- onApi(removed)(api => api.members.removeMember(Org, Account))
    yield
      assertEquals(attemptsOn(publicized), 2, "the publicise was not retried")
      assertEquals(attemptsOn(concealed), 2, "the conceal was not retried")
      assertEquals(attemptsOn(removed), 2, "the removal was not retried")

  test("a 303 from the membership probe falls back to the public probe, so a bare backend answers the same question"):
    val backend = RecordingBackend(
      cycling(
        ResponseStub.adjust(
          "",
          StatusCode(303),
          List(Header("Location", "/api/v1/orgs/forgejo/public_members/earl-warren"))
        ),
        ResponseStub.adjust("", StatusCode(204)),
      )
    )

    onApi(backend): api =>
      api.members.isMember(Org, Account).map: member =>
        assertEquals(member, true)
        assertEquals(attemptsOn(backend), 2, "the public probe was not asked")
        assertEquals(
          backend.allInteractions.map((request, _) => request.uri.toString),
          List(
            "https://forge.example/api/v1/orgs/forgejo/members/earl-warren",
            "https://forge.example/api/v1/orgs/forgejo/public_members/earl-warren",
          ),
        )

  test("a 303 followed by a 404 from the public probe is a false, not a failure"):
    val backend =
      RecordingBackend(cycling(ResponseStub.adjust("", StatusCode(303)), ResponseStub.adjust("", StatusCode(404))))

    onApi(backend): api =>
      api.members.attempt.isMember(Org, Account).map(result => assertEquals(result, Right(false)))

  for status <- List(300, 302, 307, 399) do
    test(s"a $status from the membership probe falls back to the public probe, as every 3xx does"):
      val backend = RecordingBackend(cycling(stub(status, ""), stub(204, "")))

      onApi(backend): api =>
        api.members.isMember(Org, Account).map: member =>
          assertEquals(member, true)
          assertEquals(attemptsOn(backend), 2, "the public probe was not asked")
          assertEquals(
            backend.allInteractions.map((request, _) => request.uri.toString).lastOption,
            Some("https://forge.example/api/v1/orgs/forgejo/public_members/earl-warren"),
          )

  test("a 400 from the membership probe is a failure, not a redirect to the public probe"):
    val backend = RecordingBackend(responding(400, ""))

    onApi(backend): api =>
      api.members.attempt.isMember(Org, Account).map:
        case Left(CodebergError.Api(_, 400, _, _)) => assertEquals(attemptsOn(backend), 1, "the public probe was asked")
        case other                                 => fail(s"expected a 400 Api failure, got $other")

  // --- blocks ---------------------------------------------------------------

  test("orgs.blocks.add and orgs.blocks.remove are both PUT, at two different segments"):
    val blocked   = RecordingBackend(responding(204, ""))
    val unblocked = RecordingBackend(responding(204, ""))

    for
      _ <- onApi(blocked)(api => api.members.blockUser(Org, Account))
      _ <- onApi(unblocked)(api => api.members.unblockUser(Org, Account))
    yield
      assertEquals(
        (methodOf(blocked), pathOf(blocked)),
        ("PUT", "https://forge.example/api/v1/orgs/forgejo/block/earl-warren"),
      )
      assertEquals(
        (methodOf(unblocked), pathOf(unblocked)),
        ("PUT", "https://forge.example/api/v1/orgs/forgejo/unblock/earl-warren"),
      )

  test("both blocking toggles are retried, on the same rule as the user-level block"):
    val blocked   = RecordingBackend(flakyThen(204, ""))
    val unblocked = RecordingBackend(flakyThen(204, ""))

    for
      _ <- onApi(blocked)(api => api.members.blockUser(Org, Account))
      _ <- onApi(unblocked)(api => api.members.unblockUser(Org, Account))
    yield
      assertEquals(attemptsOn(blocked), 2, "the block was not retried")
      assertEquals(attemptsOn(unblocked), 2, "the unblock was not retried")

  test("orgs.blocks.list pages the block records and decodes their two fields"):
    val backend = RecordingBackend(responding(200, """[{"block_id":41,"created_at":"2026-02-09T10:11:12Z"}]"""))

    onApi(backend): api =>
      api.members
        .blockedUsers(Org, window(2, 5))
        .map: page =>
          assertEquals(pathOf(backend), "https://forge.example/api/v1/orgs/forgejo/list_blocked")
          assertEquals(queryOf(backend), List("page" -> "2", "limit" -> "5"))
          assertEquals(page.items.map(_.blockId.value), Vector(41L))

  // --- activity feed --------------------------------------------------------

  test("orgs.activities.list sends no date when the caller named no day"):
    val backend = RecordingBackend(responding(200, "[]"))

    onApi(backend): api =>
      api
        .activities(Org, None, PageParams.First)
        .map: _ =>
          assertEquals(pathOf(backend), "https://forge.example/api/v1/orgs/forgejo/activities/feeds")
          assertEquals(queryOf(backend), List("page" -> "1", "limit" -> "30"))

  test("orgs.activities.list renders a named day as ISO-8601 ahead of the window"):
    val backend = RecordingBackend(responding(200, "[]"))

    onApi(backend): api =>
      api
        .activities(Org, Some(LocalDate.of(2026, 2, 9)), PageParams.First)
        .map(_ => assertEquals(queryOf(backend), List("date" -> "2026-02-09", "page" -> "1", "limit" -> "30")))

  test("orgs.activities.list yields the Activity model the repository group owns, not a second one"):
    onApi(responding(200, OrganizationAdminApiSuite.ActivityListBody)): api =>
      api.activities(Org, None, PageParams.First).map: page =>
        assertEquals(page.items.map(_.id.value), Vector(9001L))
        assertEquals(page.items.map(_.operation), Vector(Some(ActivityOperation.CreateRepo)))

  // --- cross-account reads --------------------------------------------------

  test("orgs.currentUserOrgs.list names nobody, so it sits at the singular /user/orgs"):
    val backend = RecordingBackend(responding(200, "[]"))

    onApi(backend): api =>
      api.members
        .currentUserOrganizations(window(1, 10))
        .map: _ =>
          assertEquals(pathOf(backend), "https://forge.example/api/v1/user/orgs")
          assertEquals(queryOf(backend), List("page" -> "1", "limit" -> "10"))

  test("the `orgs.userPermissions.get` route hangs off the person, then the organisation"):
    val backend = RecordingBackend(responding(200, """{"is_owner":false,"can_read":true}"""))

    onApi(backend): api =>
      api.members
        .userPermissions(Account, Org)
        .map: permissions =>
          assertEquals(
            pathOf(backend),
            "https://forge.example/api/v1/users/earl-warren/orgs/forgejo/permissions",
          )
          assertEquals(permissions.canRead, true)
          assertEquals(permissions.isOwner, false)

  test("an absent permission flag reads as 'may not' all the way through the pipeline"):
    onApi(responding(200, "{}")): api =>
      api.members
        .userPermissions(Account, Org)
        .map(permissions => assertEquals(permissions, OrganizationPermissions(false, false, false, false, false)))

  // --- failures -------------------------------------------------------------

  test("a 403 on the create reaches both rails identically"):
    onApi(responding(403, OrganizationStubs.UnauthorizedBody)): api =>
      for
        raised <- api.create(CreateOrganization.named(Org)).failed
        typed  <- api.attempt.create(CreateOrganization.named(Org))
      yield
        assertEquals(operationOf(typed), OrganizationApi.CreateOperation)
        assertRailsAgree(raised, typed)

  test("a 422 on the rename reaches both rails identically"):
    onApi(responding(422, OrganizationStubs.NotFoundBody)): api =>
      val newName = orFail(OrgName.from("forgejo-forge"))

      for
        raised <- api.rename(Org, newName).failed
        typed  <- api.attempt.rename(Org, newName)
      yield
        assertEquals(operationOf(typed), OrganizationApi.RenameOperation)
        assertRailsAgree(raised, typed)

  test("a 404 on the block listing reaches both rails identically"):
    onApi(responding(404, OrganizationStubs.NotFoundBody)): api =>
      for
        raised <- api.members.blockedUsers(Org, PageParams.First).failed
        typed  <- api.members.attempt.blockedUsers(Org, PageParams.First)
      yield
        assertEquals(operationOf(typed), OrganizationMemberApi.BlockedUsersOperation)
        assertRailsAgree(raised, typed)

  test("a 401 on the authenticated organisation listing reaches both rails identically"):
    onApi(responding(401, OrganizationStubs.UnauthorizedBody)): api =>
      for
        raised <- api.members.currentUserOrganizations(PageParams.First).failed
        typed  <- api.members.attempt.currentUserOrganizations(PageParams.First)
      yield
        assertEquals(operationOf(typed), OrganizationMemberApi.CurrentUserOrganizationsOperation)
        assertRailsAgree(raised, typed)

  test("a 401 fails the convenience rail with a CodebergException carrying the Api failure"):
    onApi(responding(401, OrganizationStubs.UnauthorizedBody)): api =>
      api.members.blockedUsers(Org, PageParams.First).failed.map:
        case CodebergException(error) =>
          assertEquals(summary(error), (OrganizationMemberApi.BlockedUsersOperation, 401, Some("token is required")))
        case other                    => fail(s"expected a CodebergException, got $other")

  test("a bad element of the block listing reports its position all the way through the pipeline"):
    onApi(responding(200, """[{"block_id":1},{"block_id":0}]""")): api =>
      api.members.attempt.blockedUsers(Org, PageParams.First).map:
        case Left(CodebergError.DecodingFailed(_, _, path, _)) => assertEquals(path.render, "$[1].block_id")
        case other                                             => fail(s"expected a decoding failure, got $other")

  test("orgs.members.attempt mirrors forward every remaining operation and match Future rail failures"):
    for
      _ <- checkMemberAttemptSuccess(
             200,
             """[{"id": 73579, "login": "earl-warren"}]""",
             "GET",
             "https://forge.example/api/v1/orgs/forgejo/public_members",
           )(_.publicMembers(Org, PageParams.First))(page =>
             assertEquals(page.items.map(_.login.value), Vector(Account.value))
           )
      _ <- checkMemberAttemptFailure(OrganizationMemberApi.PublicMembersOperation)(
             _.publicMembers(Org, PageParams.First),
             _.publicMembers(Org, PageParams.First),
           )
      _ <- checkMemberAttemptFailure(OrganizationMemberApi.IsMemberOperation)(
             _.isMember(Org, Account),
             _.isMember(Org, Account),
           )
      _ <- checkMemberAttemptSuccess(
             204,
             "",
             "GET",
             "https://forge.example/api/v1/orgs/forgejo/public_members/earl-warren",
           )(_.isPublicMember(Org, Account))(isPublic => assertEquals(isPublic, true))
      _ <- checkMemberAttemptFailure(OrganizationMemberApi.IsPublicMemberOperation)(
             _.isPublicMember(Org, Account),
             _.isPublicMember(Org, Account),
           )
      _ <- checkMemberAttemptSuccess(
             204,
             "",
             "DELETE",
             "https://forge.example/api/v1/orgs/forgejo/members/earl-warren",
           )(_.removeMember(Org, Account))(unit => assertEquals(unit, ()))
      _ <- checkMemberAttemptFailure(OrganizationMemberApi.RemoveMemberOperation)(
             _.removeMember(Org, Account),
             _.removeMember(Org, Account),
           )
      _ <- checkMemberAttemptSuccess(
             204,
             "",
             "PUT",
             "https://forge.example/api/v1/orgs/forgejo/public_members/earl-warren",
           )(_.publicizeMember(Org, Account))(unit => assertEquals(unit, ()))
      _ <- checkMemberAttemptFailure(OrganizationMemberApi.PublicizeMemberOperation)(
             _.publicizeMember(Org, Account),
             _.publicizeMember(Org, Account),
           )
      _ <- checkMemberAttemptSuccess(
             204,
             "",
             "DELETE",
             "https://forge.example/api/v1/orgs/forgejo/public_members/earl-warren",
           )(_.concealMember(Org, Account))(unit => assertEquals(unit, ()))
      _ <- checkMemberAttemptFailure(OrganizationMemberApi.ConcealMemberOperation)(
             _.concealMember(Org, Account),
             _.concealMember(Org, Account),
           )
      _ <- checkMemberAttemptSuccess(
             204,
             "",
             "PUT",
             "https://forge.example/api/v1/orgs/forgejo/block/earl-warren",
           )(_.blockUser(Org, Account))(unit => assertEquals(unit, ()))
      _ <- checkMemberAttemptFailure(OrganizationMemberApi.BlockUserOperation)(
             _.blockUser(Org, Account),
             _.blockUser(Org, Account),
           )
      _ <- checkMemberAttemptSuccess(
             204,
             "",
             "PUT",
             "https://forge.example/api/v1/orgs/forgejo/unblock/earl-warren",
           )(_.unblockUser(Org, Account))(unit => assertEquals(unit, ()))
      _ <- checkMemberAttemptFailure(OrganizationMemberApi.UnblockUserOperation)(
             _.unblockUser(Org, Account),
             _.unblockUser(Org, Account),
           )
      _ <- checkMemberAttemptSuccess(
             200,
             """{"is_owner":false,"can_read":true}""",
             "GET",
             "https://forge.example/api/v1/users/earl-warren/orgs/forgejo/permissions",
           )(_.userPermissions(Account, Org))(perms => assertEquals(perms.canRead, true))
      _ <- checkMemberAttemptFailure(OrganizationMemberApi.UserPermissionsOperation)(
             _.userPermissions(Account, Org),
             _.userPermissions(Account, Org),
           )
    yield ()

  private def checkMemberAttemptSuccess[A](status: Int, body: String, expectedMethod: String, expectedPath: String)(
      call: OrganizationMemberApi.Attempt => Future[Either[CodebergError, A]]
  )(check: A => Unit): Future[Unit] =
    val backend = RecordingBackend(responding(status, body))
    onApi(backend): api =>
      call(api.members.attempt).map:
        case Right(value) =>
          check(value)
          assertEquals(methodOf(backend), expectedMethod)
          assertEquals(pathOf(backend), expectedPath)
        case Left(error)  => fail(s"expected Right, got Left($error)")

  private def checkMemberAttemptFailure[A](expectedOperation: String)(
      futureCall: OrganizationMemberApi => Future[A],
      attemptCall: OrganizationMemberApi.Attempt => Future[Either[CodebergError, A]],
  ): Future[Unit] =
    onApi(responding(403, OrganizationStubs.UnauthorizedBody)): api =>
      for
        raised <- futureCall(api.members).failed
        typed  <- attemptCall(api.members.attempt)
      yield
        assertEquals(operationOf(typed), expectedOperation)
        assertRailsAgree(raised, typed)

/** The response bodies this suite stubs, kept out of the test bodies so each test reads as one behaviour. */
object OrganizationAdminApiSuite:

  /** `golden/organization/org-single.json`, reduced to the keys these tests assert on. */
  val OrgBody: String =
    """{"id": 70422, "name": "forgejo", "full_name": "Forgejo", "visibility": "public"}"""

  /** An element of `golden/organization/org-repos-list.json`, reduced likewise. */
  val RepoBody: String =
    """{"id": 70845, "name": "forgejo", "full_name": "forgejo/forgejo", "owner": {"id": 70422, "login": "forgejo"}}"""

  /** An `Activity` as the pinned spec defines one; no capture of a feed exists. */
  val ActivityListBody: String =
    """[{"id": 9001, "op_type": "create_repo", "is_private": false, "created": "2026-02-09T10:11:12Z"}]"""
