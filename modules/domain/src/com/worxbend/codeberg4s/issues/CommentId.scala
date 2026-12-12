package com.worxbend.codeberg4s.issues

import com.worxbend.codeberg4s.{PositiveId, ValidationError}

/** The instance-wide identifier of a [[Comment]].
  *
  * Comment ids are global rather than per-issue: Forgejo addresses a single comment as
  * `/repos/{owner}/{repo}/issues/comments/{id}`, with no issue number in the path at all. The value is therefore
  * meaningless relative to an [[IssueNumber]] and must never be confused with one, which is what this type prevents.
  *
  * The endpoints that take a comment id live on [[com.worxbend.codeberg4s.issues.IssueCommentApi]] (`get`, `edit`,
  * `delete`); carrying the id as its own type keeps every comment operation on one spelling.
  */
opaque type CommentId = Long

object CommentId:

  /** Parses a comment id.
    *
    * Rejects anything below `1`.
    *
    * @return
    *   the id, or a [[ValidationError]] on the `"commentId"` field
    */
  def from(value: Long): Either[ValidationError, CommentId] =
    PositiveId.from("commentId", value)

  extension (id: CommentId)

    /** The id as a `Long`. */
    def value: Long = id
