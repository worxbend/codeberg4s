package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.issues.{IssueApi, IssueNumber, LockIssue}
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.repositories.actions.{
  JobAttempt,
  JobId,
  JobLogQuery,
  JobStepNumber,
  RepositoryActionApi,
  RunId
}
import com.worxbend.codeberg4s.repositories.gitdata.{CommitInclude, CompareRange, RepositoryGitApi}
import com.worxbend.codeberg4s.users.account.UserActionApi

import sttp.client4.testing.RecordingBackend

import munit.FunSuite

import java.time.Instant

/** End-to-end stub tests for Forgejo 17 additions on IssueApi, RepositoryActionApi, RepositoryGitApi, and
  * UserActionApi.
  */
final class Forgejo17ClientApiSuite extends FunSuite with ClientSuiteHarness:

  private val Org: Owner          = orFail(Owner.from("worxbend"))
  private val Repo: RepoName      = orFail(RepoName.from("codeberg4s"))
  private val Num: IssueNumber    = orFail(IssueNumber.from(7L))
  private val Job: JobId          = orFail(JobId.from(42L))
  private val Run: RunId          = orFail(RunId.from(11L))
  private val Range: CompareRange = orFail(CompareRange.from("main...feature"))

  test("IssueApi.lock PUTs lock body, never retries on 503, and agrees across rails"):
    val ok    = RecordingBackend(responding(204, ""))
    val flaky = RecordingBackend(flakyThen(204, ""))
    for
      _ <- onPipeline(ok): p =>
             val api = IssueApi(p)
             for
               _ <- api.lock(Org, Repo, Num, LockIssue.withReason("off-topic"))
               r <- api.attempt.lock(Org, Repo, Num, LockIssue.Empty)
             yield
               assertEquals(methodOf(ok), "PUT")
               assertEquals(pathOf(ok), s"$Root/repos/worxbend/codeberg4s/issues/7/lock")
               assertEquals(r, Right(()))
      _ <- onPipeline(flaky): p =>
             IssueApi(p).attempt.lock(Org, Repo, Num, LockIssue.Empty).map: res =>
               assertEquals(attemptsOn(flaky), 1)
               assert(res.isLeft)
    yield ()

  test("IssueApi.unlock DELETEs lock, never retries on 503, and agrees across rails"):
    val ok    = RecordingBackend(responding(204, ""))
    val flaky = RecordingBackend(flakyThen(204, ""))
    for
      _ <- onPipeline(ok): p =>
             val api = IssueApi(p)
             for
               _ <- api.unlock(Org, Repo, Num)
               r <- api.attempt.unlock(Org, Repo, Num)
             yield
               assertEquals(methodOf(ok), "DELETE")
               assertEquals(pathOf(ok), s"$Root/repos/worxbend/codeberg4s/issues/7/lock")
               assertEquals(r, Right(()))
      _ <- onPipeline(flaky): p =>
             IssueApi(p).attempt.unlock(Org, Repo, Num).map: res =>
               assertEquals(attemptsOn(flaky), 1)
               assert(res.isLeft)
    yield ()

  test("IssueApi.setDeadline Option overload sends null when clearing"):
    val clearBackend = RecordingBackend(responding(201, """{"due_date":null}"""))
    val setBackend   = RecordingBackend(responding(201, """{"due_date":"2026-12-31T00:00:00Z"}"""))
    for
      _ <- onPipeline(clearBackend): p =>
             IssueApi(p).setDeadline(Org, Repo, Num, None).map: cleared =>
               assertEquals(cleared.dueDate, None)
               assertEquals(bodyOf(clearBackend), """{"due_date":null}""")
      _ <- onPipeline(setBackend): p =>
             IssueApi(p).attempt.setDeadline(Org, Repo, Num, Some(Instant.parse("2026-12-31T00:00:00Z"))).map: either =>
               assertEquals(either.map(_.dueDate), Right(Some(Instant.parse("2026-12-31T00:00:00Z"))))
               assertEquals(bodyOf(setBackend), """{"due_date":"2026-12-31T00:00:00Z"}""")
    yield ()

  test("RepositoryActionApi.job GETs single job details with steps on both rails"):
    val body    =
      """{"id":42,"name":"test","html_url":"https://forge.example/j/42","steps":[{"number":0,"name":"Set up job","status":"success"}]}"""
    val backend = RecordingBackend(responding(200, body))
    onPipeline(backend): p =>
      val api = RepositoryActionApi(p)
      for
        details <- api.job(Org, Repo, Job)
        either  <- api.attempt.job(Org, Repo, Job)
      yield
        assertEquals(methodOf(backend), "GET")
        assertEquals(pathOf(backend), s"$Root/repos/worxbend/codeberg4s/actions/jobs/42")
        assertEquals(details.job.id.value, 42L)
        assertEquals(details.htmlUrl, Some("https://forge.example/j/42"))
        assertEquals(details.steps.map(_.number), Vector(0L))
        assertEquals(either, Right(details))

  test("RepositoryActionApi.rerunJob and rerunRun POST without retry on both rails"):
    val jobOk    = RecordingBackend(responding(204, ""))
    val jobFlaky = RecordingBackend(flakyThen(204, ""))
    val runOk    = RecordingBackend(responding(204, ""))
    val runFlaky = RecordingBackend(flakyThen(204, ""))
    for
      _ <- onPipeline(jobOk): p =>
             val api = RepositoryActionApi(p)
             for
               _ <- api.rerunJob(Org, Repo, Job)
               r <- api.attempt.rerunJob(Org, Repo, Job)
             yield
               assertEquals(methodOf(jobOk), "POST")
               assertEquals(pathOf(jobOk), s"$Root/repos/worxbend/codeberg4s/actions/jobs/42/rerun")
               assertEquals(r, Right(()))
      _ <- onPipeline(jobFlaky): p =>
             RepositoryActionApi(p).attempt.rerunJob(Org, Repo, Job).map: res =>
               assertEquals(attemptsOn(jobFlaky), 1)
               assert(res.isLeft)
      _ <- onPipeline(runOk): p =>
             val api = RepositoryActionApi(p)
             for
               _ <- api.rerunRun(Org, Repo, Run)
               r <- api.attempt.rerunRun(Org, Repo, Run)
             yield
               assertEquals(methodOf(runOk), "POST")
               assertEquals(pathOf(runOk), s"$Root/repos/worxbend/codeberg4s/actions/runs/11/rerun")
               assertEquals(r, Right(()))
      _ <- onPipeline(runFlaky): p =>
             RepositoryActionApi(p).attempt.rerunRun(Org, Repo, Run).map: res =>
               assertEquals(attemptsOn(runFlaky), 1)
               assert(res.isLeft)
    yield ()

  test("RepositoryActionApi.jobLogs query overload sends step, q, qi, and format on both rails"):
    val backend = RecordingBackend(responding(200, """{"time":"2026-12-01T00:00:00Z","content":"ok"}"""))
    val query   = JobLogQuery.Empty
      .forAttempt(orFail(JobAttempt.from(1L)))
      .forStep(orFail(JobStepNumber.from(2)))
      .matching("ok")
      .ignoringCase
      .asNdjson
    onPipeline(backend): p =>
      val api = RepositoryActionApi(p)
      for
        text   <- api.jobLogs(Org, Repo, Job, query)
        either <- api.attempt.jobLogs(Org, Repo, Job, query)
      yield
        assertEquals(pathOf(backend), s"$Root/repos/worxbend/codeberg4s/actions/jobs/42/logs")
        assertEquals(
          queryOf(backend),
          List("attempt" -> "1", "step" -> "2", "q" -> "ok", "qi" -> "true", "format" -> "ndjson"),
        )
        assertEquals(either, Right(text))

  test("RepositoryGitApi.compare CommitInclude overload sends verification and files on both rails"):
    val backend = RecordingBackend(responding(200, """{"total_commits":0,"commits":[]}"""))
    val include = CommitInclude.Default.withoutVerification.withoutFiles
    onPipeline(backend): p =>
      val api = RepositoryGitApi(p)
      for
        cmp    <- api.compare(Org, Repo, Range, include)
        either <- api.attempt.compare(Org, Repo, Range, include)
      yield
        assertEquals(pathOf(backend), s"$Root/repos/worxbend/codeberg4s/compare/main...feature")
        assertEquals(queryOf(backend), List("verification" -> "false", "files" -> "false"))
        assertEquals(either, Right(cmp))

  test("UserActionApi.secrets pages GET /user/actions/secrets on both rails"):
    val backend = RecordingBackend(responding(200, """[{"name":"DEPLOY_KEY","created_at":"2026-12-01T00:00:00Z"}]"""))
    onPipeline(backend): p =>
      val api = UserActionApi(p)
      for
        page   <- api.secrets(PageParams.First)
        either <- api.attempt.secrets(PageParams.First)
      yield
        assertEquals(methodOf(backend), "GET")
        assertEquals(pathOf(backend), s"$Root/user/actions/secrets")
        assertEquals(page.items.map(_.name.value), Vector("DEPLOY_KEY"))
        assertEquals(either.map(_.items), Right(page.items))
