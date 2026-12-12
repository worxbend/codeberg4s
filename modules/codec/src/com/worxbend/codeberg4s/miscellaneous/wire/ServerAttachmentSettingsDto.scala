package com.worxbend.codeberg4s.miscellaneous.wire

import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.miscellaneous.ServerAttachmentSettings
import com.worxbend.codeberg4s.syntax.discard

import scala.annotation.tailrec

/** Forgejo's `GeneralAttachmentSettings` model, field for field.
  *
  * All four keys of `golden/misc/settings-attachment.json` are represented, and every one is `Option` per rule 2 of
  * [[com.worxbend.codeberg4s.codec.WireConventions]].
  *
  * @param enabled
  *   `enabled`
  * @param allowedTypes
  *   `allowed_types`, one comma-separated string on the wire
  * @param maxSize
  *   `max_size`, in mebibytes
  * @param maxFiles
  *   `max_files`
  */
final case class ServerAttachmentSettingsDto(
    enabled: Option[Boolean],
    allowedTypes: Option[String],
    maxSize: Option[Long],
    maxFiles: Option[Long],
):

  /** Converts to the domain. Always a `Right`.
    *
    * An absent `enabled` becomes `false`. That is the conservative direction: a caller uses this flag to decide whether
    * to offer an upload at all, and offering one the instance will reject is worse than hiding one it would have
    * accepted.
    *
    * `allowed_types` is split here rather than in the domain, which is rule 5 of
    * [[com.worxbend.codeberg4s.codec.WireConventions]] — the comma-separated spelling is a wire convention and does not
    * reach a caller. Blank entries are dropped, so the trailing comma Forgejo's configuration file tolerates does not
    * become an empty content type.
    *
    * There is no `toDomainAt`: this model is never nested inside another response.
    */
  def toDomain: Either[DecodeFailure, ServerAttachmentSettings] =
    Right(
      ServerAttachmentSettings(
        enabled      = enabled.getOrElse(false),
        allowedTypes = ServerAttachmentSettingsDto.split(allowedTypes),
        maxSizeMib   = maxSize,
        maxFiles     = maxFiles,
      )
    )

object ServerAttachmentSettingsDto:

  /** The separator Forgejo puts between accepted content types. */
  private val TypeSeparator: Char = ','

  /** Reads a `/settings/attachment` body. Absent and `null` are the same thing for every field; see
    * [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[ServerAttachmentSettingsDto] =
    JsonFields.reader(fromFields)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): ServerAttachmentSettingsDto =
    ServerAttachmentSettingsDto(
      enabled      = fields.boolean("enabled"),
      allowedTypes = fields.text("allowed_types"),
      maxSize      = fields.number("max_size"),
      maxFiles     = fields.number("max_files"),
    )

  private def split(raw: Option[String]): Vector[String] =
    raw match
      case None        => Vector.empty
      case Some(value) => if value.isEmpty then Vector.empty else splitNonEmpty(value)

  private def splitNonEmpty(value: String): Vector[String] =
    val length  = value.length
    val builder = Vector.newBuilder[String]

    @tailrec def trimLeft(index: Int, limit: Int): Int =
      if index < limit && value.charAt(index) <= ' ' then trimLeft(index + 1, limit) else index

    @tailrec def trimRight(index: Int, start: Int): Int =
      if index > start && value.charAt(index - 1) <= ' ' then trimRight(index - 1, start) else index

    @tailrec def loop(start: Int): Vector[String] =
      if start >= length then builder.result()
      else
        val comma = value.indexOf(TypeSeparator, start)
        val end   = if comma < 0 then length else comma
        val left  = trimLeft(start, end)
        val right = trimRight(end, left)
        if right > left then
          val entry = if left <= 0 && right >= length then value else value.substring(left, right)
          builder.addOne(entry).discard
        if comma < 0 then builder.result()
        else loop(comma + 1)

    loop(0)
