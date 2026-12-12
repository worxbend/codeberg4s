package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, Timestamps, WireValues}
import com.worxbend.codeberg4s.issues.{DueDateChange, EditIssue, IssueStateChange, LabelId, MilestoneChange, MilestoneId}
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

import java.time.Instant

/** Forgejo's `EditIssueOption` request model — the body of `PATCH /repos/{owner}/{repo}/issues/{index}`.
  *
  * An object rather than a case class, for the reason [[CreateIssueOptionDto]] gives.
  *
  * '''Only what the caller set is emitted, and here that is the entire semantics of the request.''' A `PATCH` leaves
  * alone whatever the body does not mention, so an unset field must not become a key. Three consequences are worth
  * spelling out because they are easy to get wrong:
  *
  *   - `assignees` is emitted whenever [[com.worxbend.codeberg4s.issues.EditIssue.assignedTo]] was called, '''including
  *     with an empty vector''' — Forgejo replaces the assignee list rather than adding to it, so `[]` is how a caller
  *     unassigns everyone, and it must be distinguishable from never having mentioned assignees.
  *   - clearing a deadline is `unset_due_date: true`, not `due_date: null`, because Forgejo cannot tell a null from an
  *     absent key. Setting and clearing are the two cases of one [[com.worxbend.codeberg4s.issues.DueDateChange]], so
  *     exactly one of the two keys is emitted and never both.
  *   - clearing a milestone is `milestone: 0`, for the same reason `null` will not do; `0` is the value Forgejo reads
  *     as "no milestone" and is not a [[com.worxbend.codeberg4s.issues.MilestoneId]], which refuses it. The two cases
  *     of [[com.worxbend.codeberg4s.issues.MilestoneChange]] are the only way to reach either spelling.
  *
  * An [[com.worxbend.codeberg4s.issues.EditIssue.Empty]] renders as `{}`, which is a well-formed request that changes
  * nothing.
  */
private[codeberg4s] object EditIssueOptionDto:

  /** The wire key of the title, shared with `CreateIssueOption` and both pull-request bodies. */
  val TitleKey: String = "title"

  /** The wire key of the Markdown body, shared with `CreateIssueOption` and both pull-request bodies. */
  val BodyKey: String = "body"

  /** The wire key of the assignee login list, shared with `CreateIssueOption` and both pull-request bodies. */
  val AssigneesKey: String = "assignees"

  /** The wire key of the label id list, shared with `CreateIssueOption` and both pull-request bodies. */
  val LabelsKey: String = "labels"

  /** The wire key of the milestone, shared with `CreateIssueOption` and both pull-request bodies. */
  val MilestoneKey: String = "milestone"

  /** The wire key of the lifecycle state change, shared with `EditPullRequestOptionDto`. */
  val StateKey: String = "state"

  /** The wire key of a deadline, shared with `CreateIssueOption` and both pull-request bodies. */
  val DueDateKey: String = "due_date"

  /** The wire key of the Git reference, shared with `CreateIssueOption`. */
  val RefKey: String = "ref"

  private val UnsetDueDateKey: String = "unset_due_date"

  /** The number Forgejo reads as "no milestone". Not a `MilestoneId`, which refuses anything below one — that refusal
    * is what keeps this spelling out of every other request.
    */
  val NoMilestone: JsonValue = WireValues.whole(0L)

  /** Renders `command` as the JSON body to `PATCH`. */
  def render(command: EditIssue): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    appendEditHeaderFields(builder, command.title, command.body, command.assignees)
    appendEditTrackingFields(builder, command.milestone, command.state)
    command.dueDate.foreach(change => builder.addOne(dueDateField(change)).discard)
    command.ref.foreach(reference  => builder.addOne(RefKey -> JsonValue.Str(reference)).discard)
    Json.render(JsonValue.Obj(builder.result()))

  /** Appends the optional fields shared by `CreateIssueOption` and `CreatePullRequestOption` in wire order. */
  private[codeberg4s] def appendCreateOptionalFields(
      builder: VectorBuilder[(String, JsonValue)],
      body: Option[String],
      assignees: Vector[String],
      labels: Vector[LabelId],
      milestone: Option[MilestoneId],
      dueDate: Option[Instant],
  ): Unit =
    body.foreach(text      => builder.addOne(BodyKey -> JsonValue.Str(text)).discard)
    if assignees.nonEmpty then builder.addOne(AssigneesKey -> WireValues.strings(assignees)).discard
    if labels.nonEmpty then builder.addOne(LabelsKey -> WireValues.identifiers(labels.map(_.value))).discard
    milestone.foreach(id   => builder.addOne(MilestoneKey -> WireValues.identifier(id.value)).discard)
    dueDate.foreach(moment => builder.addOne(DueDateKey -> JsonValue.Str(Timestamps.render(moment))).discard)

  /** Appends the text and assignee replacement fields shared by `EditIssueOption` and `EditPullRequestOption`. */
  private[codeberg4s] def appendEditHeaderFields(
      builder: VectorBuilder[(String, JsonValue)],
      title: Option[String],
      body: Option[String],
      assignees: Option[Vector[String]],
  ): Unit =
    title.foreach(text       => builder.addOne(TitleKey -> JsonValue.Str(text)).discard)
    body.foreach(text        => builder.addOne(BodyKey -> JsonValue.Str(text)).discard)
    assignees.foreach(logins => builder.addOne(AssigneesKey -> WireValues.strings(logins)).discard)

  /** Appends the milestone and state transition fields shared by `EditIssueOption` and `EditPullRequestOption`. */
  private[codeberg4s] def appendEditTrackingFields(
      builder: VectorBuilder[(String, JsonValue)],
      milestone: Option[MilestoneChange],
      state: Option[IssueStateChange],
  ): Unit =
    milestone.foreach(change => builder.addOne(milestoneField(change)).discard)
    state.foreach(change     => builder.addOne(StateKey -> JsonValue.Str(change.wireValue)).discard)

  /** The one key a milestone change becomes: the id to move into, or [[NoMilestone]] to move out.
    *
    * Shared with [[com.worxbend.codeberg4s.pulls.wire.EditPullRequestOptionDto]], whose `EditPullRequestOption` has the
    * same key with the same meaning, so the spelling of "none" is decided once.
    */
  def milestoneField(change: MilestoneChange): (String, JsonValue) =
    change match
      case MilestoneChange.Assign(id) => MilestoneKey -> WireValues.identifier(id.value)
      case MilestoneChange.Clear      => MilestoneKey -> NoMilestone

  /** The one key a deadline change becomes: `due_date` to set one, `unset_due_date: true` to clear it.
    *
    * Shared with the pull-request renderer for the reason [[milestoneField]] gives. The flag is emitted only when set,
    * and a body can never carry both keys because the change is one value.
    */
  def dueDateField(change: DueDateChange): (String, JsonValue) =
    change match
      case DueDateChange.DueBy(moment) => DueDateKey      -> JsonValue.Str(Timestamps.render(moment))
      case DueDateChange.Clear         => UnsetDueDateKey -> JsonValue.Bool(true)
