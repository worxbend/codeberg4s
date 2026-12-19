package com.worxbend.codeberg4s.repositories.publishing.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.repositories.publishing.EditRelease
import com.worxbend.codeberg4s.repositories.publishing.wire.CreateReleaseOptionDto.{
  BodyKey,
  DraftKey,
  HideArchiveLinksKey,
  NameKey,
  PrereleaseKey,
  TagNameKey,
  TargetCommitishKey
}

import scala.collection.immutable.VectorBuilder

/** Forgejo's `EditReleaseOption` request model — the body of `PATCH /repos/{owner}/{repo}/releases/{id}`.
  *
  * An object rather than a case class, for the reason [[CreateReleaseOptionDto]] gives. Derived from
  * `spec/swagger.v1.json`; no golden capture of a release request exists.
  *
  * '''Only what the caller set is emitted, and here that is the entire semantics of the request.''' A `PATCH` leaves
  * alone whatever the body does not mention. The three flags are `Option[Boolean]` on the command and are emitted with
  * whatever value the caller stated, `false` included — unlike [[CreateReleaseOptionDto]], where `false` is silence.
  * Publishing a draft '''is''' `"draft": false`, so a renderer that dropped falses here would make the operation
  * impossible to express.
  *
  * An [[com.worxbend.codeberg4s.repositories.publishing.EditRelease.Empty]] renders as `{}`, a well-formed request that
  * changes nothing.
  */
private[codeberg4s] object EditReleaseOptionDto:

  /** Renders `command` as the JSON body to `PATCH`. */
  def render(command: EditRelease): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendStrOf(builder, TagNameKey, command.tagName)(_.value)
    WireValues.appendStr(builder, TargetCommitishKey, command.target)
    WireValues.appendStr(builder, NameKey, command.name)
    WireValues.appendStr(builder, BodyKey, command.body)
    WireValues.appendBool(builder, DraftKey, command.isDraft)
    WireValues.appendBool(builder, PrereleaseKey, command.isPrerelease)
    WireValues.appendBool(builder, HideArchiveLinksKey, command.hidesArchiveLinks)
    Json.render(JsonValue.Obj(builder.result()))
