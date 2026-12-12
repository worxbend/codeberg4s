package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.issues.EditLabel
import com.worxbend.codeberg4s.issues.wire.CreateLabelOptionDto.{
  ColorKey,
  DescriptionKey,
  ExclusiveKey,
  IsArchivedKey,
  NameKey
}

import scala.collection.immutable.VectorBuilder

/** Forgejo's `EditLabelOption` request model — the body of `PATCH /repos/{owner}/{repo}/labels/{id}`.
  *
  * An object rather than a case class, for the reason [[CreateIssueOptionDto]] gives. Derived from
  * `spec/swagger.v1.json`; no golden capture of this request exists.
  *
  * '''Nothing is unconditional.''' Every one of the five properties is emitted only when the caller set it, which is
  * the contract of a `PATCH` — see [[com.worxbend.codeberg4s.issues.EditLabel]] for why the two booleans are
  * `Option[Boolean]` and not `Boolean`.
  *
  * `color` is sent in the `#rrggbb` form Forgejo documents for input, via
  * [[com.worxbend.codeberg4s.issues.LabelColor.hashed]], even though the same field comes '''back''' without the `#` on
  * every label in the golden fixtures — the same asymmetry [[CreateLabelOptionDto]] handles.
  */
private[codeberg4s] object EditLabelOptionDto:

  /** Renders `command` as the JSON body to `PATCH`; `{}` when it changes nothing. */
  def render(command: EditLabel): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendStrOf(builder, NameKey, command.name)(_.value)
    WireValues.appendStrOf(builder, ColorKey, command.color)(_.hashed)
    WireValues.appendStr(builder, DescriptionKey, command.description)
    WireValues.appendBool(builder, ExclusiveKey, command.isExclusive)
    WireValues.appendBool(builder, IsArchivedKey, command.isArchived)
    Json.render(JsonValue.Obj(builder.result()))
