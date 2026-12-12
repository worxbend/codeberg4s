package com.worxbend.codeberg4s.quota.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.quota.{AttachmentContainer, QuotaUsedArtifact, QuotaUsedAttachment, QuotaUsedPackage}

/** Shared wire keys across the three quota-usage DTOs in this file. */
private object QuotaUsedWire:
  val NameKey: String    = "name"
  val SizeKey: String    = "size"
  val HtmlUrlKey: String = "html_url"

/** Forgejo's `QuotaUsedArtifact` model — one artifact counting towards a quota.
  *
  * '''Derived from `spec/swagger.v1.json`, not from captured responses''' — see
  * [[com.worxbend.codeberg4s.quota.QuotaInfo]] for why no quota fixture exists. The organisation and account listings
  * answer the same three models, so they are read here once for both.
  *
  * ==Nothing in these three listings is required, and that is a deliberate reading==
  *
  * None of the quota usage models carries an identifier: they answer "what is taking up space", not "which object is
  * this". There is therefore no field whose absence would leave a value nobody can use, so every conversion in this
  * file succeeds and a sparse element arrives as a sparse element. The alternative — requiring `name`, say — would fail
  * a whole page of a diagnostic listing over one entry the instance described poorly, which is the wrong trade for a
  * report a caller is reading to find out why they are over quota.
  *
  * That is also why these models' conversions are total: a path exists to say where a conversion failed, and none of
  * these can fail today. They extend [[com.worxbend.codeberg4s.codec.WireModel]] with a total `toDomainAt(at)` so list
  * decoders can share [[com.worxbend.codeberg4s.codec.WireModel.all]] while preserving binary compatibility on
  * `toDomain` and `toDomainAll`.
  *
  * ==`size` is bytes and `type` is a keyword==
  *
  * `size` is `format: int64` on all three and is carried as a `Long` without scaling. `QuotaUsedPackage.type` becomes
  * `packageType` in Scala, because `type` is a keyword; the wire spelling stays `type` and is written exactly once, in
  * [[QuotaUsedPackageDto.fromFields]].
  */
final case class QuotaUsedArtifactDto(name: Option[String], size: Option[Long], htmlUrl: Option[String])
    extends WireModel[QuotaUsedArtifact]:

  /** Converts to the domain, reporting failure paths relative to `at`. Cannot fail; see the class note. */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, QuotaUsedArtifact] =
    Right(QuotaUsedArtifact(name = name, sizeBytes = size, htmlUrl = htmlUrl))

object QuotaUsedArtifactDto:

  /** Reads a `QuotaUsedArtifact` object. Absent and `null` are the same thing for every field; see
    * [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[QuotaUsedArtifactDto] =
    JsonFields.reader(fromFields)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): QuotaUsedArtifactDto =
    QuotaUsedArtifactDto(
      name    = fields.text(QuotaUsedWire.NameKey),
      size    = fields.number(QuotaUsedWire.SizeKey),
      htmlUrl = fields.text(QuotaUsedWire.HtmlUrlKey),
    )

  /** Converts a decoded array, ready to report the position of an element that ever starts being able to fail. */
  def toDomainAll(
      base: JsonPath,
      dtos: Vector[QuotaUsedArtifactDto],
  ): Either[DecodeFailure, Vector[QuotaUsedArtifact]] =
    WireModel.all(base, dtos)

/** Forgejo's `QuotaUsedAttachment` model — one attachment counting towards a quota.
  *
  * '''Derived from `spec/swagger.v1.json`, not from a capture'''; see [[QuotaInfoDto]], and see
  * [[QuotaUsedArtifactDto]] for why nothing here is required.
  *
  * `contained_in` is declared inline in the spec rather than as a named definition, so there is no DTO for it: its two
  * links are lifted to the top level of this DTO and folded back into
  * [[com.worxbend.codeberg4s.quota.AttachmentContainer]] on the way into the domain. The container is reported as
  * absent when it carried neither link, so a caller holding one is holding at least one URL.
  */
final case class QuotaUsedAttachmentDto(
    name: Option[String],
    size: Option[Long],
    apiUrl: Option[String],
    containedInApiUrl: Option[String],
    containedInHtmlUrl: Option[String],
) extends WireModel[QuotaUsedAttachment]:

  /** Converts to the domain, reporting failure paths relative to `at`. Cannot fail; see [[QuotaUsedArtifactDto]]. */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, QuotaUsedAttachment] =
    Right(
      QuotaUsedAttachment(
        name        = name,
        sizeBytes   = size,
        apiUrl      = apiUrl,
        containedIn = container,
      )
    )

  /** The containing object, absent when the payload named neither of its two links. */
  private def container: Option[AttachmentContainer] =
    Option.when(containedInApiUrl.isDefined || containedInHtmlUrl.isDefined)(
      AttachmentContainer(apiUrl = containedInApiUrl, htmlUrl = containedInHtmlUrl)
    )

object QuotaUsedAttachmentDto:

  /** The wire key of the object describing where an attachment hangs. */
  val ContainedInKey: String = "contained_in"

  /** Reads a `QuotaUsedAttachment` object. */
  given JsonDecoder[QuotaUsedAttachmentDto] =
    JsonFields.reader(fromFields)

  /** Projects an already-decoded object, lifting the two `contained_in` links to the top level. */
  def fromFields(fields: JsonFields): QuotaUsedAttachmentDto =
    val container = fields.nested(ContainedInKey).getOrElse(JsonFields.Empty)

    QuotaUsedAttachmentDto(
      name               = fields.text(QuotaUsedWire.NameKey),
      size               = fields.number(QuotaUsedWire.SizeKey),
      apiUrl             = fields.text("api_url"),
      containedInApiUrl  = container.text("api_url"),
      containedInHtmlUrl = container.text(QuotaUsedWire.HtmlUrlKey),
    )

  /** Converts a decoded array; see [[QuotaUsedArtifactDto.toDomainAll]]. */
  def toDomainAll(
      base: JsonPath,
      dtos: Vector[QuotaUsedAttachmentDto],
  ): Either[DecodeFailure, Vector[QuotaUsedAttachment]] =
    WireModel.all(base, dtos)

/** Forgejo's `QuotaUsedPackage` model — one package version counting towards a quota.
  *
  * '''Derived from `spec/swagger.v1.json`, not from a capture'''; see [[QuotaInfoDto]], and see
  * [[QuotaUsedArtifactDto]] for why nothing here is required.
  */
final case class QuotaUsedPackageDto(
    name: Option[String],
    version: Option[String],
    packageType: Option[String],
    size: Option[Long],
    htmlUrl: Option[String],
) extends WireModel[QuotaUsedPackage]:

  /** Converts to the domain, reporting failure paths relative to `at`. Cannot fail; see [[QuotaUsedArtifactDto]]. */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, QuotaUsedPackage] =
    Right(
      QuotaUsedPackage(
        name        = name,
        version     = version,
        packageType = packageType,
        sizeBytes   = size,
        htmlUrl     = htmlUrl,
      )
    )

object QuotaUsedPackageDto:

  /** Reads a `QuotaUsedPackage` object. */
  given JsonDecoder[QuotaUsedPackageDto] =
    JsonFields.reader(fromFields)

  /** Projects an already-decoded object. The wire spelling `type` is written here and nowhere else. */
  def fromFields(fields: JsonFields): QuotaUsedPackageDto =
    QuotaUsedPackageDto(
      name        = fields.text(QuotaUsedWire.NameKey),
      version     = fields.text("version"),
      packageType = fields.text("type"),
      size        = fields.number(QuotaUsedWire.SizeKey),
      htmlUrl     = fields.text(QuotaUsedWire.HtmlUrlKey),
    )

  /** Converts a decoded array; see [[QuotaUsedArtifactDto.toDomainAll]]. */
  def toDomainAll(
      base: JsonPath,
      dtos: Vector[QuotaUsedPackageDto],
  ): Either[DecodeFailure, Vector[QuotaUsedPackage]] =
    WireModel.all(base, dtos)
