package com.worxbend.codeberg4s.miscellaneous.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, NestedMembers}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.miscellaneous.ServerUiSettings

/** Forgejo's `GeneralUISettings` model — the body of `GET /settings/ui`.
  *
  * '''Derived from `spec/swagger.v1.json`, not from a captured response.''' The other three `/settings` endpoints have
  * golden fixtures; this one was not harvested, so the three fields below are the spec read literally.
  *
  * @param allowedReactions
  *   `allowed_reactions`, the emoji the reaction endpoints accept
  * @param customEmojis
  *   `custom_emojis`, the names this deployment defines beyond the standard set
  * @param defaultTheme
  *   `default_theme`, what a signed-out visitor sees
  */
final case class ServerUiSettingsDto(
    allowedReactions: Vector[String],
    customEmojis: Vector[String],
    defaultTheme: Option[String],
):

  /** Converts to the domain. Always a `Right`.
    *
    * '''Cannot fail once constructed''', because no field is required, the two arrays default to empty, and the theme
    * defaults to absent. Non-string members inside `allowed_reactions` or `custom_emojis` are rejected earlier, at
    * decode time, by `given JsonDecoder[ServerUiSettingsDto]`, while absent, `null`, and wrong-kind whole containers
    * remain lenient.
    *
    * There is no `toDomainAt` here, for the reason [[ServerRepositorySettingsDto.toDomain]] gives: this model appears
    * only as a whole response body, never nested inside another one. The `Either` stays because
    * [[com.worxbend.codeberg4s.core.Decode]] is composed the same way for every endpoint.
    */
  def toDomain: Either[DecodeFailure, ServerUiSettings] =
    Right(
      ServerUiSettings(
        allowedReactions = allowedReactions,
        customEmojis     = customEmojis,
        defaultTheme     = defaultTheme,
      )
    )

object ServerUiSettingsDto:

  /** Validates only consumed string-array members before lenient projection. */
  private[codeberg4s] def validateMembers(fields: JsonFields, at: JsonPath): Either[DecodeFailure, Unit] =
    NestedMembers.stringArrays(fields, at, "allowed_reactions", "custom_emojis")

  /** Reads a `/settings/ui` body. Absent, `null`, and wrong-kind whole containers are lenient, while actual members of
    * `allowed_reactions` and `custom_emojis` must be JSON strings; see [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[ServerUiSettingsDto] =
    JsonDecoder.checkedObjectOf(fromFields)(validateMembers)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): ServerUiSettingsDto =
    ServerUiSettingsDto(
      allowedReactions = fields.texts("allowed_reactions"),
      customEmojis     = fields.texts("custom_emojis"),
      defaultTheme     = fields.text("default_theme"),
    )
