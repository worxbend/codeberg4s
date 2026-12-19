package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.codec.Json
import com.worxbend.codeberg4s.issues.LockIssue
import com.worxbend.codeberg4s.issues.wire.{EditDeadlineOptionDto, IssueLockOptionDto}
import com.worxbend.codeberg4s.organizations.wire.{AcceptTeamInviteOptionDto, TeamInviteDto}
import com.worxbend.codeberg4s.organizations.{AcceptTeamInvite, TeamInviteToken}
import com.worxbend.codeberg4s.repositories.actions.wire.{ActionQueries, ActionRunJobDetailsDto}
import com.worxbend.codeberg4s.repositories.actions.{ActionStatus, JobAttempt, JobLogQuery, JobStepNumber}
import com.worxbend.codeberg4s.repositories.gitdata.CommitInclude
import com.worxbend.codeberg4s.repositories.gitdata.wire.GitDataQueries

import munit.FunSuite

import java.time.Instant

/** Unit tests for wire DTOs and query builders added/extended by the Forgejo 17 API sync. */
final class Forgejo17CodecSuite extends FunSuite:

  test("IssueLockOptionDto renders empty object or reason field"):
    assertEquals(IssueLockOptionDto.render(LockIssue.Empty), "{}")
    assertEquals(IssueLockOptionDto.render(LockIssue.withReason("resolved")), """{"reason":"resolved"}""")

  test("EditDeadlineOptionDto renders timestamp or null when clearing"):
    val instant = Instant.parse("2026-12-31T12:00:00Z")
    assertEquals(EditDeadlineOptionDto.render(instant), """{"due_date":"2026-12-31T12:00:00Z"}""")
    assertEquals(EditDeadlineOptionDto.renderOptional(Some(instant)), """{"due_date":"2026-12-31T12:00:00Z"}""")
    assertEquals(EditDeadlineOptionDto.renderOptional(None), """{"due_date":null}""")

  test("ActionRunJobDetailsDto decodes html_url and ordered steps alongside base ActionRunJob fields"):
    val payload =
      """{
        |  "id": 99,
        |  "name": "build",
        |  "run_id": 12,
        |  "status": "success",
        |  "needs": ["lint"],
        |  "runs_on": ["ubuntu-latest"],
        |  "attempt": 2,
        |  "html_url": "https://codeberg.org/org/repo/actions/runs/12/jobs/99",
        |  "steps": [
        |    {"number": 0, "name": "Set up job", "status": "success", "started": "2026-12-01T10:00:00Z", "stopped": "2026-12-01T10:00:05Z"},
        |    {"number": 1, "name": "Test", "status": "failure", "started": "2026-12-01T10:00:05Z", "stopped": null}
        |  ]
        |}""".stripMargin
    val decoded = Json.decode[ActionRunJobDetailsDto](payload).flatMap(_.toDomain)
    val details = decoded.fold(f => fail(s"decode failed: $f"), identity)
    assertEquals(details.job.id.value, 99L)
    assertEquals(details.job.name, Some("build"))
    assertEquals(details.htmlUrl, Some("https://codeberg.org/org/repo/actions/runs/12/jobs/99"))
    assertEquals(details.steps.size, 2)
    assertEquals(details.steps(0).number, 0L)
    assertEquals(details.steps(0).name, Some("Set up job"))
    assertEquals(details.steps(0).status, Some(ActionStatus.Success))
    assertEquals(details.steps(0).startedAt, Some(Instant.parse("2026-12-01T10:00:00Z")))
    assertEquals(details.steps(0).stoppedAt, Some(Instant.parse("2026-12-01T10:00:05Z")))
    assertEquals(details.steps(1).status, Some(ActionStatus.Failure))
    assertEquals(details.steps(1).stoppedAt, None)

  test("ActionRunJobDetailsDto rejects malformed steps array members and missing or negative step numbers"):
    val badMember = Json.decode[ActionRunJobDetailsDto]("""{"id":1,"steps":[42]}""")
    assertEquals(badMember.left.toOption.map(_.path.render), Some("$.steps[0]"))

    val missingNum = Json.decode[ActionRunJobDetailsDto]("""{"id":1,"steps":[{"name":"oops"}]}""").flatMap(_.toDomain)
    assertEquals(missingNum.left.toOption.map(_.path.render), Some("$.steps[0].number"))

    val negNum = Json.decode[ActionRunJobDetailsDto]("""{"id":1,"steps":[{"number":-1}]}""").flatMap(_.toDomain)
    assertEquals(negNum.left.toOption.map(_.path.render), Some("$.steps[0].number"))

  test("ActionQueries.jobLogsQuery emits attempt, step, q, qi, and format in spec order"):
    val attempt = JobAttempt.from(2L).fold(e => fail(e.message), identity)
    val step    = JobStepNumber.from(1).fold(e => fail(e.message), identity)
    val query   = JobLogQuery.Empty.forAttempt(attempt).forStep(step).matching("fail").ignoringCase.asNdjson
    assertEquals(
      ActionQueries.jobLogsQuery(query),
      List("attempt" -> "2", "step" -> "1", "q" -> "fail", "qi" -> "true", "format" -> "ndjson"),
    )
    assertEquals(ActionQueries.jobLogsQuery(JobLogQuery.Empty), Nil)
    assertEquals(ActionQueries.jobLogs(Some(attempt)), List("attempt" -> "2"))

  test("GitDataQueries.compareInclude emits verification and files and drops stat"):
    val include = CommitInclude.Default.withStatIncluded.withoutVerification.withFilesIncluded
    assertEquals(GitDataQueries.compareInclude(include), List("verification" -> "false", "files" -> "true"))
    assertEquals(GitDataQueries.compareInclude(CommitInclude.Default), Nil)

  test("TeamInviteDto decodes string and array expires_at, masks token in toString, and validates nested fields"):
    val secret  = "super-secret-invite-tok"
    val payload =
      s"""{
         |  "id": 7,
         |  "org_id": 10,
         |  "team_id": 20,
         |  "email": "new@example.org",
         |  "token": "$secret",
         |  "is_expired": false,
         |  "created_at": "2026-12-01T00:00:00Z",
         |  "expires_at": ["2026-12-10T00:00:00Z"],
         |  "inviter": {"id": 1, "login": "alice"},
         |  "invited": {"id": 2, "login": "bob"}
         |}""".stripMargin
    val dto     = Json.decode[TeamInviteDto](payload).fold(f => fail(s"decode failed: $f"), identity)
    assert(!dto.toString.contains(secret), s"DTO leaked token: ${dto.toString}")
    assert(dto.toString.contains(TeamInviteToken.Redacted))

    val domain = dto.toDomain.fold(f => fail(s"toDomain failed: $f"), identity)
    assertEquals(domain.id.value, 7L)
    assertEquals(domain.orgId, Some(10L))
    assertEquals(domain.teamId.map(_.value), Some(20L))
    assertEquals(domain.email, Some("new@example.org"))
    assertEquals(domain.token.map(_.reveal), Some(secret))
    assertEquals(domain.isExpired, false)
    assertEquals(domain.createdAt, Some(Instant.parse("2026-12-01T00:00:00Z")))
    assertEquals(domain.expiresAt, Some(Instant.parse("2026-12-10T00:00:00Z")))
    assertEquals(domain.inviter.map(_.login.value), Some("alice"))
    assertEquals(domain.invited.map(_.login.value), Some("bob"))

    val stringExpiry =
      Json
        .decode[TeamInviteDto]("""{"id":8,"expires_at":"2026-12-15T00:00:00Z","is_expired":true}""")
        .flatMap(_.toDomain)
        .fold(f => fail(s"decode failed: $f"), identity)
    assertEquals(stringExpiry.expiresAt, Some(Instant.parse("2026-12-15T00:00:00Z")))
    assertEquals(stringExpiry.isExpired, true)

    val badNested =
      Json.decode[TeamInviteDto]("""{"id":9,"inviter":{"id":1}}""").flatMap(_.toDomain)
    assertEquals(badNested.left.toOption.map(_.path.render), Some("$.inviter.login"))

  test("AcceptTeamInviteOptionDto renders empty object or hide_membership flag"):
    assertEquals(AcceptTeamInviteOptionDto.render(AcceptTeamInvite.Empty), "{}")
    assertEquals(
      AcceptTeamInviteOptionDto.render(AcceptTeamInvite.Empty.hidingMembership),
      """{"hide_membership":true}"""
    )
    assertEquals(
      AcceptTeamInviteOptionDto.render(AcceptTeamInvite.Empty.showingMembership),
      """{"hide_membership":false}""",
    )
