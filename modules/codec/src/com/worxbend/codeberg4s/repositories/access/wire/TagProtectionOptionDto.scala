package com.worxbend.codeberg4s.repositories.access.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, WireValues}
import com.worxbend.codeberg4s.repositories.access.{CreateTagProtection, EditTagProtection}

import scala.collection.immutable.VectorBuilder

/** Forgejo's `CreateTagProtectionOption` and `EditTagProtectionOption` request models — the bodies of `POST` on
  * `/repos/{owner}/{repo}/tag_protections` and `PATCH` on `/repos/{owner}/{repo}/tag_protections/{id}`.
  *
  * One object for two models because they declare the same three properties and differ only in what "absent" means; see
  * [[com.worxbend.codeberg4s.repositories.actions.wire.VariableOptionDto]] for the same shape and rule 4 of
  * [[com.worxbend.codeberg4s.codec.WireConventions]] for why the spellings are not written twice.
  *
  * ==The two renderers treat absence differently, and that is the whole difference==
  *
  *   - [[renderCreate]] emits all three properties, always. A create has nothing to preserve: an omitted whitelist is
  *     an empty whitelist either way, so spelling it out means the request says what the resulting rule will be.
  *   - [[renderEdit]] emits only what the caller stated. A `PATCH` that named every property would clear a whitelist
  *     the caller never mentioned, which on this surface is a rule that still exists and no longer stops anyone.
  *     `Some(Vector.empty)` still renders as `[]`, because clearing a whitelist on purpose has to be expressible.
  */
private[codeberg4s] object TagProtectionOptionDto:

  /** Renders `command` as the JSON body to `POST`. */
  def renderCreate(command: CreateTagProtection): String =
    Json.render(
      JsonValue.Obj(
        TagProtectionWire.NamePattern        -> JsonValue.Str(command.namePattern.value),
        TagProtectionWire.WhitelistUsernames -> WireValues.stringsOf(command.whitelistUsernames)(_.value),
        TagProtectionWire.WhitelistTeams     -> WireValues.stringsOf(command.whitelistTeams)(_.value),
      )
    )

  /** Renders `command` as the JSON body to `PATCH`. A command that states nothing renders to `{}`. */
  def renderEdit(command: EditTagProtection): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendStrOf(builder, TagProtectionWire.NamePattern, command.namePattern)(_.value)
    WireValues.appendStringsOf(builder, TagProtectionWire.WhitelistUsernames, command.whitelistUsernames)(_.value)
    WireValues.appendStringsOf(builder, TagProtectionWire.WhitelistTeams, command.whitelistTeams)(_.value)
    Json.render(JsonValue.Obj(builder.result()))
