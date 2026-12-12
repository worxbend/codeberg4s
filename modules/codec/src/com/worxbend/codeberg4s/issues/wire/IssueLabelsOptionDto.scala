package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, Timestamps, WireValues}
import com.worxbend.codeberg4s.issues.{LabelRef, LabelRemoval, LabelUpdate}
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `IssueLabelsOption` and `DeleteLabelsOption` request models — the bodies of the four per-issue label
  * calls.
  *
  * An object rather than a case class, for the reason [[CreateIssueOptionDto]] gives. Derived from
  * `spec/swagger.v1.json`; no golden capture of these requests exists.
  *
  * ==A heterogeneous array, and the spec means it==
  *
  * `IssueLabelsOption.labels` is declared as `{"type": "array", "items": {}}` — an array with an '''empty''' item
  * schema — carrying the note "Labels can be a list of integers representing label IDs or a list of strings
  * representing label names". Rendering therefore emits a JSON number for
  * [[com.worxbend.codeberg4s.issues.LabelRef.ById]] and a JSON string for
  * [[com.worxbend.codeberg4s.issues.LabelRef.ByName]], and a single request may mix the two. That is the one place in
  * this library where the element type of an emitted array is not fixed, which is exactly why
  * [[com.worxbend.codeberg4s.issues.LabelRef]] exists rather than a `Vector[Any]`.
  *
  * ==Two models, one renderer==
  *
  * `DeleteLabelsOption` is `IssueLabelsOption` without the `labels` key. [[renderRemoval]] emits `{}` for the ordinary
  * case rather than omitting the body altogether, because the operations declare a body parameter and an instance that
  * insists on a well-formed one must get it.
  */
private[codeberg4s] object IssueLabelsOptionDto:

  /** Renders `command` as the JSON body of the label add or replace. */
  def renderUpdate(command: LabelUpdate): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne("labels" -> JsonValue.Arr(command.labels.map(reference))).discard
    WireValues.appendStrOf(builder, "updated_at", command.updatedAt)(Timestamps.render)
    Json.render(JsonValue.Obj(builder.result()))

  /** Renders `command` as the JSON body of the label clear or single removal; `{}` when it says nothing. */
  def renderRemoval(command: LabelRemoval): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendStrOf(builder, "updated_at", command.updatedAt)(Timestamps.render)
    Json.render(JsonValue.Obj(builder.result()))

  private def reference(label: LabelRef): JsonValue =
    label match
      case LabelRef.ById(id)     => WireValues.identifier(id.value)
      case LabelRef.ByName(name) => JsonValue.Str(name.value)
