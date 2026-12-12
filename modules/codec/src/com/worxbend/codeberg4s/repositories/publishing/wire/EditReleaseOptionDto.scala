package com.worxbend.codeberg4s.repositories.publishing.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue}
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
import com.worxbend.codeberg4s.syntax.discard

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
    val builder            = VectorBuilder[(String, JsonValue)]()
    command.tagName.foreach(tag            => builder.addOne(TagNameKey -> JsonValue.Str(tag.value)).discard)
    command.target.foreach(commitish       => builder.addOne(TargetCommitishKey -> JsonValue.Str(commitish)).discard)
    command.name.foreach(title             => builder.addOne(NameKey -> JsonValue.Str(title)).discard)
    command.body.foreach(notes             => builder.addOne(BodyKey -> JsonValue.Str(notes)).discard)
    command.isDraft.foreach(flag           => builder.addOne(DraftKey -> JsonValue.Bool(flag)).discard)
    command.isPrerelease.foreach(flag      => builder.addOne(PrereleaseKey -> JsonValue.Bool(flag)).discard)
    command.hidesArchiveLinks.foreach(flag => builder.addOne(HideArchiveLinksKey -> JsonValue.Bool(flag)).discard)
    Json.render(JsonValue.Obj(builder.result()))
