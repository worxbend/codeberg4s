package com.worxbend.codeberg4s.quota

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.client.WireDecode
import com.worxbend.codeberg4s.codec.Json
import com.worxbend.codeberg4s.core.Decode
import com.worxbend.codeberg4s.quota.wire.{
  QuotaInfoDto,
  QuotaUsedArtifactDto,
  QuotaUsedAttachmentDto,
  QuotaUsedPackageDto
}

/** The five quota response shapes, shared by the account (`/user/quota`) and organisation (`/orgs/{org}/quota`) routes,
  * which answer them identically. Every listing here is a bare JSON array, so element failures report at `$[n]`.
  */
private[codeberg4s] object QuotaDecoders:

  /** The quota report, with its nested `used` tree already flattened. */
  val info: Decode[QuotaInfo] =
    WireDecode.single(Json.decoder[QuotaInfoDto])(_.toDomain)

  /** The bare JSON boolean a quota check answers with.
    *
    * '''The whole body is the value.''' There is no object and no DTO: the spec types the `200` as
    * `{"type": "boolean"}`, and the body really is the literal `true` (the instance would accept the action) or `false`
    * (it would refuse it for quota reasons). A body that is neither becomes
    * [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] at `$`, like any other payload that does not fit.
    */
  val check: Decode[Boolean] =
    Json.decoder[Boolean]

  /** A bare array of artifact usage entries. */
  val artifacts: Decode[Vector[QuotaUsedArtifact]] =
    WireDecode.single(Json.decoder[Vector[QuotaUsedArtifactDto]])(QuotaUsedArtifactDto.toDomainAll(JsonPath.Root, _))

  /** A bare array of attachment usage entries. */
  val attachments: Decode[Vector[QuotaUsedAttachment]] =
    WireDecode.single(Json.decoder[Vector[QuotaUsedAttachmentDto]])(QuotaUsedAttachmentDto.toDomainAll(JsonPath.Root, _))

  /** A bare array of package usage entries. */
  val packages: Decode[Vector[QuotaUsedPackage]] =
    WireDecode.single(Json.decoder[Vector[QuotaUsedPackageDto]])(QuotaUsedPackageDto.toDomainAll(JsonPath.Root, _))
