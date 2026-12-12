package com.worxbend.codeberg4s.repositories.publishing.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.repositories.publishing.CreateTag
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `CreateTagOption` request model — the body of `POST /repos/{owner}/{repo}/tags`.
  *
  * An object rather than a case class, for the reason [[CreateReleaseOptionDto]] gives. Derived from
  * `spec/swagger.v1.json`; no golden capture of a tag request exists.
  *
  * '''Only what the caller set is emitted.''' `message` is load-bearing by its absence: no `message` key is what makes
  * the created tag lightweight rather than annotated, so emitting `"message": ""` for a caller who said nothing would
  * change what gets created.
  */
private[codeberg4s] object CreateTagOptionDto:

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: CreateTag): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne("tag_name" -> JsonValue.Str(command.tagName.value)).discard
    WireValues.appendStr(builder, "message", command.message)
    WireValues.appendStr(builder, "target", command.target)
    Json.render(JsonValue.Obj(builder.result()))
