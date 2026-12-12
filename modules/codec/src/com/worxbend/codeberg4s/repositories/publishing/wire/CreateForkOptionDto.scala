package com.worxbend.codeberg4s.repositories.publishing.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.repositories.publishing.CreateFork

import scala.collection.immutable.VectorBuilder

/** Forgejo's `CreateForkOption` request model — the body of `POST /repos/{owner}/{repo}/forks`.
  *
  * An object rather than a case class, for the reason [[CreateReleaseOptionDto]] gives. Derived from
  * `spec/swagger.v1.json`; no golden capture of this request exists.
  *
  * '''Only what the caller set is emitted.''' An [[com.worxbend.codeberg4s.repositories.publishing.CreateFork.Empty]]
  * renders as `{}` — the plain "fork it to me, same name" request, which is what the spec's all-optional body means.
  */
private[codeberg4s] object CreateForkOptionDto:

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: CreateFork): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendStrOf(builder, "name", command.name)(_.value)
    WireValues.appendStrOf(builder, "organization", command.organization)(_.value)
    Json.render(JsonValue.Obj(builder.result()))
