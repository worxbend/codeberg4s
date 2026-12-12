package com.worxbend.codeberg4s.repositories.hooks

import munit.FunSuite

/** The four half-open enumerations of this group, and the property that makes them safe: nothing is ever lost.
  *
  * Each one recognises a documented vocabulary and carries anything else through in an `Other` case, so parsing a wire
  * value and rendering it again is the identity. That is what lets a hook subscribed to an event a later Forgejo
  * release adds still round-trip through this library — and it is the reason none of these parsers answers `None`.
  */
final class HookEnumSuite extends FunSuite:

  private val EventSpellings: Vector[String] = Vector(
    "create",
    "delete",
    "fork",
    "push",
    "issues",
    "issue_assign",
    "issue_label",
    "issue_milestone",
    "issue_comment",
    "pull_request",
    "pull_request_assign",
    "pull_request_label",
    "pull_request_milestone",
    "pull_request_comment",
    "pull_request_review_approved",
    "pull_request_review_rejected",
    "pull_request_review_comment",
    "pull_request_review_request",
    "pull_request_sync",
    "wiki",
    "repository",
    "release",
    "package",
    "status",
  )

  /** The eleven values `CreateHookOption.type` enumerates in `spec/swagger.v1.json`, verbatim. */
  private val TypeSpellings: Vector[String] = Vector(
    "forgejo",
    "dingtalk",
    "discord",
    "gitea",
    "gogs",
    "msteams",
    "slack",
    "telegram",
    "feishu",
    "wechatwork",
    "packagist",
  )

  /** The eleven named hook type spellings in enum declaration order. */
  private val TypeDeclarationSpellings: Vector[String] = Vector(
    "forgejo",
    "gitea",
    "gogs",
    "slack",
    "discord",
    "dingtalk",
    "msteams",
    "telegram",
    "feishu",
    "wechatwork",
    "packagist",
  )

  test("every documented event spelling parses to a named case and renders back unchanged"):
    EventSpellings.foreach: spelling =>
      val parsed = HookEvent.parse(spelling)

      assertEquals(parsed.wireValue, spelling)
      assert(!isOtherEvent(parsed), s"$spelling should have a named case")

  test("every named event case renders one of the documented spellings, and they line up one for one"):
    assertEquals(HookEnumSuite.NamedEvents.map(_.wireValue), EventSpellings)

  test("HookEvent WireValues aligns with named event ordinals and Other sits after them"):
    assertEquals(HookEvent.WireValues.length, HookEnumSuite.NamedEvents.length)
    assertEquals(HookEvent.Other("custom").ordinal, HookEvent.WireValues.length)
    HookEnumSuite.NamedEvents.zipWithIndex.foreach: (event, index) =>
      assertEquals(event.ordinal, index)
      assertEquals(event.wireValue, EventSpellings(index))
      assertEquals(HookEvent.parse(event.wireValue), event)

  test("an event name this library does not know survives as Other, rather than being dropped"):
    assertEquals(HookEvent.parse("action_run_failure"), HookEvent.Other("action_run_failure"))
    assertEquals(HookEvent.parse("action_run_failure").wireValue, "action_run_failure")

  test("event parsing trims and matches case-insensitively for the named cases"):
    assertEquals(HookEvent.parse("  PUSH  "), HookEvent.Push)

  test("an unknown event keeps the instance's own spelling, trimmed, so re-submitting it cannot rewrite it"):
    assertEquals(HookEvent.parse(" Weird_Thing "), HookEvent.Other("Weird_Thing"))
    assertEquals(HookEvent.parse(" Weird_Thing ").wireValue, "Weird_Thing")

  test("a blank event is Other of the empty string, as NotificationSubjectType does"):
    assertEquals(HookEvent.parse("   "), HookEvent.Other(""))

  test("every spec-enumerated hook type parses to a named case and renders back unchanged"):
    TypeSpellings.foreach: spelling =>
      val parsed = HookType.parse(spelling)

      assertEquals(parsed.wireValue, spelling)
      assert(!isOtherType(parsed), s"$spelling should have a named case")

  test("every named hook type case is one the spec enumerates, and they line up one for one"):
    assertEquals(HookEnumSuite.NamedTypes.map(_.wireValue).sorted, TypeSpellings.sorted)

  test("HookType WireValues aligns with named hook type ordinals and Other sits after them"):
    assertEquals(HookType.WireValues.length, HookEnumSuite.NamedTypes.length)
    assertEquals(HookType.Other("custom").ordinal, HookType.WireValues.length)
    assertEquals(HookEnumSuite.NamedTypes.map(_.wireValue), TypeDeclarationSpellings)
    HookEnumSuite.NamedTypes.zipWithIndex.foreach: (hookType, index) =>
      assertEquals(hookType.ordinal, index)
      assertEquals(hookType.wireValue, TypeDeclarationSpellings(index))
      assertEquals(HookType.parse(hookType.wireValue), hookType)

  test("a hook type outside the spec's enum survives as Other, because a response is not constrained by it"):
    assertEquals(HookType.parse("matrix"), HookType.Other("matrix"))
    assertEquals(HookType.parse("matrix").wireValue, "matrix")

  test("an unknown hook type keeps its own case and loses only its padding, so wireValue round-trips"):
    assertEquals(HookType.parse("  Matrix "), HookType.Other("Matrix"))
    assertEquals(HookType.parse("  Matrix ").wireValue, "Matrix")
    assertEquals(HookType.parse(""), HookType.Other(""))

  test("a named hook type is still matched case-insensitively"):
    assertEquals(HookType.parse(" SLACK "), HookType.Slack)

  test("a non-ASCII lookalike of a known event or hook type survives as Other, not as the ASCII case"):
    assertEquals(HookEvent.parse("pac\u212Aage"), HookEvent.Other("pac\u212Aage"))
    assertEquals(HookType.parse("slac\u212A"), HookType.Other("slac\u212A"))

  test("a content type parses to its named case and renders back unchanged"):
    assertEquals(HookContentType.parse("json"), HookContentType.Json)
    assertEquals(HookContentType.parse("FORM").wireValue, "form")

  test("an unknown content type survives as Other"):
    assertEquals(HookContentType.parse("protobuf"), HookContentType.Other("protobuf"))

  test("an unknown content type renders back the spelling it arrived with, so an edit cannot rewrite it"):
    assertEquals(HookContentType.parse("protobuf").wireValue, "protobuf")
    assertEquals(HookContentType.Other("application/cbor").wireValue, "application/cbor")
    assertEquals(HookContentType.parse(" Application/CBOR ").wireValue, "Application/CBOR")
    assertEquals(HookContentType.parse(" "), HookContentType.Other(""))

  test("every documented issue form field type parses and renders back unchanged"):
    Vector(
      "markdown"   -> IssueFormFieldType.Markdown,
      "textarea"   -> IssueFormFieldType.Textarea,
      "input"      -> IssueFormFieldType.Input,
      "dropdown"   -> IssueFormFieldType.Dropdown,
      "checkboxes" -> IssueFormFieldType.Checkboxes,
    ).foreach: (spelling, expected) =>
      assertEquals(IssueFormFieldType.parse(spelling), expected)
      assertEquals(expected.wireValue, spelling)

  test("an unknown issue form field type survives as Other"):
    assertEquals(IssueFormFieldType.parse("slider"), IssueFormFieldType.Other("slider"))

  test("an unknown issue form field type renders back the spelling it arrived with"):
    assertEquals(IssueFormFieldType.parse("slider").wireValue, "slider")
    assertEquals(IssueFormFieldType.Other("matrix").wireValue, "matrix")
    assertEquals(IssueFormFieldType.parse(" Slider "), IssueFormFieldType.Other("Slider"))
    assertEquals(IssueFormFieldType.parse(""), IssueFormFieldType.Other(""))

  private def isOtherEvent(event: HookEvent): Boolean =
    event match
      case HookEvent.Other(_) => true
      case _                  => false

  private def isOtherType(hookType: HookType): Boolean =
    hookType match
      case HookType.Other(_) => true
      case _                 => false

/** The named cases of the two half-open enums, written out.
  *
  * `HookEvent` and `HookType` both carry a parameterised `Other` case, so Scala generates no `values` for either and
  * the list has to be stated. That is a cost of the shape rather than an oversight: what the list buys is that a case
  * added without a wire spelling, or with one the spec does not name, fails this suite.
  */
object HookEnumSuite:

  private val NamedEvents: Vector[HookEvent] = Vector(
    HookEvent.Create,
    HookEvent.Delete,
    HookEvent.Fork,
    HookEvent.Push,
    HookEvent.Issues,
    HookEvent.IssueAssign,
    HookEvent.IssueLabel,
    HookEvent.IssueMilestone,
    HookEvent.IssueComment,
    HookEvent.PullRequest,
    HookEvent.PullRequestAssign,
    HookEvent.PullRequestLabel,
    HookEvent.PullRequestMilestone,
    HookEvent.PullRequestComment,
    HookEvent.PullRequestReviewApproved,
    HookEvent.PullRequestReviewRejected,
    HookEvent.PullRequestReviewComment,
    HookEvent.PullRequestReviewRequest,
    HookEvent.PullRequestSync,
    HookEvent.Wiki,
    HookEvent.Repository,
    HookEvent.Release,
    HookEvent.Package,
    HookEvent.Status,
  )

  private val NamedTypes: Vector[HookType] = Vector(
    HookType.Forgejo,
    HookType.Gitea,
    HookType.Gogs,
    HookType.Slack,
    HookType.Discord,
    HookType.Dingtalk,
    HookType.MsTeams,
    HookType.Telegram,
    HookType.Feishu,
    HookType.WeChatWork,
    HookType.Packagist,
  )
