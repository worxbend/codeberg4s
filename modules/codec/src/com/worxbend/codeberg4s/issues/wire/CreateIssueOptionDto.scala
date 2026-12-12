package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue}
import com.worxbend.codeberg4s.issues.CreateIssue
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `CreateIssueOption` request model — the body of `POST /repos/{owner}/{repo}/issues`.
  *
  * An object rather than a case class, unlike the response DTOs in this module, because a request body is only ever
  * '''written'''. A case class in between would have to be built and then rendered, and the interesting decision —
  * which keys appear at all — would still live in the rendering. Putting it in one place keeps it visible.
  *
  * '''Only what the caller set is emitted.''' `CreateIssueOption` declares one required property, `title`; the rest are
  * optional, and an absent key means "let the instance decide". Sending `"body": ""` or `"milestone": 0` instead would
  * assert something the caller never said.
  *
  * `assignees` and `labels` are emitted only when non-empty, for the same reason: an explicit `[]` is a statement, and
  * a caller who never called [[com.worxbend.codeberg4s.issues.CreateIssue.labelled]] made no statement.
  */
private[codeberg4s] object CreateIssueOptionDto:

  private val ClosedKey: String = "closed"

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: CreateIssue): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne(EditIssueOptionDto.TitleKey -> JsonValue.Str(command.title)).discard
    EditIssueOptionDto.appendCreateOptionalFields(
      builder,
      command.body,
      command.assignees,
      command.labels,
      command.milestone,
      command.dueDate,
    )
    command.ref.foreach(reference => builder.addOne(EditIssueOptionDto.RefKey -> JsonValue.Str(reference)).discard)
    if command.closed then builder.addOne(ClosedKey -> JsonValue.Bool(true)).discard
    Json.render(JsonValue.Obj(builder.result()))
