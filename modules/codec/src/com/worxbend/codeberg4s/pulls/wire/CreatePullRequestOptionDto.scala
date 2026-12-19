package com.worxbend.codeberg4s.pulls.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue}
import com.worxbend.codeberg4s.issues.wire.EditIssueOptionDto
import com.worxbend.codeberg4s.pulls.CreatePullRequest
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `CreatePullRequestOption` request model — the body of `POST /repos/{owner}/{repo}/pulls`.
  *
  * An object rather than a case class, unlike the response DTOs in this module, because a request body is only ever
  * '''written'''. A case class in between would have to be built and then rendered, and the interesting decision —
  * which keys appear at all — would still live in the rendering.
  *
  * '''Only what the caller set is emitted.''' `CreatePullRequestOption` declares no required property at all, but a
  * pull request without `title`, `head` and `base` is not one Forgejo will open, so those three are always present —
  * [[com.worxbend.codeberg4s.pulls.CreatePullRequest.of]] has already refused to build a command without them. The rest
  * are optional, and an absent key means "let the instance decide"; sending `"body": ""` or `"milestone": 0` instead
  * would assert something the caller never said.
  *
  * `assignees` and `labels` are emitted only when non-empty, for the same reason: an explicit `[]` is a statement, and
  * a caller who never called [[com.worxbend.codeberg4s.pulls.CreatePullRequest.labelled]] made no statement.
  *
  * The optional fields (`body`, `assignees`, `labels`, `milestone`, `due_date`) are appended through
  * [[com.worxbend.codeberg4s.issues.wire.EditIssueOptionDto.appendCreateOptionalFields]], which uses the shared `codec`
  * helpers [[com.worxbend.codeberg4s.codec.Timestamps.render]] and [[com.worxbend.codeberg4s.codec.WireValues]].
  */
private[codeberg4s] object CreatePullRequestOptionDto:

  /** The wire key of the source branch on `CreatePullRequestOption`. */
  val HeadKey: String = "head"

  /** The wire key of the target branch, shared with [[EditPullRequestOptionDto]]. */
  val BaseKey: String = "base"

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: CreatePullRequest): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne(EditIssueOptionDto.TitleKey -> JsonValue.Str(command.title)).discard
    builder.addOne(HeadKey -> JsonValue.Str(command.head.value)).discard
    builder.addOne(BaseKey -> JsonValue.Str(command.base.value)).discard
    EditIssueOptionDto.appendCreateOptionalFields(
      builder,
      command.body,
      command.assignees,
      command.labels,
      command.milestone,
      command.dueDate,
    )
    Json.render(JsonValue.Obj(builder.result()))
