package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.issues.CreateLabel
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `CreateLabelOption` request model — the body of `POST /repos/{owner}/{repo}/labels`.
  *
  * An object rather than a case class, for the reason [[CreateIssueOptionDto]] gives.
  *
  * `name` and `color` are the model's two required properties and are always emitted. `color` is sent in the `#rrggbb`
  * form Forgejo documents for input, via [[com.worxbend.codeberg4s.issues.LabelColor.hashed]], even though the same
  * field comes '''back''' without the `#` on every label in the golden fixtures. Normalising in both directions is what
  * keeps that asymmetry out of the domain.
  *
  * `exclusive` and `is_archived` are emitted only when the caller turned them on, so a plain
  * [[com.worxbend.codeberg4s.issues.CreateLabel.of]] leaves the instance's defaults alone.
  */
private[codeberg4s] object CreateLabelOptionDto:

  /** The wire keys of a label, shared by [[EditLabelOptionDto]] and [[LabelDto.fromFields]]. */
  val NameKey: String        = "name"
  val ColorKey: String       = "color"
  val DescriptionKey: String = "description"
  val ExclusiveKey: String   = "exclusive"
  val IsArchivedKey: String  = "is_archived"

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: CreateLabel): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne(NameKey -> JsonValue.Str(command.name.value)).discard
    builder.addOne(ColorKey -> JsonValue.Str(command.color.hashed)).discard
    WireValues.appendStr(builder, DescriptionKey, command.description)
    WireValues.appendTrue(builder, ExclusiveKey, command.isExclusive)
    WireValues.appendTrue(builder, IsArchivedKey, command.isArchived)
    Json.render(JsonValue.Obj(builder.result()))
