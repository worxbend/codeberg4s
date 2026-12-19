package com.worxbend.codeberg4s.issues

import java.time.Instant

/** The deadline an issue carries, as `POST /repos/{owner}/{repo}/issues/{index}/deadline` reports it back.
  *
  * '''Derived from `spec/swagger.v1.json`''' — Forgejo's `IssueDeadline`, a one-property object. No golden capture
  * exists, because setting a deadline needs a token and the harvest was anonymous.
  *
  * A one-field wrapper rather than a bare `Option[Instant]`, because the endpoint's response is a JSON '''object''' and
  * this is what the object is. Returning the naked option would make the two indistinguishable at a call site from the
  * `unset_due_date` flag on [[EditIssue]], which is a different mechanism with different semantics.
  *
  * [[dueDate]] is `None` both when a deadline is cleared via `IssueApi.setDeadline(..., None)` and when the instance
  * omits or zeroes the field.
  *
  * @param dueDate
  *   the deadline the instance now holds, `None` when cleared or when the instance omits or zeroes the field
  */
final case class IssueDeadline private[codeberg4s] (dueDate: Option[Instant])
