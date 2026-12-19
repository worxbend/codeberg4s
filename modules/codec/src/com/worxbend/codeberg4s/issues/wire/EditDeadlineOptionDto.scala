package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, Timestamps}

import java.time.Instant

/** Forgejo's `EditDeadlineOption` request model — the body of `POST /repos/{owner}/{repo}/issues/{index}/deadline`.
  *
  * An object rather than a case class, for the reason [[CreateIssueOptionDto]] gives. Derived from
  * `spec/swagger.v1.json`; no golden capture of this request exists.
  *
  * Forgejo 17 dropped `required: [due_date]` so sending `{"due_date": null}` clears the deadline directly; [[render]]
  * stays intact for `0.1.x` compatibility while [[renderOptional]] supports clearing via `None`.
  */
private[codeberg4s] object EditDeadlineOptionDto:

  /** Renders `dueDate` as the JSON body to `POST`. */
  def render(dueDate: Instant): String =
    renderOptional(Some(dueDate))

  /** Renders `dueDate` as `{"due_date": "<rfc3339>"}` or `{"due_date": null}` to clear the deadline. */
  def renderOptional(dueDate: Option[Instant]): String =
    val value = dueDate.fold[JsonValue](JsonValue.Null)(instant => JsonValue.Str(Timestamps.render(instant)))
    Json.render(JsonValue.Obj("due_date" -> value))
