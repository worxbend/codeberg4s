package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.issues.LockIssue
import com.worxbend.codeberg4s.organizations.{AcceptTeamInvite, TeamInviteId, TeamInviteToken}
import com.worxbend.codeberg4s.repositories.actions.{JobAttempt, JobLogFormat, JobLogQuery, JobStepNumber}
import com.worxbend.codeberg4s.repositories.admin.MigrationService

import munit.FunSuite

/** Unit tests for domain types introduced or extended by the Forgejo 17 API sync. */
final class Forgejo17DomainSuite extends FunSuite:

  test("MigrationService includes BitbucketDc with wire spelling bitbucketdc"):
    assertEquals(MigrationService.BitbucketDc.wireValue, "bitbucketdc")
    assertEquals(MigrationService.parse("bitbucketdc"), Some(MigrationService.BitbucketDc))
    assertEquals(MigrationService.parse(" BITBUCKETDC "), Some(MigrationService.BitbucketDc))

  test("LockIssue builders set and clear reason"):
    assertEquals(LockIssue.Empty.reason, None)
    assertEquals(LockIssue.withReason("off-topic").reason, Some("off-topic"))
    assertEquals(LockIssue.Empty.withReason("spam").reason, Some("spam"))
    assertEquals(LockIssue.withReason("resolved").withoutReason, LockIssue.Empty)

  test("JobStepNumber accepts zero and positive indices and rejects negatives"):
    assertEquals(JobStepNumber.from(0).map(_.value), Right(0))
    assertEquals(JobStepNumber.from(7).map(_.value), Right(7))
    assertEquals(JobStepNumber.from(-1), Left(ValidationError("jobStepNumber", "must not be negative")))

  test("JobLogFormat round-trips both wire spellings and rejects unknown values"):
    assertEquals(JobLogFormat.Text.wireValue, "text")
    assertEquals(JobLogFormat.Ndjson.wireValue, "ndjson")
    assertEquals(JobLogFormat.parse("text"), Some(JobLogFormat.Text))
    assertEquals(JobLogFormat.parse(" NDJSON "), Some(JobLogFormat.Ndjson))
    assertEquals(JobLogFormat.parse("xml"), None)

  test("JobLogQuery builders set all optional fields cleanly"):
    val attempt = JobAttempt.from(2L).fold(e => fail(e.message), identity)
    val step    = JobStepNumber.from(3).fold(e => fail(e.message), identity)
    val built   = JobLogQuery.Empty
      .forAttempt(attempt)
      .forStep(step)
      .matching("ERROR")
      .ignoringCase
      .asNdjson
    assertEquals(built.attempt, Some(attempt))
    assertEquals(built.step, Some(step))
    assertEquals(built.query, Some("ERROR"))
    assertEquals(built.caseInsensitive, Some(true))
    assertEquals(built.format, Some(JobLogFormat.Ndjson))
    assertEquals(built.asText.format, Some(JobLogFormat.Text))
    assertEquals(JobLogQuery.forAttempt(Some(attempt)), JobLogQuery.Empty.forAttempt(attempt))

  test("TeamInviteId accepts positive ids and rejects zero or negative ids"):
    assertEquals(TeamInviteId.from(42L).map(_.value), Right(42L))
    assert(TeamInviteId.from(0L).isLeft)
    assert(TeamInviteId.from(-5L).isLeft)

  test("TeamInviteToken trims, validates, masks toString, and supports structural equality"):
    val raw    = "invite-secret-token-xyz"
    val first  = TeamInviteToken.from(s"  $raw  ").fold(e => fail(e.message), identity)
    val second = TeamInviteToken.from(raw).fold(e => fail(e.message), identity)
    val other  = TeamInviteToken.from("different-token").fold(e => fail(e.message), identity)

    assertEquals(first.reveal, raw)
    assertEquals(first.redacted, TeamInviteToken.Redacted)
    assertEquals(first.toString, TeamInviteToken.Redacted)
    assert(!first.toString.contains(raw))
    assertEquals(first, second)
    assertEquals(first.hashCode(), second.hashCode())
    assertNotEquals(first, other)
    assert(!first.equals("not-a-token"))
    assert(TeamInviteToken.from("   ").isLeft)
    assert(TeamInviteToken.from("\u0000bad").isLeft)

  test("AcceptTeamInvite builders toggle hideMembership"):
    assertEquals(AcceptTeamInvite.Empty.hideMembership, None)
    assertEquals(AcceptTeamInvite.Empty.hidingMembership.hideMembership, Some(true))
    assertEquals(AcceptTeamInvite.Empty.showingMembership.hideMembership, Some(false))
    assertEquals(AcceptTeamInvite.Empty.withHideMembership(true), AcceptTeamInvite.Empty.hidingMembership)
