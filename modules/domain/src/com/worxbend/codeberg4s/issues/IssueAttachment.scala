package com.worxbend.codeberg4s.issues

import java.time.Instant

/** A file attached to an issue or to a comment.
  *
  * '''Derived from `spec/swagger.v1.json`, confirmed once by a captured response.''' Forgejo's `Attachment` model is
  * what all ten attachment endpoints in this group return. One captured issue (#2964 in `golden/issue/list-open.json`)
  * carries one attachment, which confirms the eight-field shape and the `attachment` spelling of `type`. The `external`
  * kind and the nullability treatment are still the spec read literally under the conservative rule `docs/HAZARDS.md`
  * §1 states for the whole API.
  *
  * Forgejo uses this same model for a release asset, which `com.worxbend.codeberg4s.repositories.ReleaseAsset` already
  * covers. The two are '''not''' merged: that one is owned by the publishing group per `docs/LEDGER.md`, it is
  * addressed by a different identifier type, and it does not carry [[kind]]. Sharing a model across two ownership
  * boundaries to save a dozen lines would make either group's next field the other group's problem.
  *
  * ==Reading the bytes==
  *
  * This library returns metadata only. [[browserDownloadUrl]] is the supported route to the content: hand it to an HTTP
  * client that can stream. Nothing here downloads. That was once a limitation of the response type, which carried text
  * and so could not carry a file; it is now a decision, since a response body is bytes.
  *
  * '''The URL is the instance's own only when [[kind]] is `Some(AttachmentKind.Uploaded)`.''' For
  * [[AttachmentKind.External]], [[AttachmentKind.Other]] or `None` it is set by whoever can edit the attachment and may
  * point at any host, so it must never be fetched with the client's API credentials. Unlike
  * `com.worxbend.codeberg4s.repositories.actions.ActionArtifact.archiveDownloadUrl`, which is always instance-hosted,
  * send credentials only to a URL whose scheme and authority match the configured base URI.
  *
  * @param id
  *   the instance-wide identifier, and the only way to address the attachment again; see [[AttachmentId]]
  * @param name
  *   the stored file name
  * @param size
  *   the size in bytes as the instance reports it; `0` when it did not say, which is not the same as an empty file
  * @param downloadCount
  *   how many times the instance has served it; `0` when it did not say
  * @param kind
  *   whether the bytes are on the instance or elsewhere; see [[AttachmentKind]]
  * @param uuid
  *   the opaque identifier Forgejo puts in the download URL, absent when it did not send one
  * @param browserDownloadUrl
  *   where a browser — or a streaming HTTP client — fetches the content; on the instance only when [[kind]] is
  *   `Some(AttachmentKind.Uploaded)`, otherwise any host, so never send API credentials to it unless its scheme and
  *   authority match the configured base URI
  * @param createdAt
  *   when the attachment was uploaded
  */
final case class IssueAttachment private[codeberg4s] (
    id: AttachmentId,
    name: String,
    size: Long,
    downloadCount: Long,
    kind: Option[AttachmentKind],
    uuid: Option[String],
    browserDownloadUrl: Option[String],
    createdAt: Option[Instant],
)
