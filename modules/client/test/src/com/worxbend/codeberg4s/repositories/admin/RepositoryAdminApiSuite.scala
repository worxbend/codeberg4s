package com.worxbend.codeberg4s.repositories.admin

import com.worxbend.codeberg4s.ApiErrorBody
import com.worxbend.codeberg4s.AvatarImage
import com.worxbend.codeberg4s.ClientSuiteHarness
import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.CodebergException
import com.worxbend.codeberg4s.Owner
import com.worxbend.codeberg4s.RepoName
import com.worxbend.codeberg4s.core.ApiPipeline
import com.worxbend.codeberg4s.issues.TrackedTimeQuery
import com.worxbend.codeberg4s.paging.PageNumber
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.repositories.BranchName
import com.worxbend.codeberg4s.repositories.CommitSha
import com.worxbend.codeberg4s.repositories.ContentPath
import com.worxbend.codeberg4s.repositories.RepositoryId
import com.worxbend.codeberg4s.repositories.gitdata.RefName

import sttp.client4.Backend
import sttp.client4.testing.RecordingBackend
import sttp.client4.testing.ResponseStub
import sttp.model.Header
import sttp.model.StatusCode

import munit.FunSuite

import scala.concurrent.Future

import java.time.LocalDate

/** [[RepositoryAdminApi]] over a `BackendStub`: nothing in this suite opens a socket.
  *
  * The subject is the wiring — which URI is dialled, which query parameters and which body are sent, which calls may be
  * repeated, and what each rail does with a failure. Decoding itself is asserted in `modules/codec`, so the payloads
  * here are small hand-written bodies chosen to exercise a seam.
  *
  * '''No golden fixture backs this group.''' Every payload below was written from `spec/swagger.v1.json`; see the class
  * note on [[RepositoryAdminApi]].
  */
final class RepositoryAdminApiSuite extends FunSuite with ClientSuiteHarness:

  /** The prefix every asserted path starts with: the repository every path in this suite hangs off. */
  private val Endpoint: String = s"$Root/repos/forgejo/forgejo"

  private val Handle: Owner = orFail(Owner.from("forgejo"))

  private val Name: RepoName = orFail(RepoName.from("forgejo"))

  private val Mirror: MirrorName = orFail(MirrorName.from("remote_a1b2c3"))

  private val Branch: BranchName = orFail(BranchName.from("release/v1"))

  private val Path: ContentPath = orFail(ContentPath.from("docs/README.md"))

  private val Sha: CommitSha = orFail(CommitSha.from("abcd1234"))

  // --- the repository itself ------------------------------------------------

  test("repos.admin.create posts to the current user's repositories, not to a slug"):
    val backend = RecordingBackend(responding(201, RepositoryAdminApiSuite.RepositoryBody))

    onApi(backend): api =>
      api.create(CreateRepository.named(Name).initialised).map: repository =>
        assertEquals(methodOf(backend), "POST")
        assertEquals(pathOf(backend), "https://forge.example/api/v1/user/repos")
        assertEquals(bodyOf(backend), """{"name":"forgejo","private":false,"auto_init":true,"template":false}""")
        assertEquals(repository.slug.name.value, "forgejo")

  test("repos.admin.getById addresses the instance-wide id, which survives a rename"):
    val backend = RecordingBackend(responding(200, RepositoryAdminApiSuite.RepositoryBody))

    onApi(backend): api =>
      api.byId(orFail(RepositoryId.from(12L))).map: _ =>
        assertEquals(pathOf(backend), "https://forge.example/api/v1/repositories/12")

  test("repos.admin.edit is a PATCH carrying only the fields the command set"):
    val backend = RecordingBackend(responding(200, RepositoryAdminApiSuite.RepositoryBody))

    onApi(backend): api =>
      api.edit(Handle, Name, EditRepository.Empty.archivedRepository).map: _ =>
        assertEquals(methodOf(backend), "PATCH")
        assertEquals(pathOf(backend), Endpoint)
        assertEquals(bodyOf(backend), """{"archived":true}""")

  test("an edit is never retried, because a rename would make the retry address something else"):
    val backend = retryProbe(200, RepositoryAdminApiSuite.RepositoryBody)

    onApi(backend): api =>
      api.attempt
        .edit(Handle, Name, EditRepository.Empty.renamedTo(Name))
        .map(outcome => assertAttemptNotRetried(backend, outcome, "the PATCH was retried"))

  test("repos.admin.delete is a DELETE that reads no body"):
    val backend = RecordingBackend(responding(204, ""))

    onApi(backend): api =>
      api.delete(Handle, Name).map: _ =>
        assertEquals(methodOf(backend), "DELETE")
        assertEquals(pathOf(backend), Endpoint)

  test("deleting a repository is never retried, because the name is free the instant it succeeds"):
    val backend = retryProbe(204, "")

    onApi(backend): api =>
      api.attempt
        .delete(Handle, Name)
        .map(outcome => assertAttemptNotRetried(backend, outcome, "the destructive DELETE was retried"))

  test("repos.admin.migrate posts to the instance-wide migrate endpoint"):
    val backend = RecordingBackend(responding(201, RepositoryAdminApiSuite.RepositoryBody))
    val command = MigrateRepository
      .from("https://github.com/a/b.git", Name)
      .usingService(MigrationService.GitHub)
      .authenticatedWith(orFail(RemoteCredential.from("ghp_SECRET")))

    onApi(backend): api =>
      api.migrate(command).map: _ =>
        assertEquals(pathOf(backend), "https://forge.example/api/v1/repos/migrate")
        assert(bodyOf(backend).contains(""""auth_token":"ghp_SECRET""""), "the credential must reach the body")

  test("a migration credential reaches the request bytes and nothing else"):
    val backend = RecordingBackend(responding(403, """{"message":"rejected ghp_SECRET"}"""))
    val command = MigrateRepository
      .from("https://github.com/a/b.git", Name)
      .authenticatedWith(orFail(RemoteCredential.from("ghp_SECRET")))

    onApi(backend): api =>
      api.attempt.migrate(command).map: outcome =>
        val rendered = outcome.fold(_.describe, _.toString)

        outcome match
          case Left(CodebergError.Api(_, 403, ApiErrorBody.Empty, _)) => ()
          case other                                                  =>
            fail(s"expected a 403 API error with a withheld body, got $other")

        assert(!rendered.contains("ghp_SECRET"), s"the failure leaked the credential: $rendered")
        assert(!dialled(backend).contains("ghp_SECRET"), "the credential must not reach the URI")

  test("repos.admin.transfer.start posts the new owner to the transfer endpoint"):
    val backend = RecordingBackend(responding(202, RepositoryAdminApiSuite.RepositoryBody))

    onApi(backend): api =>
      api.transfer(Handle, Name, TransferRepository.to(Handle)).map: _ =>
        assertEquals(pathOf(backend), s"$Endpoint/transfer")
        assertEquals(bodyOf(backend), """{"new_owner":"forgejo"}""")

  test("accepting and rejecting a transfer are bodiless POSTs to their own sub-paths"):
    val accepting = RecordingBackend(responding(202, RepositoryAdminApiSuite.RepositoryBody))
    val rejecting = RecordingBackend(responding(200, RepositoryAdminApiSuite.RepositoryBody))

    for
      _ <- onApi(accepting)(api =>
             api.acceptTransfer(Handle, Name).map(_ => assertEquals(pathOf(accepting), s"$Endpoint/transfer/accept"))
           )
      _ <- onApi(rejecting)(api =>
             api.rejectTransfer(Handle, Name).map(_ => assertEquals(pathOf(rejecting), s"$Endpoint/transfer/reject"))
           )
    yield ()

  test("repos.admin.convert is a bodiless POST"):
    val backend = RecordingBackend(responding(200, RepositoryAdminApiSuite.RepositoryBody))

    onApi(backend): api =>
      api.convert(Handle, Name).map: _ =>
        assertEquals(methodOf(backend), "POST")
        assertEquals(pathOf(backend), s"$Endpoint/convert")

  // --- mirrors --------------------------------------------------------------

  test("repos.admin.mirror.sync posts to mirror-sync and ignores the empty 200 body"):
    val backend = RecordingBackend(responding(200, ""))

    onApi(backend): api =>
      api.mirrors.syncMirror(Handle, Name).map: _ =>
        assertEquals(methodOf(backend), "POST")
        assertEquals(pathOf(backend), s"$Endpoint/mirror-sync")

  test("a mirror sync is never retried, because this library repeats no POST"):
    val backend = retryProbe(200, "")

    onApi(backend): api =>
      api.mirrors.attempt
        .syncMirror(Handle, Name)
        .map: outcome =>
          outcome match
            case Left(CodebergError.Api(_, 503, _, _)) => ()
            case other => fail(s"a 503 on a mirror sync must surface as a 503, got $other")
          assertEquals(backend.allInteractions.size, 1, "the POST was retried")

  test("repos.admin.pushMirrors.list pages the mirrors"):
    val backend = RecordingBackend(responding(200, "[]"))

    onApi(backend): api =>
      api.mirrors.pushMirrors(Handle, Name, window(2, 25)).map: _ =>
        assertEquals(pathOf(backend), s"$Endpoint/push_mirrors")
        assertEquals(queryOf(backend), List("page" -> "2", "limit" -> "25"))

  test("a mirror listing ends where rel=next says it ends, not where a short page suggests"):
    onApi(responding(200, RepositoryAdminApiSuite.PushMirrorListBody, RepositoryAdminApiSuite.PagedHeaders)): api =>
      api.mirrors.pushMirrors(Handle, Name, window(1, 30)).map: page =>
        assertEquals(page.size, 1)
        assertEquals(page.totalCount, Some(97))
        assertEquals(page.nextPage.map(_.value), Some(2))
        assertEquals(page.isLast, false)

  test("a page past the end is an empty page, not a failure"):
    onApi(responding(200, "[]")): api =>
      api.mirrors.pushMirrors(Handle, Name, PageParams.First).map: page =>
        assertEquals(page.items, Vector.empty[PushMirror])
        assertEquals(page.isLast, true)

  test("a single mirror read addresses it by its generated remote name"):
    val backend = RecordingBackend(responding(200, RepositoryAdminApiSuite.PushMirrorBody))

    onApi(backend): api =>
      api.mirrors.pushMirror(Handle, Name, Mirror).map: mirror =>
        assertEquals(pathOf(backend), s"$Endpoint/push_mirrors/remote_a1b2c3")
        assertEquals(mirror.remoteName.value, "remote_a1b2c3")

  test("adding a push mirror posts the remote address and answers the stored mirror"):
    val backend = RecordingBackend(responding(200, RepositoryAdminApiSuite.PushMirrorBody))

    onApi(backend): api =>
      api.mirrors.addPushMirror(Handle, Name, CreatePushMirror.to("https://example.test/a.git").overSsh).map: _ =>
        assertEquals(pathOf(backend), s"$Endpoint/push_mirrors")
        assert(bodyOf(backend).contains(""""use_ssh":true"""), bodyOf(backend))

  test("deleting a push mirror is retried, because the generated remote name is never handed out again"):
    val backend = retryProbe(204, "")

    onApi(backend): api =>
      api.mirrors.deletePushMirror(Handle, Name, Mirror).map: _ =>
        assertEquals(methodOf(backend), "DELETE")
        assertEquals(pathOf(backend), s"$Endpoint/push_mirrors/remote_a1b2c3")
        assertEquals(backend.allInteractions.size, 2)

  test("repos.admin.pushMirrors.sync posts to the hyphenated sync path"):
    val backend = RecordingBackend(responding(200, ""))

    onApi(backend): api =>
      api.mirrors.syncPushMirrors(Handle, Name).map: _ =>
        assertEquals(methodOf(backend), "POST")
        assertEquals(pathOf(backend), s"$Endpoint/push_mirrors-sync")

  test("a push-mirror sync is never retried, because this library repeats no POST"):
    val backend = retryProbe(200, "")

    onApi(backend): api =>
      api.mirrors.attempt
        .syncPushMirrors(Handle, Name)
        .map: outcome =>
          outcome match
            case Left(CodebergError.Api(_, 503, _, _)) => ()
            case other => fail(s"a 503 on a push-mirror sync must surface as a 503, got $other")
          assertEquals(backend.allInteractions.size, 1, "the POST was retried")

  // --- fork syncing ---------------------------------------------------------

  test("the default fork-sync read and the branch one differ only by the branch segment"):
    val plain    = RecordingBackend(responding(200, RepositoryAdminApiSuite.SyncForkBody))
    val branched = RecordingBackend(responding(200, RepositoryAdminApiSuite.SyncForkBody))

    for
      _ <- onApi(plain)(api =>
             api.mirrors.forkSyncInfo(Handle, Name).map: _ =>
               assertEquals(methodOf(plain), "GET")
               assertEquals(pathOf(plain), s"$Endpoint/sync_fork")
           )
      _ <- onApi(branched)(api =>
             api.mirrors
               .branchForkSyncInfo(Handle, Name, Branch)
               .map: _ =>
                 assertEquals(methodOf(branched), "GET")
                 assertEquals(pathOf(branched), s"$Endpoint/sync_fork/release%2Fv1")
           )
    yield ()

  test("repos.admin.syncFork POSTs to the same path the fork-sync read GETs"):
    val backend = RecordingBackend(responding(204, ""))

    onApi(backend): api =>
      api.mirrors.syncFork(Handle, Name).map: _ =>
        assertEquals(methodOf(backend), "POST")
        assertEquals(pathOf(backend), s"$Endpoint/sync_fork")

  test("a fork sync is never retried, because this library repeats no POST"):
    val backend = retryProbe(204, "")

    onApi(backend): api =>
      api.mirrors.attempt
        .syncFork(Handle, Name)
        .map: outcome =>
          assert(outcome.isLeft, s"a 503 on a fork sync must not be retried into a success, got $outcome")
          assertEquals(backend.allInteractions.size, 1, "the POST was retried")

  test("a slashed branch name is one escaped segment, because sync_fork/{branch} is not a wildcard route"):
    val backend = RecordingBackend(responding(204, ""))

    onApi(backend): api =>
      api.mirrors.syncForkBranch(Handle, Name, Branch).map: _ =>
        assertEquals(methodOf(backend), "POST")
        assertEquals(pathOf(backend), s"$Endpoint/sync_fork/release%2Fv1")

  test("a fork-sync read reports how far behind the fork is"):
    onApi(responding(200, RepositoryAdminApiSuite.SyncForkBody)): api =>
      api.mirrors.forkSyncInfo(Handle, Name).map: info =>
        assertEquals(info.commitsBehind, 12L)
        assertEquals(info.isBehind, true)

  // --- watching -------------------------------------------------------------

  test("reading a subscription is a GET on the subscription path"):
    val backend = RecordingBackend(responding(200, RepositoryAdminApiSuite.WatchBody))

    onApi(backend): api =>
      api.watchers.subscription(Handle, Name).map: status =>
        assertEquals(pathOf(backend), s"$Endpoint/subscription")
        assertEquals(status.isNotifying, true)

  test("watching is a PUT that sends no body, because Forgejo declares none"):
    val backend = RecordingBackend(responding(200, RepositoryAdminApiSuite.WatchBody))

    onApi(backend): api =>
      api.watchers.watch(Handle, Name).map: _ =>
        assertEquals(methodOf(backend), "PUT")
        assertEquals(bodyOf(backend), NoBody)

  test("watching is retried, because it sets one named subscription and creates nothing"):
    val backend = retryProbe(200, RepositoryAdminApiSuite.WatchBody)

    onApi(backend): api =>
      api.watchers.watch(Handle, Name).map(_ => assertEquals(backend.allInteractions.size, 2))

  test("unwatching is retried for the same reason, and answers 204"):
    val backend = retryProbe(204, "")

    onApi(backend): api =>
      api.watchers.unwatch(Handle, Name).map: _ =>
        assertEquals(backend.allInteractions.size, 2)
        assertEquals(methodOf(backend), "DELETE")

  // --- people ---------------------------------------------------------------

  test("assignees and reviewers are separate unpaged listings on separate paths"):
    val assigning = RecordingBackend(responding(200, RepositoryAdminApiSuite.UserListBody))
    val reviewing = RecordingBackend(responding(200, RepositoryAdminApiSuite.UserListBody))

    for
      _ <- onApi(assigning): api =>
             api.watchers.assignees(Handle, Name).map: people =>
               assertEquals(pathOf(assigning), s"$Endpoint/assignees")
               assertEquals(queryOf(assigning), Nil)
               assertEquals(people.map(_.login.value), Vector("octocat"))
      _ <- onApi(reviewing)(api =>
             api.watchers.reviewers(Handle, Name).map(_ => assertEquals(pathOf(reviewing), s"$Endpoint/reviewers"))
           )
    yield ()

  test("stargazers and subscribers are paged listings on separate paths"):
    val starring = RecordingBackend(responding(200, RepositoryAdminApiSuite.UserListBody))
    val watching = RecordingBackend(responding(200, RepositoryAdminApiSuite.UserListBody))

    for
      _ <- onApi(starring): api =>
             api.watchers.stargazers(Handle, Name, window(3, 10)).map: _ =>
               assertEquals(pathOf(starring), s"$Endpoint/stargazers")
               assertEquals(queryOf(starring), List("page" -> "3", "limit" -> "10"))
      _ <-
        onApi(watching)(api =>
          api.watchers.subscribers(Handle, Name, PageParams.First).map(_ =>
            assertEquals(pathOf(watching), s"$Endpoint/subscribers")
          )
        )
    yield ()

  // --- branches -------------------------------------------------------------

  test("creating a branch posts the new name to the branches collection"):
    val backend = RecordingBackend(responding(201, RepositoryAdminApiSuite.BranchBody))

    onApi(backend): api =>
      api.createBranch(Handle, Name, CreateBranch.named(Branch).startingAt("main")).map: created =>
        assertEquals(pathOf(backend), s"$Endpoint/branches")
        assertEquals(bodyOf(backend), """{"new_branch_name":"release/v1","old_ref_name":"main"}""")
        assertEquals(created.name.value, "release/v1")

  test("deleting a branch is never retried, because a branch name is reused"):
    val backend = retryProbe(204, "")

    onApi(backend): api =>
      api.attempt
        .deleteBranch(Handle, Name, Branch)
        .map(outcome => assertAttemptNotRetried(backend, outcome, "the branch DELETE was retried"))

  test("renaming a branch is a PATCH on the branch's own path, answering nothing"):
    val backend = RecordingBackend(responding(204, ""))

    onApi(backend): api =>
      api.renameBranch(Handle, Name, Branch, RenameBranch(orFail(BranchName.from("v1")))).map: _ =>
        assertEquals(methodOf(backend), "PATCH")
        assertEquals(pathOf(backend), s"$Endpoint/branches/release/v1")
        assertEquals(bodyOf(backend), """{"name":"v1"}""")

  // --- contents -------------------------------------------------------------

  test("the root contents listing sends ref only when the caller named one"):
    val defaulted = RecordingBackend(responding(200, "[]"))
    val pinned    = RecordingBackend(responding(200, "[]"))

    for
      _ <- onApi(defaulted): api =>
             api.contents.contents(Handle, Name, None).map: _ =>
               assertEquals(pathOf(defaulted), s"$Endpoint/contents")
               assertEquals(queryOf(defaulted), Nil)
      _ <- onApi(pinned)(api =>
             api.contents
               .contents(Handle, Name, Some(orFail(RefName.from("main"))))
               .map(_ => assertEquals(queryOf(pinned), List("ref" -> "main")))
           )
    yield ()

  test("creating a file posts base64 to the file's own path"):
    val backend = RecordingBackend(responding(201, RepositoryAdminApiSuite.FileResponseBody))

    onApi(backend): api =>
      api.contents.createFile(Handle, Name, Path, CreateFile.of(FileBytes.ofText("hello"))).map: change =>
        assertEquals(methodOf(backend), "POST")
        assertEquals(pathOf(backend), s"$Endpoint/contents/docs/README.md")
        assert(bodyOf(backend).contains(""""content":"aGVsbG8=""""), bodyOf(backend))
        assertEquals(change.commit.map(_.sha.short), Some("aaaaaaa"))

  test("updating a file is a PUT carrying the sha guard"):
    val backend = RecordingBackend(responding(200, RepositoryAdminApiSuite.FileResponseBody))

    onApi(backend): api =>
      api.contents.updateFile(Handle, Name, Path, UpdateFile.of(FileBytes.ofText("hi"), Sha)).map: _ =>
        assertEquals(methodOf(backend), "PUT")
        assert(bodyOf(backend).contains(""""sha":"abcd1234""""), bodyOf(backend))

  test("an update is never retried, because after a lost success the sha guard can only report a conflict"):
    val backend = retryProbe(200, RepositoryAdminApiSuite.FileResponseBody)

    onApi(backend): api =>
      api.contents.attempt
        .updateFile(Handle, Name, Path, UpdateFile.of(FileBytes.ofText("hi"), Sha))
        .map(outcome => assertAttemptNotRetried(backend, outcome, "the guarded PUT was retried"))

  test("deleting a file is a DELETE that carries a body, which the spec requires"):
    val backend = RecordingBackend(responding(200, RepositoryAdminApiSuite.FileDeleteBody))

    onApi(backend): api =>
      api.contents.deleteFile(Handle, Name, Path, DeleteFile.of(Sha)).map: change =>
        assertEquals(methodOf(backend), "DELETE")
        assertEquals(pathOf(backend), s"$Endpoint/contents/docs/README.md")
        assert(bodyOf(backend).contains(""""sha":"abcd1234""""), bodyOf(backend))
        assertEquals(change.content, None)

  test("a file delete is never retried, because it creates a commit"):
    val backend = retryProbe(200, RepositoryAdminApiSuite.FileDeleteBody)

    onApi(backend): api =>
      api.contents.attempt
        .deleteFile(Handle, Name, Path, DeleteFile.of(Sha))
        .map(outcome => assertAttemptNotRetried(backend, outcome, "the file DELETE was retried"))

  test("a batch write posts to the contents collection and answers every entry it touched"):
    val backend = RecordingBackend(responding(201, RepositoryAdminApiSuite.FilesResponseBody))
    val batch   = ChangeFiles
      .of(FileOperation.Create(orFail(ContentPath.from("a.txt")), FileBytes.ofText("a")))
      .and(FileOperation.Delete(orFail(ContentPath.from("b.txt")), Sha))

    onApi(backend): api =>
      api.contents.changeFiles(Handle, Name, batch).map: changed =>
        assertEquals(pathOf(backend), s"$Endpoint/contents")
        assert(bodyOf(backend).contains(""""operation":"create""""), bodyOf(backend))
        assertEquals(changed.files.map(_.meta.name), Vector("a.txt"))

  // --- avatar ---------------------------------------------------------------

  test("updating an avatar posts base64 in a JSON body, never a multipart part"):
    val backend = RecordingBackend(responding(204, ""))

    onApi(backend): api =>
      api.updateAvatar(Handle, Name, orFail(AvatarImage.ofBase64("aGk="))).map: _ =>
        assertEquals(methodOf(backend), "POST")
        assertEquals(pathOf(backend), s"$Endpoint/avatar")
        assertEquals(bodyOf(backend), """{"image":"aGk="}""")

  test("deleting an avatar is retried, because it names one repository and creates nothing"):
    val backend = retryProbe(204, "")

    onApi(backend): api =>
      api.deleteAvatar(Handle, Name).map: _ =>
        assertEquals(methodOf(backend), "DELETE")
        assertEquals(pathOf(backend), s"$Endpoint/avatar")
        assertEquals(backend.allInteractions.size, 2)

  // --- reporting ------------------------------------------------------------

  test("the activity feed sends its calendar day before the paging parameters"):
    val backend = RecordingBackend(responding(200, "[]"))

    onApi(backend): api =>
      api.insights.activityFeed(Handle, Name, Some(LocalDate.of(2026, 8, 1)), window(1, 20)).map: _ =>
        assertEquals(pathOf(backend), s"$Endpoint/activities/feeds")
        assertEquals(queryOf(backend), List("date" -> "2026-08-01", "page" -> "1", "limit" -> "20"))

  test("the activity feed omits the day when the caller named none"):
    val backend = RecordingBackend(responding(200, "[]"))

    onApi(backend): api =>
      api.insights.activityFeed(Handle, Name, None, PageParams.First).map: _ =>
        assertEquals(queryOf(backend).map((key, _) => key), List("page", "limit"))

  test("the language statistics decode a bare object into a breakdown"):
    val backend = RecordingBackend(responding(200, """{"Go": 100, "Scala": 20}"""))

    onApi(backend): api =>
      api.insights.languages(Handle, Name).map: breakdown =>
        assertEquals(pathOf(backend), s"$Endpoint/languages")
        assertEquals(breakdown.dominant, Some("Go"))
        assertEquals(breakdown.total, 120L)

  test("the pin-allowance read answers both flags"):
    val backend = RecordingBackend(responding(200, """{"issues": true, "pull_requests": false}"""))

    onApi(backend): api =>
      api.insights.newPinAllowed(Handle, Name).map: allowed =>
        assertEquals(pathOf(backend), s"$Endpoint/new_pin_allowed")
        assertEquals(allowed, IssuePinsAllowed(issues = true, pullRequests = false))

  test("the pinned-issue listing is unpaged and sits under the issues path"):
    val backend = RecordingBackend(responding(200, RepositoryAdminApiSuite.IssueListBody))

    onApi(backend): api =>
      api.insights.pinnedIssues(Handle, Name).map: pinned =>
        assertEquals(pathOf(backend), s"$Endpoint/issues/pinned")
        assertEquals(queryOf(backend), Nil)
        assertEquals(pinned.map(_.number.value), Vector(42L))

  test("the signing key is returned verbatim, because it is not JSON"):
    val backend = RecordingBackend(responding(200, RepositoryAdminApiSuite.ArmoredKey))

    onApi(backend): api =>
      api.insights.signingKey(Handle, Name).map: key =>
        assertEquals(pathOf(backend), s"$Endpoint/signing-key.gpg")
        assertEquals(key.map(_.armored), Some(RepositoryAdminApiSuite.ArmoredKey))

  test("a repository that signs nothing answers an empty body, which is a success and not a failure"):
    onApi(responding(200, "")): api =>
      api.insights.signingKey(Handle, Name).map(key => assertEquals(key, None))

  test("the tracked-time listing sends the shared filters before the paging parameters"):
    val backend = RecordingBackend(responding(200, "[]"))
    val query   = TrackedTimeQuery.Empty.forUser("octocat")

    onApi(backend): api =>
      api.insights.trackedTimes(Handle, Name, query, window(1, 50)).map: _ =>
        assertEquals(pathOf(backend), s"$Endpoint/times")
        assertEquals(queryOf(backend), List("user" -> "octocat", "page" -> "1", "limit" -> "50"))

  test("the topic search is instance-wide and unwraps the topics envelope"):
    val backend = RecordingBackend(responding(200, RepositoryAdminApiSuite.TopicSearchBody))

    onApi(backend): api =>
      api.insights.searchTopics("scala", window(1, 10)).map: page =>
        assertEquals(pathOf(backend), "https://forge.example/api/v1/topics/search")
        assertEquals(queryOf(backend), List("q" -> "scala", "page" -> "1", "limit" -> "10"))
        assertEquals(page.items.map(_.name), Vector("scala"))

  // --- failures -------------------------------------------------------------

  test("a 404 fails the convenience rail with a CodebergException carrying the Api failure"):
    onApi(responding(404, RepositoryAdminApiSuite.NotFoundBody)): api =>
      api.byId(orFail(RepositoryId.from(12L))).failed.map:
        case CodebergException(error) =>
          assertEquals(summary(error), (RepositoryAdminApi.GetByIdOperation, 404, Some("GetRepositoryByID")))
        case other                    => fail(s"expected a CodebergException, got $other")

  test("a 404 reaches the typed rail as a Left reporting the very same failure"):
    onApi(responding(404, RepositoryAdminApiSuite.NotFoundBody)): api =>
      for
        raised <- api.byId(orFail(RepositoryId.from(12L))).failed
        typed  <- api.attempt.byId(orFail(RepositoryId.from(12L)))
      yield assertRailsAgree(raised, typed)

  test("both rails agree on a paged listing failure as well, so the choice of rail is only a choice of style"):
    onApi(responding(403, RepositoryAdminApiSuite.ForbiddenBody)): api =>
      for
        raised <- api.mirrors.pushMirrors(Handle, Name, PageParams.First).failed
        typed  <- api.mirrors.attempt.pushMirrors(Handle, Name, PageParams.First)
      yield assertRailsAgree(raised, typed)

  test("both rails agree on a unit-returning write as well"):
    onApi(responding(403, RepositoryAdminApiSuite.ForbiddenBody)): api =>
      for
        raised <- api.delete(Handle, Name).failed
        typed  <- api.attempt.delete(Handle, Name)
      yield assertRailsAgree(raised, typed)

  test("a 423 is an Api failure — it is what every write against an archived repository answers"):
    onApi(responding(423, RepositoryAdminApiSuite.ArchivedBody)): api =>
      api.contents.attempt.createFile(Handle, Name, Path, CreateFile.of(FileBytes.ofText("x"))).map:
        case Left(CodebergError.Api(_, status, _, _)) => assertEquals(status, 423)
        case other                                    => fail(s"expected an Api failure, got $other")

  test("a 409 from a guarded update is an Api failure, which is how a concurrent edit surfaces"):
    onApi(responding(409, RepositoryAdminApiSuite.ConflictBody)): api =>
      api.contents.attempt.updateFile(Handle, Name, Path, UpdateFile.of(FileBytes.ofText("x"), Sha)).map:
        case Left(CodebergError.Api(_, status, _, _)) => assertEquals(status, 409)
        case other                                    => fail(s"expected an Api failure, got $other")

  test("a 200 whose payload does not fit the model becomes DecodingFailed, never an escaping codec exception"):
    onApi(responding(200, """{"remote_address":"https://example.test"}""")): api =>
      api.mirrors.attempt.pushMirror(Handle, Name, Mirror).map:
        case Left(CodebergError.DecodingFailed(_, _, path, _)) => assertEquals(path.render, "$")
        case other                                             => fail(s"expected a decoding failure, got $other")

  test("a push-mirror body that does not decode withholds raw remote_address credentials from failure diagnostics"):
    val undecodable = """{"remote_address":"https://bot:secret@remote.example/owner/repo.git"}"""
    val single      = onApi(responding(200, undecodable))(api => api.mirrors.attempt.pushMirror(Handle, Name, Mirror))
    val listing     =
      onApi(responding(200, s"[$undecodable]"))(api => api.mirrors.attempt.pushMirrors(Handle, Name, PageParams.First))

    for
      one  <- single
      many <- listing
    yield
      for (outcome, rawLength) <- List((one, undecodable.length), (many, undecodable.length + 2)) do
        outcome match
          case Left(error @ CodebergError.DecodingFailed(_, snippet, path, _)) =>
            assertEquals(path.render, "$")
            assertEquals(snippet, ApiPipeline.redactedSnippet(rawLength))
            assert(!snippet.contains("secret"), s"the credential reached the snippet: $snippet")
            assert(!error.describe.contains("secret"), s"the credential reached the description: ${error.describe}")
          case other                                                           =>
            fail(s"expected a decoding failure, got $other")

  test("a failure carries the operation id of the endpoint it came from, so an alert can name it"):
    onApi(responding(403, RepositoryAdminApiSuite.ForbiddenBody)): api =>
      api.attempt.deleteAvatar(Handle, Name).map: outcome =>
        assertEquals(operationOf(outcome), RepositoryAdminApi.DeleteAvatarOperation)

  test("admin, contents, and mirrors attempt mirrors forward remaining operations and match Future rail failures"):
    val createRepo = CreateRepository.named(Name).initialised
    val transfer   = TransferRepository.to(Handle)
    val branchCmd  = CreateBranch.named(Branch).startingAt("main")
    val renameCmd  = RenameBranch(orFail(BranchName.from("v1")))
    val avatar     = orFail(AvatarImage.ofBase64("aGk="))
    val batch      = ChangeFiles.of(FileOperation.Create(orFail(ContentPath.from("a.txt")), FileBytes.ofText("a")))
    val mirrorCmd  = CreatePushMirror.to("https://example.test/a.git").overSsh

    for
      _ <- checkAttempt(
             201,
             RepositoryAdminApiSuite.RepositoryBody,
             "POST",
             s"$Root/user/repos",
             RepositoryAdminApi.CreateOperation
           )(
             _.create(createRepo)
           )(_.attempt.create(createRepo))(r => assertEquals(r.slug.name, Name))
      _ <- checkAttempt(
             202,
             RepositoryAdminApiSuite.RepositoryBody,
             "POST",
             s"$Endpoint/transfer",
             RepositoryAdminApi.TransferOperation
           )(
             _.transfer(Handle, Name, transfer)
           )(_.attempt.transfer(Handle, Name, transfer))(r => assertEquals(r.slug.name, Name))
      _ <- checkAttempt(
             202,
             RepositoryAdminApiSuite.RepositoryBody,
             "POST",
             s"$Endpoint/transfer/accept",
             RepositoryAdminApi.AcceptTransferOperation
           )(
             _.acceptTransfer(Handle, Name)
           )(_.attempt.acceptTransfer(Handle, Name))(r => assertEquals(r.slug.name, Name))
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.RepositoryBody,
             "POST",
             s"$Endpoint/transfer/reject",
             RepositoryAdminApi.RejectTransferOperation
           )(
             _.rejectTransfer(Handle, Name)
           )(_.attempt.rejectTransfer(Handle, Name))(r => assertEquals(r.slug.name, Name))
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.RepositoryBody,
             "POST",
             s"$Endpoint/convert",
             RepositoryAdminApi.ConvertOperation
           )(
             _.convert(Handle, Name)
           )(_.attempt.convert(Handle, Name))(r => assertEquals(r.slug.name, Name))
      _ <- checkAttempt(
             201,
             RepositoryAdminApiSuite.BranchBody,
             "POST",
             s"$Endpoint/branches",
             RepositoryAdminApi.CreateBranchOperation
           )(
             _.createBranch(Handle, Name, branchCmd)
           )(_.attempt.createBranch(Handle, Name, branchCmd))(b => assertEquals(b.name, Branch))
      _ <- checkAttempt(204, "", "PATCH", s"$Endpoint/branches/release/v1", RepositoryAdminApi.RenameBranchOperation)(
             _.renameBranch(Handle, Name, Branch, renameCmd)
           )(_.attempt.renameBranch(Handle, Name, Branch, renameCmd))(u => assertEquals(u, ()))
      _ <- checkAttempt(204, "", "POST", s"$Endpoint/avatar", RepositoryAdminApi.UpdateAvatarOperation)(
             _.updateAvatar(Handle, Name, avatar)
           )(_.attempt.updateAvatar(Handle, Name, avatar))(u => assertEquals(u, ()))
      _ <- checkAttempt(200, "[]", "GET", s"$Endpoint/contents", RepositoryContentApi.ListContentsOperation)(
             _.contents.contents(Handle, Name, None)
           )(_.contents.attempt.contents(Handle, Name, None))(c => assertEquals(c, Vector.empty))
      _ <- checkAttempt(
             201,
             RepositoryAdminApiSuite.FilesResponseBody,
             "POST",
             s"$Endpoint/contents",
             RepositoryContentApi.ChangeFilesOperation
           )(
             _.contents.changeFiles(Handle, Name, batch)
           )(_.contents.attempt.changeFiles(Handle, Name, batch))(c =>
             assertEquals(c.files.map(_.meta.name), Vector("a.txt"))
           )
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.PushMirrorBody,
             "POST",
             s"$Endpoint/push_mirrors",
             RepositoryMirrorApi.AddPushMirrorOperation
           )(
             _.mirrors.addPushMirror(Handle, Name, mirrorCmd)
           )(_.mirrors.attempt.addPushMirror(Handle, Name, mirrorCmd))(m => assertEquals(m.remoteName, Mirror))
      _ <- checkAttempt(
             204,
             "",
             "DELETE",
             s"$Endpoint/push_mirrors/remote_a1b2c3",
             RepositoryMirrorApi.DeletePushMirrorOperation
           )(
             _.mirrors.deletePushMirror(Handle, Name, Mirror)
           )(_.mirrors.attempt.deletePushMirror(Handle, Name, Mirror))(u => assertEquals(u, ()))
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.SyncForkBody,
             "GET",
             s"$Endpoint/sync_fork",
             RepositoryMirrorApi.ForkSyncInfoOperation
           )(
             _.mirrors.forkSyncInfo(Handle, Name)
           )(_.mirrors.attempt.forkSyncInfo(Handle, Name))(i => assertEquals(i.commitsBehind, 12L))
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.SyncForkBody,
             "GET",
             s"$Endpoint/sync_fork/release%2Fv1",
             RepositoryMirrorApi.BranchForkSyncInfoOperation
           )(
             _.mirrors.branchForkSyncInfo(Handle, Name, Branch)
           )(_.mirrors.attempt.branchForkSyncInfo(Handle, Name, Branch))(i => assertEquals(i.isBehind, true))
      _ <-
        checkAttempt(204, "", "POST", s"$Endpoint/sync_fork/release%2Fv1", RepositoryMirrorApi.SyncForkBranchOperation)(
          _.mirrors.syncForkBranch(Handle, Name, Branch)
        )(_.mirrors.attempt.syncForkBranch(Handle, Name, Branch))(u => assertEquals(u, ()))
    yield ()

  test("insights and watchers attempt mirrors forward every operation and match Future rail failures"):
    for
      _ <- checkAttempt(200, "[]", "GET", s"$Endpoint/activities/feeds", RepositoryInsightApi.ListActivityFeedOperation)(
             _.insights.activityFeed(Handle, Name, None, PageParams.First)
           )(_.insights.attempt.activityFeed(Handle, Name, None, PageParams.First))(p => assert(p.items.isEmpty))
      _ <- checkAttempt(200, """{"Go":100}""", "GET", s"$Endpoint/languages", RepositoryInsightApi.GetLanguagesOperation)(
             _.insights.languages(Handle, Name)
           )(_.insights.attempt.languages(Handle, Name))(b => assertEquals(b.dominant, Some("Go")))
      _ <- checkAttempt(
             200,
             """{"issues":true,"pull_requests":false}""",
             "GET",
             s"$Endpoint/new_pin_allowed",
             RepositoryInsightApi.NewPinAllowedOperation
           )(
             _.insights.newPinAllowed(Handle, Name)
           )(_.insights.attempt.newPinAllowed(Handle, Name))(a => assertEquals(a.issues, true))
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.IssueListBody,
             "GET",
             s"$Endpoint/issues/pinned",
             RepositoryInsightApi.ListPinnedIssuesOperation
           )(
             _.insights.pinnedIssues(Handle, Name)
           )(_.insights.attempt.pinnedIssues(Handle, Name))(i => assertEquals(i.map(_.number.value), Vector(42L)))
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.ArmoredKey,
             "GET",
             s"$Endpoint/signing-key.gpg",
             RepositoryInsightApi.SigningKeyOperation
           )(
             _.insights.signingKey(Handle, Name)
           )(_.insights.attempt.signingKey(Handle, Name))(k =>
             assertEquals(k.map(_.armored), Some(RepositoryAdminApiSuite.ArmoredKey))
           )
      _ <- checkAttempt(200, "[]", "GET", s"$Endpoint/times", RepositoryInsightApi.ListTrackedTimesOperation)(
             _.insights.trackedTimes(Handle, Name, TrackedTimeQuery.Empty, PageParams.First)
           )(_.insights.attempt.trackedTimes(Handle, Name, TrackedTimeQuery.Empty, PageParams.First))(p =>
             assert(p.items.isEmpty)
           )
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.TopicSearchBody,
             "GET",
             s"$Root/topics/search",
             RepositoryInsightApi.SearchTopicsOperation
           )(
             _.insights.searchTopics("scala", PageParams.First)
           )(_.insights.attempt.searchTopics("scala", PageParams.First))(p =>
             assertEquals(p.items.map(_.name), Vector("scala"))
           )
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.WatchBody,
             "GET",
             s"$Endpoint/subscription",
             RepositoryWatcherApi.GetSubscriptionOperation
           )(
             _.watchers.subscription(Handle, Name)
           )(_.watchers.attempt.subscription(Handle, Name))(w => assertEquals(w.isNotifying, true))
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.WatchBody,
             "PUT",
             s"$Endpoint/subscription",
             RepositoryWatcherApi.WatchOperation
           )(
             _.watchers.watch(Handle, Name)
           )(_.watchers.attempt.watch(Handle, Name))(w => assertEquals(w.isNotifying, true))
      _ <- checkAttempt(204, "", "DELETE", s"$Endpoint/subscription", RepositoryWatcherApi.UnwatchOperation)(
             _.watchers.unwatch(Handle, Name)
           )(_.watchers.attempt.unwatch(Handle, Name))(u => assertEquals(u, ()))
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.UserListBody,
             "GET",
             s"$Endpoint/assignees",
             RepositoryWatcherApi.ListAssigneesOperation
           )(
             _.watchers.assignees(Handle, Name)
           )(_.watchers.attempt.assignees(Handle, Name))(u => assertEquals(u.map(_.login.value), Vector("octocat")))
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.UserListBody,
             "GET",
             s"$Endpoint/reviewers",
             RepositoryWatcherApi.ListReviewersOperation
           )(
             _.watchers.reviewers(Handle, Name)
           )(_.watchers.attempt.reviewers(Handle, Name))(u => assertEquals(u.map(_.login.value), Vector("octocat")))
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.UserListBody,
             "GET",
             s"$Endpoint/stargazers",
             RepositoryWatcherApi.ListStargazersOperation
           )(
             _.watchers.stargazers(Handle, Name, PageParams.First)
           )(_.watchers.attempt.stargazers(Handle, Name, PageParams.First))(p =>
             assertEquals(p.items.map(_.login.value), Vector("octocat"))
           )
      _ <- checkAttempt(
             200,
             RepositoryAdminApiSuite.UserListBody,
             "GET",
             s"$Endpoint/subscribers",
             RepositoryWatcherApi.ListSubscribersOperation
           )(
             _.watchers.subscribers(Handle, Name, PageParams.First)
           )(_.watchers.attempt.subscribers(Handle, Name, PageParams.First))(p =>
             assertEquals(p.items.map(_.login.value), Vector("octocat"))
           )
    yield ()

  // --- harness --------------------------------------------------------------

  private def checkAttempt[A](
      status: Int,
      body: String,
      expectedMethod: String,
      expectedPath: String,
      expectedOperation: String,
  )(
      futureCall: RepositoryAdminApi => Future[A]
  )(
      attemptCall: RepositoryAdminApi => Future[Either[CodebergError, A]]
  )(check: A => Unit): Future[Unit] =
    val okBackend = RecordingBackend(responding(status, body))
    for
      _ <- onApi(okBackend): api =>
             attemptCall(api).map:
               case Right(value) =>
                 check(value)
                 assertEquals(methodOf(okBackend), expectedMethod)
                 assertEquals(pathOf(okBackend), expectedPath)
               case Left(error)  => fail(s"expected Right, got Left($error)")
      _ <- onApi(responding(403, RepositoryAdminApiSuite.ForbiddenBody)): api =>
             for
               raised <- futureCall(api).failed
               typed  <- attemptCall(api)
             yield
               assertEquals(operationOf(typed), expectedOperation)
               assertRailsAgree(raised, typed)
    yield ()

  /** Builds the API under test on a pipeline over `backend`, releasing the timer whatever happens. */
  private def onApi[A](backend: Backend[Future])(use: RepositoryAdminApi => Future[A]): Future[A] =
    onPipeline(backend)(pipeline => use(RepositoryAdminApi(pipeline)))

  /** A recording backend that fails once with a retryable status and then succeeds.
    *
    * One interaction means the call was not repeated; two mean it was.
    */
  private def retryProbe(status: Int, body: String): Backend[Future] & RecordingBackend =
    RecordingBackend(
      cycling(ResponseStub.adjust("", StatusCode(503)), ResponseStub.adjust(body, StatusCode(status)))
    )

/** The response bodies this suite stubs, kept out of the test bodies so each test reads as one behaviour.
  *
  * All of them are hand-written from `spec/swagger.v1.json`; no endpoint in this group has a golden capture.
  */
object RepositoryAdminApiSuite:

  private val PagedHeaders: List[Header] =
    List(
      Header("x-total-count", "97"),
      Header("link", """<https://forge.example/api/v1/x?page=2>; rel="next""""),
    )

  private val RepositoryBody: String =
    """{"id": 12, "name": "forgejo", "full_name": "forgejo/forgejo", "owner": {"id": 3, "login": "forgejo"}}"""

  private val BranchBody: String =
    """{"name": "release/v1", "commit": {"id": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}}"""

  private val PushMirrorBody: String =
    """{"remote_name": "remote_a1b2c3", "remote_address": "https://example.test/a.git", "sync_on_commit": true}"""

  private val PushMirrorListBody: String = s"[$PushMirrorBody]"

  private val SyncForkBody: String =
    """{"allowed": true, "commits_behind": 12, "base_commit": "aaaa", "fork_commit": "bbbb"}"""

  private val WatchBody: String = """{"subscribed": true, "ignored": false}"""

  private val UserListBody: String = """[{"id": 3, "login": "octocat"}]"""

  private val IssueListBody: String = """[{"id": 900, "number": 42, "title": "pinned", "state": "open"}]"""

  private val TopicSearchBody: String =
    """{"topics": [{"id": 41, "topic_name": "scala", "repo_count": 137}]}"""

  private val FileResponseBody: String =
    """{"commit": {"sha": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"},
      | "content": {"name": "README.md", "path": "docs/README.md",
      |             "sha": "1111111111111111111111111111111111111111", "type": "file"}}""".stripMargin

  private val FileDeleteBody: String =
    """{"commit": {"sha": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}, "content": null}"""

  private val FilesResponseBody: String =
    """{"commit": {"sha": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"},
      | "files": [{"name": "a.txt", "path": "a.txt",
      |            "sha": "1111111111111111111111111111111111111111", "type": "file"}]}""".stripMargin

  private val ArmoredKey: String =
    "-----BEGIN PGP PUBLIC KEY BLOCK-----\n\nmQINBGAA\n-----END PGP PUBLIC KEY BLOCK-----"

  private val NotFoundBody: String = """{"message": "GetRepositoryByID", "url": "https://forge.example/api/swagger"}"""

  private val ForbiddenBody: String = """{"message": "token does not have scope", "url": "https://forge.example"}"""

  private val ArchivedBody: String = """{"message": "repository is archived", "url": "https://forge.example"}"""

  private val ConflictBody: String = """{"message": "sha does not match", "url": "https://forge.example"}"""
