package com.worxbend.codeberg4s.repositories.actions.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.repositories.actions.RegisterRunner
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `RegisterRunnerOptions` request model — the body of `POST /repos/{owner}/{repo}/actions/runners`.
  *
  * An object rather than a case class, for the reason [[com.worxbend.codeberg4s.issues.wire.CreateIssueOptionDto]]
  * gives.
  *
  * `name` is the model's single required property and is always emitted. `description` and `ephemeral` are emitted only
  * when the caller set them, so a plain [[com.worxbend.codeberg4s.repositories.actions.RegisterRunner.named]] leaves
  * the instance's defaults alone.
  */
private[codeberg4s] object RegisterRunnerOptionDto:

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: RegisterRunner): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne("name" -> JsonValue.Str(command.name)).discard
    WireValues.appendStr(builder, "description", command.description)
    WireValues.appendTrue(builder, "ephemeral", command.isEphemeral)
    Json.render(JsonValue.Obj(builder.result()))
