package com.worxbend.codeberg4s.repositories.hooks.wire

import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, NestedMembers, Timestamps, Wire, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.repositories.hooks.{HookConfig, HookId, HookType, Webhook}
import com.worxbend.codeberg4s.{BaseUri, JsonPath}

/** Forgejo's `Hook` model — one repository webhook.
  *
  * '''Derived from `spec/swagger.v1.json`, not from a capture.''' Every hook route requires a token and the golden
  * harvest behind `modules/codec/test/resources/golden` was anonymous, so no fixture exists for this shape; the field
  * set below is the spec's `Hook` definition read literally.
  *
  * ==Two wire keys are read in a way worth stating==
  *
  * '''`content_type` appears twice.''' The `Hook` definition declares it both as a top-level property and, implicitly,
  * as an entry of the `config` map that every hook type carries. They are one value. [[toDomainAt]] prefers the config
  * entry and lets the top-level key fill in when the config omits it, so a caller reads one
  * [[com.worxbend.codeberg4s.repositories.hooks.HookConfig.contentType]] whichever spelling the instance chose.
  *
  * '''`authorization_header` is not read at all.''' It is a bearer credential replayed on every delivery, and this DTO
  * deliberately has no field for it: a field that existed would be a value that could reach a log, a
  * [[com.worxbend.codeberg4s.CodebergError]] or a generated `toString`. Adding one "for completeness" is a
  * review-blocking defect. The same goes for anything an instance sends under `secret`, which
  * [[com.worxbend.codeberg4s.repositories.hooks.HookConfig.from]] drops before a config value exists.
  * [[WebhookDto.fromFields]] filters both the `config` map and top-level `url` through that same rule at read time,
  * [[toDomainAt]] enforces it on conversion, and `toString` masks any credentials or user-information-bearing `url` if
  * a DTO is constructed directly, so a `secret`, an `authorization_header` or a `url` carrying user information never
  * reaches [[config]], [[url]] or a log line. See [[com.worxbend.codeberg4s.repositories.hooks.HookSecret]] for the
  * discipline both follow.
  *
  * `metadata` is not read either, for a different reason: the spec declares the property with no type whatsoever, so
  * there is nothing to decode into. See [[com.worxbend.codeberg4s.repositories.hooks.Webhook]].
  */
final case class WebhookDto(
    id: Option[Long],
    hookType: Option[String],
    config: Map[String, String],
    contentType: Option[String],
    events: Vector[String],
    url: Option[String],
    branchFilter: Option[String],
    active: Option[Boolean],
    createdAt: Option[String],
    updatedAt: Option[String],
) extends WireModel[Webhook]:

  /** Renders the fields with any credentials or user-information-bearing `url` masked, so logging a directly
    * constructed DTO cannot leak secrets.
    */
  override def toString: String =
    val safeConfig = HookConfig.from(config).entries
    val safeUrl    = Webhook.redactUserInfo(url)
    s"WebhookDto($id,$hookType,$safeConfig,$contentType,$events,$safeUrl,$branchFilter,$active,$createdAt,$updatedAt)"

  /** Converts to the domain, reporting failure paths relative to `at`.
    *
    * `id` is the only required field, because it is the only thing that addresses the hook: a webhook that cannot be
    * named cannot be edited, tested or deleted, so a payload without one is a decoding failure rather than a hook with
    * a hole in it. Everything else is absence-tolerant, per rule 2 of
    * [[com.worxbend.codeberg4s.codec.WireConventions]].
    */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, Webhook] =
    Wire
      .validated(at, "id", id)(HookId.from)
      .map: identifier =>
        Webhook(
          id            = identifier,
          hookType      = hookType.map(HookType.parse),
          configuration = configuration,
          events        = HookWire.events(events),
          url           = url.filterNot(BaseUri.carriesUserInfo),
          branchFilter  = branchFilter,
          isActive      = active,
          createdAt     = Timestamps.parseOptional(createdAt),
          updatedAt     = Timestamps.parseOptional(updatedAt),
        )

  /** The config map with the top-level `content_type` folded in; see the class note on why it appears twice. */
  private def configuration: HookConfig =
    val merged = contentType match
      case Some(value) if !config.contains(HookConfig.ContentTypeKey) =>
        config.updated(HookConfig.ContentTypeKey, value)
      case _                                                          => config

    HookConfig.from(merged)

object WebhookDto:

  /** Validates only consumed array members before lenient projection. */
  private[codeberg4s] def validateMembers(fields: JsonFields, at: JsonPath): Either[DecodeFailure, Unit] =
    NestedMembers.strings(fields, at, HookOptionDto.EventsKey)

  /** Reads a `Hook` object. Absent and `null` are the same thing for every field; see
    * [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[WebhookDto] =
    JsonDecoder.checkedObjectOf(fromFields)(validateMembers)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): WebhookDto =
    WebhookDto(
      id           = fields.number("id"),
      hookType     = fields.text(HookOptionDto.TypeKey),
      config       = HookConfig.from(HookWire.stringMap(fields, HookOptionDto.ConfigKey)).entries,
      contentType  = fields.text(HookConfig.ContentTypeKey),
      events       = fields.texts(HookOptionDto.EventsKey),
      url          = fields.text("url").filterNot(BaseUri.carriesUserInfo),
      branchFilter = fields.text(HookOptionDto.BranchFilterKey),
      active       = fields.boolean(HookOptionDto.ActiveKey),
      createdAt    = fields.text("created_at"),
      updatedAt    = fields.text("updated_at"),
    )
