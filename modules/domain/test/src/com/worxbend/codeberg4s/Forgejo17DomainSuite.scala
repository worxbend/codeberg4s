package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.issues.LockIssue
import com.worxbend.codeberg4s.organizations.{AcceptTeamInvite, TeamInvite, TeamInviteId, TeamInviteToken}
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
    assertEquals(JobStepNumber.from(0L).map(_.value), Right(0L))
    assertEquals(JobStepNumber.from(7L).map(_.value), Right(7L))
    assertEquals(JobStepNumber.from(-1L), Left(ValidationError("jobStepNumber", "must not be negative")))

  test("JobLogFormat round-trips both wire spellings and rejects unknown values"):
    assertEquals(JobLogFormat.Text.wireValue, "text")
    assertEquals(JobLogFormat.Ndjson.wireValue, "ndjson")
    assertEquals(JobLogFormat.parse("text"), Some(JobLogFormat.Text))
    assertEquals(JobLogFormat.parse(" NDJSON "), Some(JobLogFormat.Ndjson))
    assertEquals(JobLogFormat.parse("xml"), None)

  test("JobLogQuery builders set all optional fields cleanly"):
    val attempt = JobAttempt.from(2L).fold(e => fail(e.message), identity)
    val step    = JobStepNumber.from(3L).fold(e => fail(e.message), identity)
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
    assertEquals(built.matchingCase.caseInsensitive, Some(false))
    assertEquals(JobLogQuery.Empty.matchingCase.caseInsensitive, Some(false))
    assertEquals(built.format, Some(JobLogFormat.Ndjson))
    assertEquals(built.asText.format, Some(JobLogFormat.Text))
    assertEquals(JobLogQuery.forAttempt(Some(attempt)), JobLogQuery.Empty.forAttempt(attempt))

  test("TeamInviteId accepts positive ids and rejects zero or negative ids"):
    assertEquals(TeamInviteId.from(42L).map(_.value), Right(42L))
    assertEquals(TeamInviteId.from(0L), Left(ValidationError("teamInviteId", "must be at least 1")))
    assertEquals(TeamInviteId.from(-5L), Left(ValidationError("teamInviteId", "must be at least 1")))

  test("TeamInviteToken trims, validates, masks toString, and supports structural equality"):
    val raw      = "invite-secret-token-xyz"
    val inviteId = TeamInviteId.from(7L).fold(e => fail(e.message), identity)
    val first    = TeamInviteToken.from(s"  $raw  ").fold(e => fail(e.message), identity)
    val second   = TeamInviteToken.from(raw).fold(e => fail(e.message), identity)
    val other    = TeamInviteToken.from("different-token").fold(e => fail(e.message), identity)
    val invite   = TeamInvite(
      id        = inviteId,
      orgId     = Some(10L),
      teamId    = None,
      inviter   = None,
      invited   = None,
      email     = Some("invitee@example.org"),
      token     = Some(first),
      isExpired = false,
      createdAt = None,
      expiresAt = None,
    )

    assertEquals(first.reveal, raw)
    assertEquals(first.redacted, TeamInviteToken.Redacted)
    assertEquals(first.toString, TeamInviteToken.Redacted)
    assert(!first.toString.contains(raw))
    assert(!invite.toString.contains(raw))
    assert(invite.toString.contains(TeamInviteToken.Redacted))
    assertEquals(first, second)
    assertEquals(first.hashCode(), second.hashCode())
    assertNotEquals(first.hashCode(), raw.hashCode)
    assertNotEquals(first, other)
    assert(!first.equals("not-a-token"))

  test("TeamInviteToken rejects blank values and edge or interior control characters without echoing input"):
    val raw      = "invite-secret-token-xyz"
    val rejected = List(
      "   ",
      s"\u0000$raw",
      s"$raw\rinjected",
      s"$raw\ninjected",
      s"$raw\tinjected",
      s"$raw\finjected",
      s"$raw\u000binjected",
    )
    rejected.foreach: candidate =>
      TeamInviteToken.from(candidate) match
        case Left(error) =>
          assertEquals(error.field, "teamInviteToken")
          assert(!error.message.contains(raw), s"error echoed token: ${error.message}")
        case Right(_)    => fail("expected TeamInviteToken.from to reject invalid token")

  test("TeamInviteToken rejects Unicode whitespace and space separators without echoing input"):
    Vector("\u2003", "\u3000", "\u00a0", "\u2007", "\u202f", " \u2003\u3000\u00a0\u2007\u202f\n ").foreach: blank =>
      assertEquals(TeamInviteToken.from(blank), Left(ValidationError("teamInviteToken", "must not be blank")))

  test("AcceptTeamInvite builders toggle hideMembership"):
    assertEquals(AcceptTeamInvite.Empty.hideMembership, None)
    assertEquals(AcceptTeamInvite.Empty.hidingMembership.hideMembership, Some(true))
    assertEquals(AcceptTeamInvite.Empty.showingMembership.hideMembership, Some(false))
    assertEquals(AcceptTeamInvite.Empty.withHideMembership(true), AcceptTeamInvite.Empty.hidingMembership)
