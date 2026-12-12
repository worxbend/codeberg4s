package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, Timestamps, WireValues}
import com.worxbend.codeberg4s.issues.AddTrackedTime
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `AddTimeOption` request model — the body of `POST /repos/{owner}/{repo}/issues/{index}/times`.
  *
  * An object rather than a case class, for the reason [[CreateIssueOptionDto]] gives. Derived from
  * `spec/swagger.v1.json`; no golden capture of this request exists.
  *
  * `time` is the model's one required property and is always emitted, as '''seconds''' — the unit the spec documents
  * and the reason [[com.worxbend.codeberg4s.issues.AddTrackedTime]] refuses a sub-second duration rather than letting
  * one be truncated here. `created` and `user_name` are emitted only when the caller set them, so an ordinary call
  * attributes the time to the token's own account at the instance's own clock.
  */
private[codeberg4s] object AddTimeOptionDto:

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: AddTrackedTime): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne("time" -> WireValues.whole(command.spent.toSeconds)).discard
    WireValues.appendStr(builder, "user_name", command.userName)
    WireValues.appendStrOf(builder, "created", command.createdAt)(Timestamps.render)
    Json.render(JsonValue.Obj(builder.result()))
