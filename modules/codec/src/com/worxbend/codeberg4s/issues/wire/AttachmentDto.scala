package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, Timestamps, Wire, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.issues.{AttachmentId, AttachmentKind, IssueAttachment}
import com.worxbend.codeberg4s.{JsonPath, ValidationError}

import java.time.Instant

/** Forgejo's `Attachment` model, field for field — the response of all ten attachment endpoints in this group.
  *
  * '''Derived from `spec/swagger.v1.json`''', cross-checked against the one captured attachment (issue #2964 in
  * `golden/issue/list-open.json`); `assets` is `[]` on the other twelve captured issues and on both captured comments.
  * All eight declared properties are represented, and every one of them is optional here per the rule `docs/HAZARDS.md`
  * §1 states for the whole API — the spec declares no `required` on this model, so an absent key and a JSON `null` are
  * the same thing.
  *
  * `type` stays a raw string here and is folded into [[com.worxbend.codeberg4s.issues.AttachmentKind]] during
  * conversion, which is total and never fails.
  */
final case class AttachmentDto(
    id: Option[Long],
    name: Option[String],
    size: Option[Long],
    downloadCount: Option[Long],
    createdAt: Option[String],
    uuid: Option[String],
    browserDownloadUrl: Option[String],
    attachmentType: Option[String],
) extends WireModel[IssueAttachment]:

  /** Converts to the domain, reporting failure paths relative to `at`.
    *
    * Two things are required: `id`, which is the only way to address the attachment again and which goes through
    * [[com.worxbend.codeberg4s.issues.AttachmentId.from]] so a non-positive value is reported here rather than turning
    * into a request for `/assets/0`; and `name`, because an attachment with no file name cannot be shown.
    *
    * `size` and `download_count` default to `0` when absent, which is not the same as an empty file — see
    * [[com.worxbend.codeberg4s.issues.IssueAttachment.size]]. `type` is '''lenient''': a word this library has not
    * heard of becomes [[com.worxbend.codeberg4s.issues.AttachmentKind.Other]] rather than failing the attachment.
    */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, IssueAttachment] =
    AttachmentDto.convertAt(at, id, name, size, downloadCount, createdAt, AttachmentId.from):
      (identifier, fileName, byteSize, downloads, created) =>
        IssueAttachment(
          id                 = identifier,
          name               = fileName,
          size               = byteSize,
          downloadCount      = downloads,
          kind               = attachmentType.map(AttachmentKind.from),
          uuid               = uuid,
          browserDownloadUrl = browserDownloadUrl,
          createdAt          = created,
        )

object AttachmentDto:

  /** Reads an `Attachment` object. Absent and `null` are the same thing for every field; see
    * [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[AttachmentDto] =
    JsonFields.reader(fromFields)

  /** Projects an already-decoded object. Separate from the reader so that a DTO embedding an attachment array reuses
    * the field spellings rather than repeating them.
    */
  def fromFields(fields: JsonFields): AttachmentDto =
    projectFields(fields)(AttachmentDto.apply)

  /** Shared wire-fields projection for Forgejo's `Attachment` model, reused by
    * [[com.worxbend.codeberg4s.repositories.wire.ReleaseAssetDto]].
    */
  private[codeberg4s] def projectFields[D](fields: JsonFields)(
      build: (
          Option[Long],
          Option[String],
          Option[Long],
          Option[Long],
          Option[String],
          Option[String],
          Option[String],
          Option[String],
      ) => D
  ): D =
    build(
      fields.number("id"),
      fields.text("name"),
      fields.number("size"),
      fields.number("download_count"),
      fields.text("created_at"),
      fields.text("uuid"),
      fields.text("browser_download_url"),
      fields.text("type"),
    )

  /** Shared `wire -> domain` conversion for Forgejo's `Attachment` model, parameterised over `id` validation. */
  private[codeberg4s] def convertAt[I, A](
      at: JsonPath,
      id: Option[Long],
      name: Option[String],
      size: Option[Long],
      downloadCount: Option[Long],
      createdAt: Option[String],
      validateId: Long => Either[ValidationError, I],
  )(build: (I, String, Long, Long, Option[Instant]) => A): Either[DecodeFailure, A] =
    for
      identifier <- Wire.validated(at, "id", id)(validateId)
      fileName   <- Wire.required(at, "name", name)
    yield build(
      identifier,
      fileName,
      size.getOrElse(0L),
      downloadCount.getOrElse(0L),
      Timestamps.parseOptional(createdAt),
    )
