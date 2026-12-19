package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue}
import com.worxbend.codeberg4s.issues.LockIssue

/** Forgejo's `IssueLockOption` request model — the body of `PUT /repos/{owner}/{repo}/issues/{index}/lock`. */
private[codeberg4s] object IssueLockOptionDto:

  /** Renders `command` as JSON (`{}` when no reason is set, or `{"reason": ...}`). */
  def render(command: LockIssue): String =
    val entries = command.reason match
      case Some(reason) => Vector("reason" -> JsonValue.Str(reason))
      case None         => Vector.empty
    Json.render(JsonValue.Obj(entries))
