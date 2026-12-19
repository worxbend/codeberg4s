package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.issues.{IssueApi, IssueNumber, LockIssue}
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
import sttp.model.Header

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

  test("IssueApi.lock PUTs both reason and empty bodies, never retries on 503, and agrees across rails"):
    val okReason = RecordingBackend(responding(204, ""))
    val okEmpty  = RecordingBackend(responding(204, ""))
    val flaky    = RecordingBackend(flakyThen(204, ""))
    val conflict = responding(409, """{"message":"issue is already locked"}""")
    for
      _ <- onPipeline(okReason): p =>
             IssueApi(p).lock(Org, Repo, Num, LockIssue.withReason("off-topic")).map: _ =>
               assertEquals(methodOf(okReason), "PUT")
               assertEquals(pathOf(okReason), s"$Root/repos/worxbend/codeberg4s/issues/7/lock")
               assertEquals(bodyOf(okReason), """{"reason":"off-topic"}""")
      _ <- onPipeline(okEmpty): p =>
             IssueApi(p).attempt.lock(Org, Repo, Num, LockIssue.Empty).map: r =>
               assertEquals(methodOf(okEmpty), "PUT")
               assertEquals(pathOf(okEmpty), s"$Root/repos/worxbend/codeberg4s/issues/7/lock")
               assertEquals(bodyOf(okEmpty), "{}")
               assertEquals(r, Right(()))
      _ <- onPipeline(flaky): p =>
             IssueApi(p).attempt.lock(Org, Repo, Num, LockIssue.Empty).map: res =>
               assertAttemptNotRetried(flaky, res, "IssueApi.lock must not retry")
      _ <- onPipeline(conflict): p =>
             val api = IssueApi(p)
             for
               raised <- api.lock(Org, Repo, Num, LockIssue.Empty).failed
               typed  <- api.attempt.lock(Org, Repo, Num, LockIssue.Empty)
             yield assertRailsAgree(raised, typed, (IssueApi.LockOperation, 409, Some("issue is already locked")))
    yield ()

  test("IssueApi.unlock DELETEs bodiless lock, never retries on 503, and agrees across rails"):
    val ok       = RecordingBackend(responding(204, ""))
    val flaky    = RecordingBackend(flakyThen(204, ""))
    val conflict = responding(409, """{"message":"issue is not locked"}""")
    for
      _ <- onPipeline(ok): p =>
             val api = IssueApi(p)
             for
               _ <- api.unlock(Org, Repo, Num)
               r <- api.attempt.unlock(Org, Repo, Num)
             yield
               assertEquals(methodOf(ok), "DELETE")
               assertEquals(pathOf(ok), s"$Root/repos/worxbend/codeberg4s/issues/7/lock")
               assertEquals(bodyOf(ok), NoBody)
               assertEquals(r, Right(()))
      _ <- onPipeline(flaky): p =>
             IssueApi(p).attempt.unlock(Org, Repo, Num).map: res =>
               assertAttemptNotRetried(flaky, res, "IssueApi.unlock must not retry")
      _ <- onPipeline(conflict): p =>
             val api = IssueApi(p)
             for
               raised <- api.unlock(Org, Repo, Num).failed
               typed  <- api.attempt.unlock(Org, Repo, Num)
             yield assertRailsAgree(raised, typed, (IssueApi.UnlockOperation, 409, Some("issue is not locked")))
    yield ()

  test("IssueApi.setDeadline Option overload sends null when clearing and agrees across rails on errors"):
    val clearBackend = RecordingBackend(responding(201, """{"due_date":null}"""))
    val setBackend   = RecordingBackend(responding(201, """{"due_date":"2026-12-31T00:00:00Z"}"""))
    val invalid      = responding(422, """{"message":"invalid deadline"}""")
    for
      _ <- onPipeline(clearBackend): p =>
             IssueApi(p).setDeadline(Org, Repo, Num, None).map: cleared =>
               assertEquals(cleared.dueDate, None)
               assertEquals(bodyOf(clearBackend), """{"due_date":null}""")
      _ <- onPipeline(setBackend): p =>
             IssueApi(p).attempt.setDeadline(Org, Repo, Num, Some(Instant.parse("2026-12-31T00:00:00Z"))).map: either =>
               assertEquals(either.map(_.dueDate), Right(Some(Instant.parse("2026-12-31T00:00:00Z"))))
               assertEquals(bodyOf(setBackend), """{"due_date":"2026-12-31T00:00:00Z"}""")
      _ <- onPipeline(invalid): p =>
             val api = IssueApi(p)
             for
               raised <- api.setDeadline(Org, Repo, Num, None).failed
               typed  <- api.attempt.setDeadline(Org, Repo, Num, None)
             yield assertRailsAgree(raised, typed, (IssueApi.SetDeadlineOperation, 422, Some("invalid deadline")))
    yield ()

  test("RepositoryActionApi.job GETs single job details, handles null/omitted steps, retries 503, and agrees on errors"):
    val body      =
      """{"id":42,"name":"test","html_url":"https://forge.example/j/42","steps":[{"number":0,"name":"Set up job","status":"success"}]}"""
    val nullSteps = """{"id":42,"name":"test","steps":null}"""
    val omitSteps = """{"id":42,"name":"test"}"""
    val malformed = """{"id":0,"name":"test"}"""
    val backend   = RecordingBackend(responding(200, body))
    val flaky     = RecordingBackend(flakyThen(200, body))
    val notFound  = responding(404, """{"message":"job not found"}""")
    for
      _ <- onPipeline(backend): p =>
             val api = RepositoryActionApi(p)
             for
               details <- api.job(Org, Repo, Job)
               either  <- api.attempt.job(Org, Repo, Job)
             yield
               assertEquals(methodOf(backend), "GET")
               assertEquals(pathOf(backend), s"$Root/repos/worxbend/codeberg4s/actions/jobs/42")
               assertEquals(details.job.id.value, 42L)
               assertEquals(details.htmlUrl, Some("https://forge.example/j/42"))
               assertEquals(details.steps.map(_.number.value), Vector(0L))
               assertEquals(either, Right(details))
      _ <- onPipeline(responding(200, nullSteps)): p =>
             RepositoryActionApi(p).job(Org, Repo, Job).map: details =>
               assertEquals(details.htmlUrl, None)
               assertEquals(details.steps, Vector.empty)
      _ <- onPipeline(responding(200, omitSteps)): p =>
             RepositoryActionApi(p).attempt.job(Org, Repo, Job).map: either =>
               assertEquals(either.map(_.steps), Right(Vector.empty))
      _ <- onPipeline(responding(200, malformed)): p =>
             val api = RepositoryActionApi(p)
             for
               raised <- api.job(Org, Repo, Job).failed
               typed  <- api.attempt.job(Org, Repo, Job)
             yield (raised, typed) match
               case (
                     CodebergException(CodebergError.DecodingFailed(rCtx, _, _, _)),
                     Left(CodebergError.DecodingFailed(tCtx, _, _, _))
                   ) =>
                 assertEquals(rCtx.operation, RepositoryActionApi.GetJobOperation)
                 assertEquals(tCtx.operation, RepositoryActionApi.GetJobOperation)
               case other => fail(s"expected DecodingFailed on both rails for malformed job, got $other")
      _ <- onPipeline(flaky): p =>
             RepositoryActionApi(p).job(Org, Repo, Job).map: details =>
               assertEquals(details.job.id.value, 42L)
               assertEquals(attemptsOn(flaky), 2)
      _ <- onPipeline(notFound): p =>
             val api = RepositoryActionApi(p)
             for
               raised <- api.job(Org, Repo, Job).failed
               typed  <- api.attempt.job(Org, Repo, Job)
             yield assertRailsAgree(raised, typed, (RepositoryActionApi.GetJobOperation, 404, Some("job not found")))
    yield ()

  test("RepositoryActionApi.rerunJob and rerunRun POST without retry and agree across rails on error"):
    val jobOk    = RecordingBackend(responding(204, ""))
    val jobFlaky = RecordingBackend(flakyThen(204, ""))
    val jobErr   = responding(400, """{"message":"job is still running"}""")
    val runOk    = RecordingBackend(responding(204, ""))
    val runFlaky = RecordingBackend(flakyThen(204, ""))
    val runErr   = responding(400, """{"message":"run is still running"}""")
    for
      _ <- onPipeline(jobOk): p =>
             val api = RepositoryActionApi(p)
             for
               _ <- api.rerunJob(Org, Repo, Job)
               r <- api.attempt.rerunJob(Org, Repo, Job)
             yield
               assertEquals(methodOf(jobOk), "POST")
               assertEquals(pathOf(jobOk), s"$Root/repos/worxbend/codeberg4s/actions/jobs/42/rerun")
               assertEquals(bodyOf(jobOk), NoBody)
               assertEquals(r, Right(()))
      _ <- onPipeline(jobFlaky): p =>
             RepositoryActionApi(p).attempt.rerunJob(Org, Repo, Job).map: res =>
               assertAttemptNotRetried(jobFlaky, res, "RepositoryActionApi.rerunJob must not retry")
      _ <- onPipeline(jobErr): p =>
             val api = RepositoryActionApi(p)
             for
               raised <- api.rerunJob(Org, Repo, Job).failed
               typed  <- api.attempt.rerunJob(Org, Repo, Job)
             yield assertRailsAgree(
               raised,
               typed,
               (RepositoryActionApi.RerunJobOperation, 400, Some("job is still running")),
             )
      _ <- onPipeline(runOk): p =>
             val api = RepositoryActionApi(p)
             for
               _ <- api.rerunRun(Org, Repo, Run)
               r <- api.attempt.rerunRun(Org, Repo, Run)
             yield
               assertEquals(methodOf(runOk), "POST")
               assertEquals(pathOf(runOk), s"$Root/repos/worxbend/codeberg4s/actions/runs/11/rerun")
               assertEquals(bodyOf(runOk), NoBody)
               assertEquals(r, Right(()))
      _ <- onPipeline(runFlaky): p =>
             RepositoryActionApi(p).attempt.rerunRun(Org, Repo, Run).map: res =>
               assertAttemptNotRetried(runFlaky, res, "RepositoryActionApi.rerunRun must not retry")
      _ <- onPipeline(runErr): p =>
             val api = RepositoryActionApi(p)
             for
               raised <- api.rerunRun(Org, Repo, Run).failed
               typed  <- api.attempt.rerunRun(Org, Repo, Run)
             yield assertRailsAgree(
               raised,
               typed,
               (RepositoryActionApi.RerunRunOperation, 400, Some("run is still running")),
             )
    yield ()

  test("RepositoryActionApi.jobLogs handles full query, text/case query, empty query, 206, 503 retry, and errors"):
    val fullBackend  = RecordingBackend(responding(200, """{"time":"2026-12-01T00:00:00Z","content":"ok"}"""))
    val textBackend  = RecordingBackend(responding(200, "ERR line\n"))
    val emptyBackend = RecordingBackend(responding(200, "full log line\n"))
    val partial      = RecordingBackend(responding(206, "partial log chunk\n"))
    val flaky        = RecordingBackend(flakyThen(200, "recovered log\n"))
    val notFound     = responding(404, """{"message":"log unavailable"}""")
    val query        = JobLogQuery.Empty
      .forAttempt(orFail(JobAttempt.from(1L)))
      .forStep(orFail(JobStepNumber.from(2L)))
      .matching("ok")
      .ignoringCase
      .asNdjson
    val textQuery    = JobLogQuery.Empty.matching("ERR").matchingCase.asText
    for
      _ <- onPipeline(fullBackend): p =>
             val api = RepositoryActionApi(p)
             for
               text   <- api.jobLogs(Org, Repo, Job, query)
               either <- api.attempt.jobLogs(Org, Repo, Job, query)
             yield
               assertEquals(pathOf(fullBackend), s"$Root/repos/worxbend/codeberg4s/actions/jobs/42/logs")
               assertEquals(
                 queryOf(fullBackend),
                 List("attempt" -> "1", "step" -> "2", "q" -> "ok", "qi" -> "true", "format" -> "ndjson"),
               )
               assertEquals(either, Right(text))
      _ <- onPipeline(textBackend): p =>
             val api = RepositoryActionApi(p)
             for
               text   <- api.jobLogs(Org, Repo, Job, textQuery)
               either <- api.attempt.jobLogs(Org, Repo, Job, textQuery)
             yield
               assertEquals(
                 queryOf(textBackend),
                 List("q" -> "ERR", "qi" -> "false", "format" -> "text"),
               )
               assertEquals(text, "ERR line\n")
               assertEquals(either, Right("ERR line\n"))
      _ <- onPipeline(emptyBackend): p =>
             val api = RepositoryActionApi(p)
             for
               text   <- api.jobLogs(Org, Repo, Job, JobLogQuery.Empty)
               either <- api.attempt.jobLogs(Org, Repo, Job, JobLogQuery.Empty)
             yield
               assertEquals(queryOf(emptyBackend), Nil)
               assertEquals(text, "full log line\n")
               assertEquals(either, Right("full log line\n"))
      _ <- onPipeline(partial): p =>
             val api = RepositoryActionApi(p)
             for
               text   <- api.jobLogs(Org, Repo, Job, JobLogQuery.Empty)
               either <- api.attempt.jobLogs(Org, Repo, Job, JobLogQuery.Empty)
             yield
               assertEquals(text, "partial log chunk\n")
               assertEquals(either, Right("partial log chunk\n"))
      _ <- onPipeline(flaky): p =>
             RepositoryActionApi(p).jobLogs(Org, Repo, Job, JobLogQuery.Empty).map: text =>
               assertEquals(text, "recovered log\n")
               assertEquals(attemptsOn(flaky), 2)
      _ <- onPipeline(notFound): p =>
             val api = RepositoryActionApi(p)
             for
               raised <- api.jobLogs(Org, Repo, Job, JobLogQuery.Empty).failed
               typed  <- api.attempt.jobLogs(Org, Repo, Job, JobLogQuery.Empty)
             yield assertRailsAgree(
               raised,
               typed,
               (RepositoryActionApi.JobLogsOperation, 404, Some("log unavailable")),
             )
    yield ()

  test(
    "RepositoryGitApi.compare sends verification/files, preserves slashed range, omits stat, retries 503, and agrees on error"
  ):
    val body         = """{"total_commits":0,"commits":[]}"""
    val backend      = RecordingBackend(responding(200, body))
    val explicitTrue = RecordingBackend(responding(200, body))
    val statOmitted  = RecordingBackend(responding(200, body))
    val flaky        = RecordingBackend(flakyThen(200, body))
    val notFound     = responding(404, """{"message":"ref not found"}""")
    val include      = CommitInclude.Default.withoutStat.withoutVerification.withoutFiles
    val explicit     = CommitInclude.Default.withVerificationIncluded.withFilesIncluded
    val slashedRange = orFail(CompareRange.from("release/1.0...feature/forgejo-17"))
    for
      _ <- onPipeline(backend): p =>
             val api = RepositoryGitApi(p)
             for
               cmp    <- api.compare(Org, Repo, Range, include)
               either <- api.attempt.compare(Org, Repo, Range, include)
             yield
               assertEquals(pathOf(backend), s"$Root/repos/worxbend/codeberg4s/compare/main...feature")
               assertEquals(queryOf(backend), List("verification" -> "false", "files" -> "false"))
               assertEquals(either, Right(cmp))
      _ <- onPipeline(explicitTrue): p =>
             val api = RepositoryGitApi(p)
             for
               cmp    <- api.compare(Org, Repo, slashedRange, explicit)
               either <- api.attempt.compare(Org, Repo, slashedRange, explicit)
             yield
               assertEquals(
                 pathOf(explicitTrue),
                 s"$Root/repos/worxbend/codeberg4s/compare/release/1.0...feature/forgejo-17",
               )
               assertEquals(queryOf(explicitTrue), List("verification" -> "true", "files" -> "true"))
               assertEquals(either, Right(cmp))
      _ <- onPipeline(statOmitted): p =>
             RepositoryGitApi(p).compare(Org, Repo, Range, CommitInclude.Default.withoutStat).map: _ =>
               assertEquals(queryOf(statOmitted), Nil)
      _ <- onPipeline(flaky): p =>
             RepositoryGitApi(p).compare(Org, Repo, Range, CommitInclude.Default).map: _ =>
               assertEquals(attemptsOn(flaky), 2)
      _ <- onPipeline(notFound): p =>
             val api = RepositoryGitApi(p)
             for
               raised <- api.compare(Org, Repo, Range, include).failed
               typed  <- api.attempt.compare(Org, Repo, Range, include)
             yield assertRailsAgree(raised, typed, (RepositoryGitApi.CompareOperation, 404, Some("ref not found")))
    yield ()

  test(
    "UserActionApi.secrets pages GET /user/actions/secrets, handles empty page and decode failure, retries 503, and agrees on error"
  ):
    val body      = """[{"name":"DEPLOY_KEY","created_at":"2026-12-01T00:00:00Z"}]"""
    val headers   = List(
      Header("Link", s"""<$Root/user/actions/secrets?page=3&limit=10>; rel="next""""),
      Header("X-Total-Count", "25"),
    )
    val backend   = RecordingBackend(responding(200, body, headers))
    val flaky     = RecordingBackend(flakyThen(200, body))
    val forbidden = responding(403, """{"message":"token lacks scope"}""")
    val params    = window(2, 10)
    for
      _ <- onPipeline(backend): p =>
             val api = UserActionApi(p)
             for
               page   <- api.secrets(params)
               either <- api.attempt.secrets(params)
             yield
               assertEquals(methodOf(backend), "GET")
               assertEquals(pathOf(backend), s"$Root/user/actions/secrets")
               assertEquals(queryOf(backend), List("page" -> "2", "limit" -> "10"))
               assertEquals(page.items.map(_.name.value), Vector("DEPLOY_KEY"))
               assertEquals(page.nextPage.map(_.value), Some(3))
               assertEquals(page.totalCount, Some(25))
               assertEquals(either, Right(page))
      _ <- onPipeline(responding(200, "[]")): p =>
             val api = UserActionApi(p)
             for
               page   <- api.secrets(params)
               either <- api.attempt.secrets(params)
             yield
               assertEquals(page.items, Vector.empty)
               assertEquals(page.nextPage, None)
               assertEquals(page.totalCount, None)
               assertEquals(either, Right(page))
      _ <- onPipeline(responding(200, """[{"name":""}]""")): p =>
             val api = UserActionApi(p)
             for
               raised <- api.secrets(params).failed
               typed  <- api.attempt.secrets(params)
             yield (raised, typed) match
               case (
                     CodebergException(CodebergError.DecodingFailed(rCtx, _, _, _)),
                     Left(CodebergError.DecodingFailed(tCtx, _, _, _))
                   ) =>
                 assertEquals(rCtx.operation, UserActionApi.ListSecretsOperation)
                 assertEquals(tCtx.operation, UserActionApi.ListSecretsOperation)
               case other => fail(s"expected DecodingFailed on both rails for malformed secrets page, got $other")
      _ <- onPipeline(flaky): p =>
             UserActionApi(p).secrets(params).map: page =>
               assertEquals(page.items.map(_.name.value), Vector("DEPLOY_KEY"))
               assertEquals(attemptsOn(flaky), 2)
      _ <- onPipeline(forbidden): p =>
             val api = UserActionApi(p)
             for
               raised <- api.secrets(params).failed
               typed  <- api.attempt.secrets(params)
             yield assertRailsAgree(
               raised,
               typed,
               (UserActionApi.ListSecretsOperation, 403, Some("token lacks scope")),
             )
    yield ()
