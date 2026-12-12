package com.worxbend.codeberg4s.repositories.publishing.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.repositories.publishing.GenerateRepository
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `GenerateRepoOption` request model — the body of `POST /repos/{template_owner}/{template_repo}/generate`.
  *
  * An object rather than a case class, for the reason [[CreateReleaseOptionDto]] gives. Derived from
  * `spec/swagger.v1.json`; no golden capture of this request exists.
  *
  * '''Only what the caller set is emitted.''' `owner` and `name` are the two properties the spec marks required and are
  * always present. The eight booleans are emitted only when `true`: Forgejo assumes `false` for all of them, so a
  * command that copies nothing renders as just the two required keys, which is exactly what it means.
  */
private[codeberg4s] object GenerateRepoOptionDto:

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: GenerateRepository): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    builder.addOne("owner" -> JsonValue.Str(command.owner.value)).discard
    builder.addOne("name" -> JsonValue.Str(command.name.value)).discard
    WireValues.appendStr(builder, "description", command.description)
    WireValues.appendStrOf(builder, "default_branch", command.defaultBranch)(_.value)
    WireValues.appendTrue(builder, "private", command.isPrivate)
    WireValues.appendTrue(builder, "avatar", command.includesAvatar)
    WireValues.appendTrue(builder, "git_content", command.includesGitContent)
    WireValues.appendTrue(builder, "git_hooks", command.includesGitHooks)
    WireValues.appendTrue(builder, "labels", command.includesLabels)
    WireValues.appendTrue(builder, "protected_branch", command.includesProtectedBranches)
    WireValues.appendTrue(builder, "topics", command.includesTopics)
    WireValues.appendTrue(builder, "webhooks", command.includesWebhooks)
    Json.render(JsonValue.Obj(builder.result()))
