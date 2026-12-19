package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.codec.Json
import com.worxbend.codeberg4s.issues.LockIssue
import com.worxbend.codeberg4s.issues.wire.{EditDeadlineOptionDto, IssueLockOptionDto}
import com.worxbend.codeberg4s.organizations.wire.{AcceptTeamInviteOptionDto, TeamInviteDto}
import com.worxbend.codeberg4s.organizations.{AcceptTeamInvite, TeamInviteToken}
import com.worxbend.codeberg4s.repositories.actions.wire.{ActionQueries, ActionRunJobDetailsDto, ActionRunJobStepDto}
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
    assertEquals(details.steps(0).number.value, 0L)
    assertEquals(JobLogQuery.Empty.forStep(details.steps(0).number).step, Some(details.steps(0).number))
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
    assertEquals(
      missingNum.left.toOption.map(_.message),
      Some("required field 'number' is missing, null, or not of the expected JSON kind"),
    )

    val negNum = Json.decode[ActionRunJobDetailsDto]("""{"id":1,"steps":[{"number":-1}]}""").flatMap(_.toDomain)
    assertEquals(negNum.left.toOption.map(_.path.render), Some("$.steps[0].number"))
    assertEquals(negNum.left.toOption.map(_.message), Some("must not be negative"))

  test("ActionRunJobStepDto decodes directly and rejects missing or negative step numbers"):
    val fullPayload =
      """{"number": 3, "name": "Build", "status": "running", "started": "2026-12-01T10:00:00Z", "stopped": "2026-12-01T10:01:00Z"}"""
    val fullStep    = Json
      .decode[ActionRunJobStepDto](fullPayload)
      .flatMap(_.toDomain)
      .fold(f => fail(s"decode failed: $f"), identity)
    assertEquals(fullStep.number.value, 3L)
    assertEquals(fullStep.name, Some("Build"))
    assertEquals(fullStep.status, Some(ActionStatus.Running))
    assertEquals(fullStep.startedAt, Some(Instant.parse("2026-12-01T10:00:00Z")))
    assertEquals(fullStep.stoppedAt, Some(Instant.parse("2026-12-01T10:01:00Z")))

    val minimalStep = Json
      .decode[ActionRunJobStepDto]("""{"number":0,"name":null,"status":null,"started":"","stopped":null}""")
      .flatMap(_.toDomain)
      .fold(f => fail(s"decode failed: $f"), identity)
    assertEquals(minimalStep.number.value, 0L)
    assertEquals(minimalStep.name, None)
    assertEquals(minimalStep.status, None)
    assertEquals(minimalStep.startedAt, None)
    assertEquals(minimalStep.stoppedAt, None)

    val missing = Json.decode[ActionRunJobStepDto]("""{"name":"no-number"}""").flatMap(_.toDomain)
    assertEquals(missing.left.toOption.map(_.path.render), Some("$.number"))

    val negative = Json.decode[ActionRunJobStepDto]("""{"number":-2}""").flatMap(_.toDomain)
    assertEquals(negative.left.toOption.map(_.path.render), Some("$.number"))
    assertEquals(negative.left.toOption.map(_.message), Some("must not be negative"))

  test("ActionQueries.jobLogsQuery emits attempt, step, q, qi, and format in spec order"):
    val attempt = JobAttempt.from(2L).fold(e => fail(e.message), identity)
    val step    = JobStepNumber.from(1L).fold(e => fail(e.message), identity)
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

    val badInvited =
      Json.decode[TeamInviteDto]("""{"id":9,"invited":{"id":2}}""").flatMap(_.toDomain)
    assertEquals(badInvited.left.toOption.map(_.path.render), Some("$.invited.login"))

  test("TeamInviteDto handles absent is_expired, blank/malformed expires_at, redaction, and id/token validation"):
    val minimalDto = Json
      .decode[TeamInviteDto]("""{"id":11,"org_id":0,"team_id":-3,"expires_at":"   "}""")
      .fold(f => fail(s"decode failed: $f"), identity)
    assertEquals(minimalDto.isExpired, None)
    assertEquals(minimalDto.expiresAt, None)
    assert(!minimalDto.toString.contains(TeamInviteToken.Redacted), minimalDto.toString)
    assert(minimalDto.toString.contains("None"), minimalDto.toString)

    val minimalDomain = minimalDto.toDomain.fold(f => fail(s"toDomain failed: $f"), identity)
    assertEquals(minimalDomain.isExpired, false)
    assertEquals(minimalDomain.orgId, None)
    assertEquals(minimalDomain.teamId, None)
    assertEquals(minimalDomain.token, None)
    assertEquals(minimalDomain.expiresAt, None)

    val zeroTeamNegOrg = Json
      .decode[TeamInviteDto]("""{"id":12,"org_id":-5,"team_id":0,"expires_at":["  ",""]}""")
      .flatMap(_.toDomain)
      .fold(f => fail(s"decode failed: $f"), identity)
    assertEquals(zeroTeamNegOrg.orgId, None)
    assertEquals(zeroTeamNegOrg.teamId, None)
    assertEquals(zeroTeamNegOrg.expiresAt, None)

    val skippedBlankExpiry = Json
      .decode[TeamInviteDto]("""{"id":13,"expires_at":["  ","2026-12-10T00:00:00Z"]}""")
      .flatMap(_.toDomain)
      .fold(f => fail(s"decode failed: $f"), identity)
    assertEquals(skippedBlankExpiry.expiresAt, Some(Instant.parse("2026-12-10T00:00:00Z")))

    val malformedExpiryArray =
      Json.decode[TeamInviteDto]("""{"id":14,"expires_at":["2026-12-10T00:00:00Z",42]}""")
    assertEquals(malformedExpiryArray.left.toOption.map(_.path.render), Some("$.expires_at[1]"))

    val nullExpiryMember =
      Json.decode[TeamInviteDto]("""{"id":14,"expires_at":[null]}""")
    assertEquals(nullExpiryMember.left.toOption.map(_.path.render), Some("$.expires_at[0]"))

    val rejectedToken = Json
      .decode[TeamInviteDto]("""{"id":15,"token":"secret-bad-token\u0007value"}""")
      .flatMap(_.toDomain)
    rejectedToken match
      case Left(failure) =>
        assertEquals(failure.path.render, "$.token")
        assert(!failure.message.contains("secret-bad-token"), failure.message)
      case Right(value)  => fail(s"expected failure for control-char token, got $value")

    val missingId = Json.decode[TeamInviteDto]("""{"email":"a@b.org"}""").flatMap(_.toDomain)
    assertEquals(missingId.left.toOption.map(_.path.render), Some("$.id"))

    Vector(0L, -1L).foreach: badId =>
      val failed = Json.decode[TeamInviteDto](s"""{"id":$badId}""").flatMap(_.toDomain)
      assertEquals(failed.left.toOption.map(_.path.render), Some("$.id"))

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
