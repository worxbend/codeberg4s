package com.worxbend.codeberg4s.pulls.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.issues.wire.EditIssueOptionDto
import com.worxbend.codeberg4s.pulls.EditPullRequest
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `EditPullRequestOption` request model — the body of `PATCH /repos/{owner}/{repo}/pulls/{index}`.
  *
  * An object rather than a case class, for the reason [[CreatePullRequestOptionDto]] gives.
  *
  * '''Only what the caller set is emitted, and here that is the entire semantics of the request.''' A `PATCH` leaves
  * alone whatever the body does not mention, so an unset field must not become a key. Four consequences are worth
  * spelling out because they are easy to get wrong:
  *
  *   - `assignees` and `labels` are emitted whenever the corresponding builder was called, '''including with an empty
  *     vector''' — Forgejo replaces each list rather than adding to it, so `[]` is how a caller clears one, and it must
  *     be distinguishable from never having mentioned it;
  *   - clearing a deadline is `unset_due_date: true`, not `due_date: null`, because Forgejo cannot tell a null from an
  *     absent key. The flag is emitted only when set, and never beside a `due_date`, because both are spellings of one
  *     [[com.worxbend.codeberg4s.issues.DueDateChange]];
  *   - clearing a milestone is `milestone: 0`, the value Forgejo reads as none. The `milestone` and deadline keys are
  *     rendered by [[com.worxbend.codeberg4s.issues.wire.EditIssueOptionDto]], because `EditPullRequestOption` has them
  *     with the same meaning as `EditIssueOption` and the spelling of "none" belongs in one place;
  *   - `allow_maintainer_edit` is emitted for both `true` and `false`, since the caller asking to switch it off is a
  *     real request and is not the same as leaving it alone. That is why the field is an `Option[Boolean]` and why
  *     [[com.worxbend.codeberg4s.pulls.EditPullRequest]] offers two named methods rather than one taking a `Boolean`.
  *
  * An [[com.worxbend.codeberg4s.pulls.EditPullRequest.Empty]] renders as `{}`, which is a well-formed request that
  * changes nothing.
  */
private[codeberg4s] object EditPullRequestOptionDto:

  private val AllowMaintainerEditKey: String = "allow_maintainer_edit"

  /** Renders `command` as the JSON body to `PATCH`. */
  def render(command: EditPullRequest): String =
    val builder                  = VectorBuilder[(String, JsonValue)]()
    EditIssueOptionDto.appendEditHeaderFields(builder, command.title, command.body, command.assignees)
    command.labels.foreach(ids                  =>
      builder.addOne(EditIssueOptionDto.LabelsKey -> WireValues.identifiers(ids.map(_.value))).discard
    )
    EditIssueOptionDto.appendEditTrackingFields(builder, command.milestone, command.state)
    command.base.foreach(branch                 =>
      builder.addOne(CreatePullRequestOptionDto.BaseKey -> JsonValue.Str(branch.value)).discard
    )
    command.dueDate.foreach(change              => builder.addOne(EditIssueOptionDto.dueDateField(change)).discard)
    command.allowMaintainerEdit.foreach(allowed =>
      builder.addOne(AllowMaintainerEditKey -> JsonValue.Bool(allowed)).discard
    )
    Json.render(JsonValue.Obj(builder.result()))
