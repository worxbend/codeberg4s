package com.worxbend.codeberg4s.issues

import com.worxbend.codeberg4s.ValidationError

import munit.FunSuite

import java.time.Instant

/** The four command types: what their smart constructors reject, and what their builders leave alone. */
final class IssueCommandSuite extends FunSuite:

  private val Friday: Instant = Instant.parse("2026-08-07T17:00:00Z")

  private val Bug: LabelId = orFail(LabelId.from(102L))

  private val Release: MilestoneId = orFail(MilestoneId.from(3109L))

  test("an issue command starts from a title and nothing else"):
    val command = orFail(CreateIssue.of("the build is red"))

    assertEquals(command.title, "the build is red")
    assertEquals(command.body, None)
    assertEquals(command.assignees, Vector.empty[String])
    assertEquals(command.labels, Vector.empty[LabelId])
    assertEquals(command.milestone, None)
    assertEquals(command.dueDate, None)
    assertEquals(command.ref, None)
    assertEquals(command.closed, false)

  test("a title is trimmed"):
    assertEquals(CreateIssue.of("  the build is red  ").map(_.title), Right("the build is red"))

  test("a blank title is rejected here rather than costing a round trip"):
    assertEquals(CreateIssue.of("   ").left.map(_.field), Left("title"))

  test("a control character at either edge of the title is rejected rather than trimmed away"):
    assertEquals(
      CreateIssue.of("\u0000title").left.map(error => (error.field, error.message)),
      Left(("title", "must not contain a control character"))
    )
    assertEquals(
      CreateIssue.of("title\u0001").left.map(error => (error.field, error.message)),
      Left(("title", "must not contain a control character"))
    )
    assertEquals(CreateIssue.of("  title\n").map(_.title), Right("title"))

  test("create builders each set one field and compose"):
    val command = orFail(CreateIssue.of("t")).withBody("b").labelled(Vector(Bug)).inMilestone(Release).dueBy(Friday)

    assertEquals(command.body, Some("b"))
    assertEquals(command.labels, Vector(Bug))
    assertEquals(command.milestone, Some(Release))
    assertEquals(command.dueDate, Some(Friday))
    assertEquals(command.assignees, Vector.empty[String])

  test("createdClosed is how an import files an already-closed issue"):
    assertEquals(orFail(CreateIssue.of("t")).createdClosed.closed, true)

  test("every create builder sets its own field and leaves every sibling alone"):
    val created = populatedCreate

    assertEquals(created.withBody("replaced"), created.copy(body = Some("replaced")))
    assertEquals(created.assignedTo(Vector("crystal")), created.copy(assignees = Vector("crystal")))
    assertEquals(created.labelled(Vector.empty), created.copy(labels = Vector.empty))
    assertEquals(created.inMilestone(Release), created.copy(milestone = Some(Release)))
    assertEquals(created.dueBy(Friday), created.copy(dueDate = Some(Friday)))
    assertEquals(created.onRef("refs/heads/main"), created.copy(ref = Some("refs/heads/main")))
    assertEquals(created.copy(closed = false).createdClosed, created)

  test("assignedTo replaces the whole list on a create, so an empty vector leaves the issue unassigned"):
    assertEquals(populatedCreate.assignedTo(Vector.empty).assignees, Vector.empty[String])

  test("every edit builder sets its own field and leaves every sibling alone"):
    val edit = populatedEdit

    assertEquals(edit.withTitle("replaced"), edit.copy(title = Some("replaced")))
    assertEquals(edit.withBody("replaced"), edit.copy(body = Some("replaced")))
    assertEquals(edit.assignedTo(Vector("crystal")), edit.copy(assignees = Some(Vector("crystal"))))
    assertEquals(edit.inMilestone(Release), edit.copy(milestone = Some(MilestoneChange.Assign(Release))))
    assertEquals(edit.withoutMilestone, edit.copy(milestone = Some(MilestoneChange.Clear)))
    assertEquals(edit.close, edit.copy(state = Some(IssueStateChange.Close)))
    assertEquals(edit.reopen, edit.copy(state = Some(IssueStateChange.Reopen)))
    assertEquals(edit.dueBy(Friday), edit.copy(dueDate = Some(DueDateChange.DueBy(Friday))))
    assertEquals(edit.withoutDueDate, edit.copy(dueDate = Some(DueDateChange.Clear)))
    assertEquals(edit.onRef("refs/heads/main"), edit.copy(ref = Some("refs/heads/main")))

  test("setting and clearing a deadline are one field, so the later call replaces the earlier"):
    // The previous shape held an Option[Instant] beside a Boolean, so
    // dueBy(friday).withoutDueDate carried both and left Forgejo to choose.
    assertEquals(EditIssue.Empty.dueBy(Friday).dueDate, Some(DueDateChange.DueBy(Friday)))
    assertEquals(EditIssue.Empty.dueBy(Friday).withoutDueDate.dueDate, Some(DueDateChange.Clear))
    assertEquals(EditIssue.Empty.withoutDueDate.dueBy(Friday).dueDate, Some(DueDateChange.DueBy(Friday)))

  test("moving into a milestone and leaving one are one field, so the later call replaces the earlier"):
    assertEquals(EditIssue.Empty.inMilestone(Release).milestone, Some(MilestoneChange.Assign(Release)))
    assertEquals(EditIssue.Empty.inMilestone(Release).withoutMilestone.milestone, Some(MilestoneChange.Clear))
    assertEquals(EditIssue.Empty.withoutMilestone.inMilestone(Release).milestone, Some(MilestoneChange.Assign(Release)))

  test("an untouched assignee list stays absent, which is what leaves the assignees alone"):
    assertEquals(EditIssue.Empty.withTitle("t").assignees, None)

  test("an empty edit changes nothing, and every field says so"):
    assertEquals(EditIssue.Empty.title, None)
    assertEquals(EditIssue.Empty.assignees, None)
    assertEquals(EditIssue.Empty.state, None)
    assertEquals(EditIssue.Empty.milestone, None)
    assertEquals(EditIssue.Empty.dueDate, None)

  test("assignedTo with an empty vector is present-and-empty, which is how a caller unassigns everyone"):
    assertEquals(EditIssue.Empty.assignedTo(Vector.empty).assignees, Some(Vector.empty[String]))

  test("close and reopen set opposite transitions, and the later call wins"):
    assertEquals(EditIssue.Empty.close.state, Some(IssueStateChange.Close))
    assertEquals(EditIssue.Empty.close.reopen.state, Some(IssueStateChange.Reopen))

  test("clearing a deadline is its own case, not a deadline of some sentinel value"):
    assertEquals(EditIssue.Empty.withoutDueDate.dueDate, Some(DueDateChange.Clear))

  test("clearing a milestone is its own case, because no MilestoneId can spell Forgejo's zero"):
    assertEquals(EditIssue.Empty.withoutMilestone.milestone, Some(MilestoneChange.Clear))
    assert(MilestoneId.from(0L).isLeft, "a MilestoneId of 0 would make the clearing case redundant")

  test("a state change spells itself the way Forgejo's state field expects"):
    assertEquals(IssueStateChange.Reopen.wireValue, "open")
    assertEquals(IssueStateChange.Close.wireValue, "closed")

  test("a comment command trims its body and rejects a blank one"):
    assertEquals(CreateComment.of("  looks right to me  ").map(_.body), Right("looks right to me"))
    assertEquals(CreateComment.of("\n\t ").left.map(_.field), Left("body"))

  test("a control character at either edge of a comment body is rejected rather than trimmed away"):
    Vector("\u0000LGTM", "LGTM\u0007", " \u0001 LGTM").foreach: body =>
      assertEquals(
        CreateComment.of(body).left.map(error => (error.field, error.message)),
        Left(("body", "must not contain a control character")),
      )
    assertEquals(CreateComment.of("  LGTM\n").map(_.body), Right("LGTM"))

  test("an information separator at either edge of a comment body is rejected, though Java calls it whitespace"):
    Vector("\u001fbody", "body\u001f").foreach: body =>
      assertEquals(
        CreateComment.of(body).left.map(error => (error.field, error.message)),
        Left(("body", "must not contain a control character")),
      )
    assertEquals(CreateComment.of("a\u001fb").map(_.body), Right("a\u001fb"))

  test("a control character inside a comment body is the caller's Markdown and is kept"):
    assertEquals(CreateComment.of("a\u001bb").map(_.body), Right("a\u001bb"))
    assertEquals(CreateComment.of("line one\nline two").map(_.body), Right("line one\nline two"))

  test("a label command needs no further validation, because both required fields are already validated types"):
    val command = CreateLabel.of(orFail(LabelName.from("bug")), orFail(LabelColor.from("#ee0701")))

    assertEquals(command.name.value, "bug")
    assertEquals(command.color.value, "ee0701")
    assertEquals(command.description, None)
    assertEquals(command.isExclusive, false)
    assertEquals(command.isArchived, false)

  test("label builders set the two flags independently"):
    val command = CreateLabel.of(orFail(LabelName.from("bug")), orFail(LabelColor.from("ee0701")))

    assertEquals(command.exclusive.isExclusive, true)
    assertEquals(command.exclusive.isArchived, false)
    assertEquals(command.archived.describedAs("stale").description, Some("stale"))

  test("every label builder sets its own field and leaves every sibling alone"):
    val name  = orFail(LabelName.from("bug"))
    val color = orFail(LabelColor.from("ee0701"))
    val all   = CreateLabel(name, color, Some("d"), isExclusive = true, isArchived = true)

    assertEquals(all.copy(isExclusive = false).exclusive, all)
    assertEquals(all.copy(isArchived = false).archived, all)
    assertEquals(all.describedAs("x"), all.copy(description = Some("x")))

  private def populatedCreate: CreateIssue =
    orFail(CreateIssue.of("original"))
      .withBody("original body")
      .assignedTo(Vector("earl-warren"))
      .labelled(Vector(Bug))
      .inMilestone(orFail(MilestoneId.from(3110L)))
      .dueBy(Instant.parse("2026-08-10T09:00:00Z"))
      .onRef("refs/heads/next")
      .createdClosed

  private def populatedEdit: EditIssue =
    EditIssue(
      title     = Some("original"),
      body      = Some("original body"),
      assignees = Some(Vector("earl-warren")),
      milestone = Some(MilestoneChange.Assign(orFail(MilestoneId.from(3110L)))),
      state     = Some(IssueStateChange.Reopen),
      dueDate   = Some(DueDateChange.DueBy(Instant.parse("2026-08-10T09:00:00Z"))),
      ref       = Some("refs/heads/next"),
    )

  private def orFail[A](result: Either[ValidationError, A]): A =
    result match
      case Right(value) => value
      case Left(error)  => fail(s"invalid fixture: ${error.field} ${error.message}")
