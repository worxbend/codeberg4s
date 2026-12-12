package com.worxbend.codeberg4s.repositories.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.issues.wire.AttachmentDto
import com.worxbend.codeberg4s.repositories.ReleaseAsset

/** Forgejo's `Attachment` — one element of a release's `assets` array.
  *
  * @param id
  *   the `id` key
  * @param name
  *   the `name` key
  * @param size
  *   the `size` key, in bytes
  * @param downloadCount
  *   the `download_count` key
  * @param createdAt
  *   the `created_at` key as a raw string
  * @param uuid
  *   the `uuid` key
  * @param browserDownloadUrl
  *   the `browser_download_url` key
  * @param assetType
  *   the `type` key, renamed because `type` is a Scala keyword. Every asset in `golden/repository/releases-list.json`
  *   reports `attachment`, but the spec also allows `external`; the value is kept verbatim here, and the domain model
  *   drops it
  */
final case class ReleaseAssetDto(
    id: Option[Long],
    name: Option[String],
    size: Option[Long],
    downloadCount: Option[Long],
    createdAt: Option[String],
    uuid: Option[String],
    browserDownloadUrl: Option[String],
    assetType: Option[String],
) extends WireModel[ReleaseAsset]:

  /** Converts to the domain, reporting failure paths relative to `at`.
    *
    * Requires `id` and `name`: an attachment with neither an identity nor a file name cannot be shown or fetched. An
    * absent `size` or `download_count` becomes `0`.
    */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, ReleaseAsset] =
    AttachmentDto.convertAt(at, asAttachment, Right.apply): (identifier, fileName, byteSize, downloads, created) =>
      ReleaseAsset(
        id                 = identifier,
        name               = fileName,
        size               = byteSize,
        downloadCount      = downloads,
        createdAt          = created,
        uuid               = uuid,
        browserDownloadUrl = browserDownloadUrl,
      )

  private def asAttachment: AttachmentDto =
    AttachmentDto(
      id                 = id,
      name               = name,
      size               = size,
      downloadCount      = downloadCount,
      createdAt          = createdAt,
      uuid               = uuid,
      browserDownloadUrl = browserDownloadUrl,
      attachmentType     = assetType,
    )

object ReleaseAssetDto:

  /** Reads one element of an `assets` array. */
  given JsonDecoder[ReleaseAssetDto] =
    JsonFields.reader(fromFields)

  /** Projects an already-decoded object, for the release DTO that embeds these. */
  def fromFields(fields: JsonFields): ReleaseAssetDto =
    AttachmentDto.projectFields(fields)(ReleaseAssetDto.apply)
