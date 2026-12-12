package com.worxbend.codeberg4s.pulls

import com.worxbend.codeberg4s.CallContext
import com.worxbend.codeberg4s.ClientSuiteHarness
import com.worxbend.codeberg4s.CodebergClient
import com.worxbend.codeberg4s.CodebergConfig
import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.CodebergException
import com.worxbend.codeberg4s.Owner
import com.worxbend.codeberg4s.RepoName
import com.worxbend.codeberg4s.auth.Auth
import com.worxbend.codeberg4s.core.Telemetry
import com.worxbend.codeberg4s.issues.LabelId
import com.worxbend.codeberg4s.issues.StateFilter
import com.worxbend.codeberg4s.paging.PageNumber
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.repositories.BranchName
import com.worxbend.codeberg4s.repositories.CommitSha
import com.worxbend.codeberg4s.syntax.discard

import sttp.client4.Backend
import sttp.client4.testing.RecordingBackend
import sttp.model.Header

import munit.FunSuite

import scala.concurrent.Future
import scala.jdk.CollectionConverters.*

import java.util.concurrent.CopyOnWriteArrayList

/** [[PullRequestApi]] over a `BackendStub`: nothing in this suite opens a socket.
  *
  * The subject is the wiring — which URI is dialled, which query parameters and which body are sent, what each rail
  * does with a failure, and what the paging headers are allowed to decide. Decoding itself is asserted against the
  * golden captures in `modules/codec`, so the payloads here are small hand-written bodies chosen to exercise a seam.
  */
final class PullRequestApiSuite extends FunSuite with ClientSuiteHarness:

  private val Handle: Owner = orFail(Owner.from("forgejo"))

  private val Name: RepoName = orFail(RepoName.from("forgejo"))

  private val Number: PullRequestNumber = orFail(PullRequestNumber.from(13726L))

  private val Base: BranchName = orFail(BranchName.from("forgejo"))

  private val Topic: BranchName = orFail(BranchName.from("fix-pep691"))

  private val Head: CommitSha = orFail(CommitSha.from("48079baa8d387f3ab770cc144c367409ddc2a879"))

  // --- reads ----------------------------------------------------------------

  test("a single-pull-request read maps the instance's payload to a domain pull request"):
    onApi(responding(200, PullRequestApiSuite.MergedBody)): api =>
      api.get(Handle, Name, Number).map: pull =>
        assertEquals(pull.number.value, 13726L)
        assertEquals(pull.title, "fix: bad quoting in hook scripts")
        assertEquals(pull.state.isMerged, true)
        assertEquals(pull.author.map(_.login.value), Some("patdyn"))

  test("a single-pull-request read targets /repos/{owner}/{repo}/pulls/{index} on the configured instance"):
    val backend = RecordingBackend(responding(200, PullRequestApiSuite.MergedBody))

    onApi(backend): api =>
      api
        .get(Handle, Name, Number)
        .map(_ => assertEquals(dialled(backend), "https://forge.example/api/v1/repos/forgejo/forgejo/pulls/13726"))

  test("pulls.list sends page and limit together, because limit alone is silently ignored"):
    val backend = RecordingBackend(responding(200, "[]"))

    onApi(backend): api =>
      api
        .list(Handle, Name, PullRequestQuery.Empty, window(2, 25))
        .map: _ =>
          assertEquals(pathOf(backend), "https://forge.example/api/v1/repos/forgejo/forgejo/pulls")
          assertEquals(queryOf(backend), List("page" -> "2", "limit" -> "25"))

  test("pulls.list sends only the filters the caller set, and repeats labels rather than joining them"):
    val backend = RecordingBackend(responding(200, "[]"))
    val query   = PullRequestQuery.Empty
      .withState(StateFilter.All)
      .sortedBy(PullRequestSort.RecentUpdate)
      .withLabels(Vector(orFail(LabelId.from(201023L)), orFail(LabelId.from(201030L))))
      .withBase(Base)

    onApi(backend): api =>
      api
        .list(Handle, Name, query, PageParams.First)
        .map: _ =>
          assertEquals(
            queryOf(backend),
            List(
              "state"  -> "all",
              "sort"   -> "recentupdate",
              "base"   -> "forgejo",
              "labels" -> "201023",
              "labels" -> "201030",
              "page"   -> "1",
              "limit"  -> "30",
            ),
          )

  test("pulls.list ends where rel=next says it ends, not where a short page suggests"):
    onApi(responding(200, PullRequestApiSuite.PullListBody, PullRequestApiSuite.PagedHeaders)): api =>
      api.list(Handle, Name, PullRequestQuery.Empty, window(1, 30)).map: page =>
        assertEquals(page.size, 1)
        assertEquals(page.totalCount, Some(167))
        assertEquals(page.nextPage.map(_.value), Some(2))
        assertEquals(page.isLast, false)

  test("a page past the end is an empty page, not a failure — Forgejo answers 200 with []"):
    onApi(responding(200, "[]")): api =>
      api.list(Handle, Name, PullRequestQuery.Empty, PageParams.First).map: page =>
        assertEquals(page.items, Vector.empty[PullRequest])
        assertEquals(page.isLast, true)

  test("pulls.reviews.list targets the pull request's reviews and pages by the total, since no Link is sent"):
    val backend = RecordingBackend(responding(200, PullRequestApiSuite.ReviewListBody, PullRequestApiSuite.TotalOnly))

    onApi(backend): api =>
      api.reviews.list(Handle, Name, Number, PageParams.First).map: page =>
        assertEquals(pathOf(backend), "https://forge.example/api/v1/repos/forgejo/forgejo/pulls/13726/reviews")
        assertEquals(queryOf(backend), List("page" -> "1", "limit" -> "30"))
        assertEquals(page.items.map(_.state), Vector(Some(ReviewState.Approved)))
        assertEquals(page.totalCount, Some(3))
        assertEquals(page.nextPage.map(_.value), Some(2), "one review of three served: the total says two more pages")
        assertEquals(page.isLast, false)

  test("pulls.commits.list decodes the repository wave's commit model"):
    val backend = RecordingBackend(responding(200, PullRequestApiSuite.CommitListBody))

    onApi(backend): api =>
      api.commits(Handle, Name, Number, PageParams.First).map: page =>
        assertEquals(pathOf(backend), "https://forge.example/api/v1/repos/forgejo/forgejo/pulls/13726/commits")
        assertEquals(page.items.map(_.sha.value), Vector(Head.value))
        assertEquals(page.items.flatMap(_.author).map(_.login.value), Vector("patdyn"))

  test("pulls.files.list decodes the changed files and their counts"):
    val backend = RecordingBackend(responding(200, PullRequestApiSuite.FileListBody))

    onApi(backend): api =>
      api.files(Handle, Name, Number, PageParams.First).map: page =>
        assertEquals(pathOf(backend), "https://forge.example/api/v1/repos/forgejo/forgejo/pulls/13726/files")
        assertEquals(page.items.map(_.filename), Vector("modules/git/hook_generate.go"))
        assertEquals(page.items.map(_.changes), Vector(34L))

  // --- writes ---------------------------------------------------------------

  test("pulls.create POSTs the rendered CreatePullRequestOption to the repository's pulls"):
    val backend = RecordingBackend(responding(201, PullRequestApiSuite.MergedBody))
    val command = orFail(CreatePullRequest.of("fix the quoting", PullRequestHead.branch(Topic), Base))

    onApi(backend): api =>
      api.create(Handle, Name, command).map: pull =>
        assertEquals(methodOf(backend), "POST")
        assertEquals(pathOf(backend), "https://forge.example/api/v1/repos/forgejo/forgejo/pulls")
        assertEquals(bodyOf(backend), """{"title":"fix the quoting","head":"fix-pep691","base":"forgejo"}""")
        assertEquals(pull.number.value, 13726L)

  test("pulls.create is never retried, because a repeat would open a second pull request"):
    val backend = RecordingBackend(flakyThen(201, PullRequestApiSuite.MergedBody))
    val command = orFail(CreatePullRequest.of("fix the quoting", PullRequestHead.branch(Topic), Base))

    onApi(backend): api =>
      api.attempt
        .create(Handle, Name, command)
        .map: outcome =>
          assert(outcome.isLeft, s"a 503 on create must not be retried into a success, got $outcome")
          assertEquals(backend.allInteractions.size, 1, "the POST was retried")

  test("a read is retried, so the eligibility difference is real and not a comment"):
    val backend = RecordingBackend(flakyThen(200, PullRequestApiSuite.MergedBody))

    onApi(backend): api =>
      api.get(Handle, Name, Number).map: pull =>
        assertEquals(pull.number.value, 13726L)
        assertEquals(backend.allInteractions.size, 2, "the 503 was not retried")

  test("pulls.edit PATCHes only what the command sets"):
    val backend = RecordingBackend(responding(201, PullRequestApiSuite.MergedBody))

    onApi(backend): api =>
      api
        .edit(Handle, Name, Number, EditPullRequest.Empty.close)
        .map: _ =>
          assertEquals(methodOf(backend), "PATCH")
          assertEquals(pathOf(backend), "https://forge.example/api/v1/repos/forgejo/forgejo/pulls/13726")
          assertEquals(bodyOf(backend), """{"state":"closed"}""")

  test("pulls.edit is never retried either, because a partial update is not idempotent here"):
    val backend = RecordingBackend(flakyThen(201, PullRequestApiSuite.MergedBody))

    onApi(backend): api =>
      api.attempt
        .edit(Handle, Name, Number, EditPullRequest.Empty.close)
        .map(outcome => assertAttemptNotRetried(backend, outcome, "the PATCH was retried"))

  // --- the merge ------------------------------------------------------------

  test("pulls.merge POSTs the merge form to the pull request's merge endpoint"):
    val backend = RecordingBackend(responding(200, ""))

    onApi(backend): api =>
      api
        .merge(Handle, Name, Number, orFail(MergePullRequest.using(MergeStyle.Squash)))
        .map: _ =>
          assertEquals(methodOf(backend), "POST")
          assertEquals(pathOf(backend), "https://forge.example/api/v1/repos/forgejo/forgejo/pulls/13726/merge")
          assertEquals(bodyOf(backend), """{"Do":"squash"}""")

  /** The most consequential assertion in the suite: a retried merge can merge commits the caller never approved. */
  test("pulls.merge is never retried, whatever the failure"):
    val backend = RecordingBackend(flakyThen(200, ""))

    onApi(backend): api =>
      api.attempt
        .merge(Handle, Name, Number, orFail(MergePullRequest.using(MergeStyle.Merge)))
        .map: outcome =>
          assert(outcome.isLeft, s"a 503 on merge must not be retried into a success, got $outcome")
          assertEquals(backend.allInteractions.size, 1, "the merge was sent twice")

  test("a merge sends the head guard when the caller asked for one, which is what makes a repeat safe"):
    val backend = RecordingBackend(responding(200, ""))

    onApi(backend): api =>
      api
        .merge(Handle, Name, Number, orFail(MergePullRequest.using(MergeStyle.Merge)).expecting(Head))
        .map(_ => assertEquals(bodyOf(backend), s"""{"Do":"merge","head_commit_id":"${Head.value}"}"""))

  test("a merge ignores the response body, so a 200 decorated with a payload still succeeds"):
    onApi(responding(200, """{"unexpected":true}""")): api =>
      api
        .merge(Handle, Name, Number, orFail(MergePullRequest.using(MergeStyle.Merge)))
        .map(outcome => assertEquals(outcome, ()))

  test("a 405 refusal reaches both rails identically, carrying the merge operation id"):
    onApi(responding(405, PullRequestApiSuite.RefusedBody)): api =>
      for
        raised <- api.merge(Handle, Name, Number, orFail(MergePullRequest.using(MergeStyle.Merge))).failed
        typed  <- api.attempt.merge(Handle, Name, Number, orFail(MergePullRequest.using(MergeStyle.Merge)))
      yield
        assertEquals(operationOf(typed), PullRequestApi.MergeOperation)
        assertRailsAgree(raised, typed)

  // --- failures -------------------------------------------------------------

  test("a 404 fails the convenience rail with a CodebergException carrying the Api failure"):
    onApi(responding(404, PullRequestApiSuite.NotFoundBody)): api =>
      api.get(Handle, Name, Number).failed.map:
        case CodebergException(error) =>
          assertEquals(summary(error), (PullRequestApi.GetOperation, 404, Some("GetPullRequestByIndex")))
        case other                    => fail(s"expected a CodebergException, got $other")

  test("a 404 reaches the typed rail as a Left reporting the very same failure"):
    onApi(responding(404, PullRequestApiSuite.NotFoundBody)): api =>
      for
        raised <- api.get(Handle, Name, Number).failed
        typed  <- api.attempt.get(Handle, Name, Number)
      yield assertRailsAgree(raised, typed)

  test("both rails agree on a review listing failure as well, so the choice of rail is only a choice of style"):
    onApi(responding(404, PullRequestApiSuite.NotFoundBody)): api =>
      for
        raised <- api.reviews.list(Handle, Name, Number, PageParams.First).failed
        typed  <- api.reviews.attempt.list(Handle, Name, Number, PageParams.First)
      yield assertRailsAgree(raised, typed)

  test("a 400 is an Api failure too — Forgejo uses it for validation alongside 422"):
    onApi(responding(400, PullRequestApiSuite.ValidationBody)): api =>
      api.attempt.list(Handle, Name, PullRequestQuery.Empty, PageParams.First).map:
        case Left(CodebergError.Api(_, status, _, _)) => assertEquals(status, 400)
        case other                                    => fail(s"expected an Api failure, got $other")

  test("a 200 whose payload does not fit the model becomes DecodingFailed, never an escaping codec exception"):
    onApi(responding(200, """{"id":1,"title":"t","state":"open"}""")): api =>
      api.attempt.get(Handle, Name, Number).map:
        case Left(CodebergError.DecodingFailed(_, _, path, _)) => assertEquals(path.render, "$.number")
        case other                                             => fail(s"expected a decoding failure, got $other")

  test("a bad element of a list body reports its position, all the way through the pipeline"):
    val body = """[{"id":1,"number":1,"title":"t","state":"open"},{"id":2,"number":2,"title":"t"}]"""

    onApi(responding(200, body)): api =>
      api.attempt.list(Handle, Name, PullRequestQuery.Empty, PageParams.First).map:
        case Left(CodebergError.DecodingFailed(_, _, path, _)) => assertEquals(path.render, "$[1].state")
        case other                                             => fail(s"expected a decoding failure, got $other")

  test("pulls.attempt mirrors forward remaining operations and match Future rail failures"):
    val base = "https://forge.example/api/v1/repos/forgejo/forgejo/pulls"
    val head = PullRequestHead.branch(Topic)

    for
      _ <- verifyAttemptParity(
             PullRequestApi.apply,
             200,
             PullRequestApiSuite.CommitListBody,
             "GET",
             s"$base/13726/commits",
             PullRequestApi.ListCommitsOperation,
             404,
             PullRequestApiSuite.NotFoundBody,
           )(_.commits(Handle, Name, Number, PageParams.First))(
             _.attempt.commits(Handle, Name, Number, PageParams.First)
           )(p => assertEquals(p.items.map(_.sha), Vector(Head)))
      _ <- verifyAttemptParity(
             PullRequestApi.apply,
             200,
             PullRequestApiSuite.FileListBody,
             "GET",
             s"$base/13726/files",
             PullRequestApi.ListFilesOperation,
             404,
             PullRequestApiSuite.NotFoundBody,
           )(_.files(Handle, Name, Number, PageParams.First))(_.attempt.files(Handle, Name, Number, PageParams.First))(
             p => assertEquals(p.items.map(_.changes), Vector(34L))
           )
      _ <- verifyAttemptParity(
             PullRequestApi.apply,
             200,
             PullRequestApiSuite.PullListBody,
             "GET",
             s"$base/pinned",
             PullRequestApi.ListPinnedOperation,
             404,
             PullRequestApiSuite.NotFoundBody,
           )(_.pinned(Handle, Name))(_.attempt.pinned(Handle, Name))(p => assertEquals(p.map(_.number), Vector(Number)))
      _ <- verifyAttemptParity(
             PullRequestApi.apply,
             200,
             PullRequestApiSuite.MergedBody,
             "GET",
             s"$base/forgejo/fix-pep691",
             PullRequestApi.GetByBaseHeadOperation,
             404,
             PullRequestApiSuite.NotFoundBody,
           )(_.getByBaseHead(Handle, Name, Base, head))(_.attempt.getByBaseHead(Handle, Name, Base, head))(pr =>
             assertEquals(pr.number, Number)
           )
      _ <- verifyAttemptParity(
             PullRequestApi.apply,
             200,
             "diff --git a/a b/a",
             "GET",
             s"$base/13726.diff",
             PullRequestApi.DownloadOperation,
             404,
             PullRequestApiSuite.NotFoundBody,
           )(_.download(Handle, Name, Number, DiffRequest.of(DiffFormat.Diff)))(
             _.attempt.download(Handle, Name, Number, DiffRequest.of(DiffFormat.Diff))
           )(raw => assertEquals(raw, "diff --git a/a b/a"))
      _ <- verifyAttemptParity(
             PullRequestApi.apply,
             204,
             "",
             "DELETE",
             s"$base/13726/merge",
             PullRequestApi.CancelScheduledMergeOperation,
             404,
             PullRequestApiSuite.NotFoundBody,
           )(_.cancelScheduledMerge(Handle, Name, Number))(_.attempt.cancelScheduledMerge(Handle, Name, Number))(u =>
             assertEquals(u, ())
           )
    yield ()

  // --- the merge probe and telemetry ---------------------------------------

  test("a 404 from the merge probe answers false without reporting an error to telemetry"):
    val observed = Observed()

    onClient(responding(404, PullRequestApiSuite.NotFoundBody), observed): client =>
      client.pulls.isMerged(Handle, Name, Number).map: merged =>
        assertEquals(merged, false)
        assertEquals(observed.events, Vector("request", "response 404"))

  test("a 403 from the merge probe is still reported to telemetry as an error"):
    val observed = Observed()

    onClient(responding(403, PullRequestApiSuite.NotFoundBody), observed): client =>
      client.pulls.isMerged(Handle, Name, Number).failed.map:
        case CodebergException(CodebergError.Api(_, 403, _, _)) =>
          // One error for the attempt, one for the final failure, as ApiPipeline documents.
          assertEquals(observed.events, Vector("request", "response 403", "error", "error"))
        case other                                              => fail(s"expected a 403 Api failure, got $other")

  // --- harness --------------------------------------------------------------

  /** Records the kind of every telemetry callback, in order; safe to call from any thread. */
  private final class Observed extends Telemetry[Future]:
    private val recorded = CopyOnWriteArrayList[String]()

    override def onRequest(ctx: CallContext): Future[Unit]                     = record("request")
    override def onResponse(ctx: CallContext, status: Int): Future[Unit]       = record(s"response $status")
    override def onError(ctx: CallContext, error: CodebergError): Future[Unit] = record("error")

    def events: Vector[String] = recorded.asScala.toVector

    private def record(kind: String): Future[Unit] =
      recorded.add(kind).discard
      Future.unit

  /** Builds a whole client over `backend` reporting to `telemetry`, closing it whatever happens. */
  private def onClient[A](backend: Backend[Future], telemetry: Telemetry[Future])(
      use: CodebergClient => Future[A]
  ): Future[A] =
    val config = CodebergConfig(Auth.Anonymous).copy(baseUri = Instance, retry = ClientSuiteHarness.PromptRetry)
    val client = CodebergClient.usingBackend(config, backend, telemetry)

    use(client).transform: outcome =>
      client.close()
      outcome

  /** Builds the API under test on a pipeline over `backend`, releasing the timer whatever happens. */
  private def onApi[A](backend: Backend[Future])(use: PullRequestApi => Future[A]): Future[A] =
    onPipeline(backend)(pipeline => use(PullRequestApi(pipeline)))

/** The response bodies this suite stubs, kept out of the test bodies so each test reads as one behaviour. */
object PullRequestApiSuite:

  /** `golden/pull/single-merged.json`, reduced to the keys these tests assert on. */
  private val MergedBody: String =
    """{
      |  "id": 2785448,
      |  "number": 13726,
      |  "title": "fix: bad quoting in hook scripts",
      |  "state": "closed",
      |  "user": {"id": 91002, "login": "patdyn"},
      |  "assignee": null,
      |  "assignees": null,
      |  "milestone": null,
      |  "due_date": null,
      |  "labels": [],
      |  "merged": true,
      |  "merged_at": "2026-08-01T19:15:31+02:00",
      |  "merge_commit_sha": "38615e78ed86c1eaaadd086f00a807ea4cc96a19",
      |  "merged_by": {"id": 222642, "login": "mfenniak"},
      |  "closed_at": "2026-08-01T19:15:31+02:00"
      |}""".stripMargin

  private val PullListBody: String = s"[$MergedBody]"

  private val ReviewListBody: String =
    """[{
      |  "id": 1654076,
      |  "state": "APPROVED",
      |  "user": {"id": 222642, "login": "mfenniak"},
      |  "team": null,
      |  "commit_id": "48079baa8d387f3ab770cc144c367409ddc2a879",
      |  "body": "",
      |  "html_url": ""
      |}]""".stripMargin

  private val CommitListBody: String =
    """[{
      |  "sha": "48079baa8d387f3ab770cc144c367409ddc2a879",
      |  "author": {"id": 91002, "login": "patdyn"},
      |  "commit": {"message": "fix: bad quoting in hook scripts"}
      |}]""".stripMargin

  private val FileListBody: String =
    """[{
      |  "filename": "modules/git/hook_generate.go",
      |  "status": "changed",
      |  "additions": 17,
      |  "deletions": 17,
      |  "changes": 34
      |}]""".stripMargin

  /** The paging headers `docs/HAZARDS.md` §5 captured verbatim, with the host swapped for the stub's. */
  private val PagedHeaders: List[Header] =
    List(
      Header("X-Total-Count", "167"),
      Header(
        "Link",
        "<https://forge.example/api/v1/repos/forgejo/forgejo/pulls?limit=30&page=2>; rel=\"next\"," +
          "<https://forge.example/api/v1/repos/forgejo/forgejo/pulls?limit=30&page=6>; rel=\"last\"",
      ),
    )

  /** What `golden/MANIFEST.md` records for `/pulls/{n}/reviews`: a total, and no `Link` at all. */
  private val TotalOnly: List[Header] = List(Header("X-Total-Count", "3"))

  /** A 404 shaped like `golden/error/404-repo-not-found.json`: a Go symbol for a message, and the useful text in
    * `errors`.
    */
  private val NotFoundBody: String =
    """{"message":"GetPullRequestByIndex","url":"https://codeberg.org/api/swagger",""" +
      """"errors":["pull request does not exist"]}"""

  private val ValidationBody: String =
    """{"message":"ListPullRequests","url":"https://codeberg.org/api/swagger","errors":["invalid state"]}"""

  /** The ordinary "no" from a merge: Forgejo answers `405` when the merge is refused rather than failing outright. */
  private val RefusedBody: String =
    """{"message":"Merge","url":"https://codeberg.org/api/swagger","errors":["The pull request has merge conflicts"]}"""
