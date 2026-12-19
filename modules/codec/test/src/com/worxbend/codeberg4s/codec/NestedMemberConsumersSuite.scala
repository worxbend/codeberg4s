package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.issues.wire.{IssueDto, TimelineCommentDto}
import com.worxbend.codeberg4s.miscellaneous.wire.{NodeInfoDto, ServerUiSettingsDto}
import com.worxbend.codeberg4s.organizations.wire.TeamInviteDto
import com.worxbend.codeberg4s.quota.wire.{QuotaGroupDto, QuotaInfoDto, QuotaRuleDto}
import com.worxbend.codeberg4s.repositories.access.wire.{
  BranchProtectionDto,
  BranchProtectionWire,
  TagProtectionDto,
  TagProtectionWire
}
import com.worxbend.codeberg4s.repositories.actions.wire.{
  ActionRunJobDetailsDto,
  ActionRunJobDto,
  ActionRunnerDto,
  DispatchedWorkflowRunDto,
  WorkflowRunsEnvelopeDto
}
import com.worxbend.codeberg4s.repositories.admin.wire.FilesResponseDto
import com.worxbend.codeberg4s.repositories.gitdata.wire.{CombinedStatusDto, CompareDto, NoteDto}
import com.worxbend.codeberg4s.repositories.hooks.wire.{
  IssueConfigDto,
  IssueFormFieldDto,
  IssueTemplateDto,
  WebhookDto,
  WikiCommitListDto
}
import com.worxbend.codeberg4s.repositories.wire.{BranchDto, PayloadCommitDto}
import com.worxbend.codeberg4s.users.social.wire.{AccessTokenDto, GpgKeyDto}
import com.worxbend.codeberg4s.users.wire.UserDto
import com.worxbend.codeberg4s.wire.SearchEnvelopeDto

import munit.FunSuite

/** Remaining consumed object arrays and recursive/embedded seams not covered by the initial RED suite. */
final class NestedMemberConsumersSuite extends FunSuite:

  private def path[A: JsonDecoder](body: String): Option[String] =
    val decoded: Either[DecodeFailure, A] = Json.decode[A](body)
    decoded.swap.toOption.map(_.path.render)

  test("quota groups reject malformed members"):
    assertEquals(path[QuotaInfoDto]("""{"groups":[{},null]}"""), Some("$.groups[1]"))

  test("quota groups validate their embedded rule array"):
    assertEquals(path[QuotaInfoDto]("""{"groups":[{}, {"rules":[{},7]}]}"""), Some("$.groups[1].rules[1]"))

  test("a standalone quota group uses the same validation"):
    assertEquals(path[QuotaGroupDto]("""{"rules":[{},[]]}"""), Some("$.rules[1]"))

  test("GPG emails reject malformed members"):
    assertEquals(path[GpgKeyDto]("""{"emails":[{},null]}"""), Some("$.emails[1]"))

  test("recursive GPG subkeys retain all original indexes"):
    val body = """{"subkeys":[{}, {"subkeys":[{}, {"emails":[{},7]}]}]}"""
    assertEquals(path[GpgKeyDto](body), Some("$.subkeys[1].subkeys[1].emails[1]"))

  test("token repository metadata rejects malformed members"):
    assertEquals(path[AccessTokenDto]("""{"repositories":[{},[]]}"""), Some("$.repositories[1]"))

  test("combined status rejects malformed members"):
    assertEquals(path[CombinedStatusDto]("""{"statuses":[{},7]}"""), Some("$.statuses[1]"))

  test("a note validates its embedded commit"):
    assertEquals(path[NoteDto]("""{"commit":{"files":[{},null]}}"""), Some("$.commit.files[1]"))

  test("issue configuration contact links reject malformed members"):
    assertEquals(path[IssueConfigDto]("""{"contact_links":[{},null]}"""), Some("$.contact_links[1]"))

  test("issue form fields reject malformed members"):
    assertEquals(path[IssueTemplateDto]("""{"body":[{},null]}"""), Some("$.body[1]"))

  test("wiki commit listings reject malformed members"):
    assertEquals(path[WikiCommitListDto]("""{"commits":[{},null]}"""), Some("$.commits[1]"))

  test("generic search envelopes retain the original index of a checked DTO child failure"):
    val body = """{"data":[{}, {"labels":[{},null]}]}"""
    assertEquals(path[SearchEnvelopeDto[IssueDto]](body), Some("$.data[1].labels[1]"))

  test("generic workflow envelopes retain the original index of a checked DTO child failure"):
    val body = """{"workflow_runs":[{}, {"labels":[{},null]}]}"""
    assertEquals(path[WorkflowRunsEnvelopeDto[IssueDto]](body), Some("$.workflow_runs[1].labels[1]"))

  test("mapped checked decoders retain contextual member indexes"):
    val element = JsonDecoder[IssueDto].map(_.labels.size)
    val parsed  = Json.parse("""[{}, {"labels":[{},null]}]""").fold(problem => fail(problem.message), identity)
    assertEquals(JsonDecoder.arrayOf(element).decode(parsed).swap.toOption.map(_.path.render), Some("$[1].labels[1]"))

  test("schema-known names in unrelated DTO extension data are not globally validated"):
    assert(Json.decode[UserDto]("""{"id":1,"login":"ada","labels":[null],"groups":[7]}""").isRight)

  test("unknown array fields inside a checked DTO remain untouched"):
    assert(Json.decode[QuotaInfoDto]("""{"groups":[{"extension":{"rules":[null]}}],"labels":[null]}""").isRight)

  test("recursive whole wrong-kind GPG containers retain optional-container leniency"):
    assert(Json.decode[GpgKeyDto]("""{"emails":7,"subkeys":[{"emails":{},"subkeys":"unknown"}]}""").isRight)

  Vector(
    BranchProtectionWire.PushWhitelistUsernames,
    BranchProtectionWire.PushWhitelistTeams,
    BranchProtectionWire.MergeWhitelistUsernames,
    BranchProtectionWire.MergeWhitelistTeams,
    BranchProtectionWire.StatusCheckContexts,
    BranchProtectionWire.ApprovalsWhitelistUsernames,
    BranchProtectionWire.ApprovalsWhitelistTeams,
  ).foreach: field =>
    test(s"branch protection $field rejects malformed string elements and retains container leniency"):
      stringArrayContract[BranchProtectionDto](field)

  test("branch protection listings retain outer index on malformed string element"):
    assertEquals(
      path[Vector[BranchProtectionDto]]("""[{},{"status_check_contexts":["ci",null]}]"""),
      Some("$[1].status_check_contexts[1]"),
    )

  Vector(
    TagProtectionWire.WhitelistUsernames,
    TagProtectionWire.WhitelistTeams,
  ).foreach: field =>
    test(s"tag protection $field rejects malformed string elements and retains container leniency"):
      stringArrayContract[TagProtectionDto](field)

  test("tag protection listings retain outer index on malformed string element"):
    assertEquals(
      path[Vector[TagProtectionDto]]("""[{},{"whitelist_teams":["ops",7]}]"""),
      Some("$[1].whitelist_teams[1]"),
    )

  test("webhook events reject malformed string elements and retain container leniency"):
    stringArrayContract[WebhookDto]("events")
    assertEquals(path[Vector[WebhookDto]]("""[{},{"events":["push",null]}]"""), Some("$[1].events[1]"))

  test("issue form field visible rejects malformed string elements and retains container leniency"):
    stringArrayContract[IssueFormFieldDto]("visible")

  test("issue template validates labels and nested form field visible arrays while keeping container leniency"):
    stringArrayContract[IssueTemplateDto]("labels")
    assertEquals(
      path[IssueTemplateDto]("""{"body":[{},{"visible":["issue",7]}]}"""),
      Some("$.body[1].visible[1]"),
    )
    assert(Json.decode[IssueTemplateDto]("""{"labels":{},"body":[{"visible":"wrong"}]}""").isRight)

  test("quota rule subjects and nested quota group/info paths validate string elements cleanly"):
    stringArrayContract[QuotaRuleDto]("subjects")
    assertEquals(path[QuotaGroupDto]("""{"rules":[{},{"subjects":["a",null]}]}"""), Some("$.rules[1].subjects[1]"))
    assertEquals(
      path[QuotaInfoDto]("""{"groups":[{},{"rules":[{},{"subjects":["a",7]}]}]}"""),
      Some("$.groups[1].rules[1].subjects[1]"),
    )
    assert(Json.decode[QuotaInfoDto]("""{"groups":[{"rules":[{"subjects":{}}]}]}""").isRight)

  Vector("added", "removed", "modified").foreach: field =>
    test(s"payload commit $field rejects malformed string elements and retains container leniency"):
      stringArrayContract[PayloadCommitDto](field)

  test("branch validates status_check_contexts and nested commit arrays while keeping container leniency"):
    stringArrayContract[BranchDto]("status_check_contexts")
    assertEquals(path[BranchDto]("""{"commit":{"added":["a",7]}}"""), Some("$.commit.added[1]"))
    assertEquals(
      path[Vector[BranchDto]]("""[{},{"commit":{"modified":["a",null]}}]"""),
      Some("$[1].commit.modified[1]"),
    )
    assert(Json.decode[BranchDto]("""{"commit":"wrong","status_check_contexts":7}""").isRight)
    assert(Json.decode[BranchDto]("""{"commit":{"added":{},"removed":7,"modified":"wrong"}}""").isRight)

  test("action runner labels reject malformed string elements and retain container leniency"):
    stringArrayContract[ActionRunnerDto]("labels")
    assertEquals(path[Vector[ActionRunnerDto]]("""[{},{"labels":["linux",null]}]"""), Some("$[1].labels[1]"))

  Vector("needs", "runs_on").foreach: field =>
    test(s"action run job $field rejects malformed string elements and retains container leniency"):
      stringArrayContract[ActionRunJobDto](field)

  test("action run job listings retain outer index on malformed string element"):
    assertEquals(
      path[Vector[ActionRunJobDto]]("""[{},{"runs_on":["ubuntu",7]}]"""),
      Some("$[1].runs_on[1]"),
    )

  Vector("needs", "runs_on").foreach: field =>
    test(s"action run job details $field rejects malformed string elements and retains container leniency"):
      stringArrayContract[ActionRunJobDetailsDto](field)

  test("action run job details steps reject malformed members and retain container leniency and outer indexes"):
    Vector("null", "7", "[]", "\"bad\"").foreach: bad =>
      assertEquals(path[ActionRunJobDetailsDto](s"""{"steps":[{},$bad]}"""), Some("$.steps[1]"))
    Vector("[]", "null", "\"wrong-kind\"", "{}", "7").foreach: container =>
      assert(Json.decode[ActionRunJobDetailsDto](s"""{"steps":$container}""").isRight)
    assert(Json.decode[ActionRunJobDetailsDto]("{}").isRight)
    assertEquals(
      path[Vector[ActionRunJobDetailsDto]]("""[{},{"steps":[{},null]}]"""),
      Some("$[1].steps[1]"),
    )

  test("team invite expires_at rejects malformed array members and retains container leniency and outer indexes"):
    stringArrayContract[TeamInviteDto]("expires_at")
    assertEquals(
      path[Vector[TeamInviteDto]]("""[{},{"expires_at":["2026-12-10T00:00:00Z",7]}]"""),
      Some("$[1].expires_at[1]"),
    )

  test("dispatched workflow run jobs reject malformed string elements and retain container leniency"):
    stringArrayContract[DispatchedWorkflowRunDto]("jobs")

  Vector("allowed_reactions", "custom_emojis").foreach: field =>
    test(s"server UI settings $field rejects malformed string elements and retains container leniency"):
      stringArrayContract[ServerUiSettingsDto](field)

  test("timeline comments validate embedded ref_issue and dependent_issue members"):
    assertEquals(path[TimelineCommentDto]("""{"ref_issue":{"labels":[{},null]}}"""), Some("$.ref_issue.labels[1]"))
    assertEquals(
      path[TimelineCommentDto]("""{"dependent_issue":{"assignees":[{},7]}}"""),
      Some("$.dependent_issue.assignees[1]"),
    )

  test("multi-step validateMembers reuse the shared RightUnit singleton on valid objects"):
    val shared = NestedMembers.strings(JsonFields.Empty, JsonPath.Root, "absent")
    assert(ActionRunJobDetailsDto.validateMembers(JsonFields.Empty, JsonPath.Root) eq shared)
    assert(BranchDto.validateMembers(JsonFields.Empty, JsonPath.Root) eq shared)
    assert(CompareDto.validateMembers(JsonFields.Empty, JsonPath.Root) eq shared)
    assert(FilesResponseDto.validateMembers(JsonFields.Empty, JsonPath.Root) eq shared)
    assert(IssueTemplateDto.validateMembers(JsonFields.Empty, JsonPath.Root) eq shared)
    assert(NodeInfoDto.validateMembers(JsonFields.Empty, JsonPath.Root) eq shared)
    assert(TimelineCommentDto.validateMembers(JsonFields.Empty, JsonPath.Root) eq shared)
    assert(AccessTokenDto.validateMembers(JsonFields.Empty, JsonPath.Root) eq shared)
    assert(GpgKeyDto.validateMembers(JsonFields.Empty, JsonPath.Root) eq shared)
    assert(ServerUiSettingsDto.validateMembers(JsonFields.Empty, JsonPath.Root) eq shared)

  private def stringArrayContract[A: JsonDecoder](field: String): Unit =
    Vector("null", "7", "[]", "{}").foreach: bad =>
      assertEquals(path[A](s"""{"$field":["ok",$bad]}"""), Some(s"$$.$field[1]"))
    Vector("[]", "null", "\"wrong-kind\"", "{}", "7").foreach: container =>
      assert(Json.decode[A](s"""{"$field":$container}""").isRight)
    assert(Json.decode[A]("{}").isRight)

  test("NestedMembers.objectArrays and stringArrays check fields in order and short-circuit on failure"):
    val validFields = JsonFields(Vector(
      "objs1" -> JsonValue.Arr(JsonValue.Obj("a" -> JsonValue.Int64(1L))),
      "objs2" -> JsonValue.Arr(Vector.empty),
      "strs1" -> JsonValue.Arr(JsonValue.Str("ok"), JsonValue.Str("also")),
      "strs2" -> JsonValue.Null,
    ))
    assertEquals(NestedMembers.objectArrays(validFields, JsonPath.Root, "objs1", "objs2", "absent"), Right(()))
    assertEquals(NestedMembers.stringArrays(validFields, JsonPath.Root, "strs1", "strs2", "absent"), Right(()))

    val mixedObjs = JsonFields(Vector(
      "first"  -> JsonValue.Arr(JsonValue.Obj(Vector.empty)),
      "second" -> JsonValue.Arr(JsonValue.Obj(Vector.empty), JsonValue.Str("bad")),
      "third"  -> JsonValue.Arr(JsonValue.Null),
    ))
    assertEquals(
      NestedMembers.objectArrays(mixedObjs, JsonPath.Root, "first", "second", "third").swap.toOption.map(_.path.render),
      Some("$.second[1]"),
    )

    val mixedStrs = JsonFields(Vector(
      "first"  -> JsonValue.Arr(JsonValue.Str("ok")),
      "second" -> JsonValue.Arr(JsonValue.Str("ok"), JsonValue.Int64(7L)),
      "third"  -> JsonValue.Arr(JsonValue.Null),
    ))
    assertEquals(
      NestedMembers.stringArrays(mixedStrs, JsonPath.Root, "first", "second", "third").swap.toOption.map(_.path.render),
      Some("$.second[1]"),
    )
