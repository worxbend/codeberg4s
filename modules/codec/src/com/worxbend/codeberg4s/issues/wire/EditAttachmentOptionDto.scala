package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.issues.EditAttachment
import com.worxbend.codeberg4s.repositories.publishing.wire.EditAttachmentOptionsDto

/** Forgejo's `EditAttachmentOptions` request model — the body of `PATCH …/issues/{index}/assets/{attachment_id}` and of
  * the matching comment route.
  *
  * An object rather than a case class, for the reason [[CreateIssueOptionDto]] gives. Derived from
  * `spec/swagger.v1.json`; no golden capture of this request exists. Keeps [[EditAttachment]] separate from
  * [[com.worxbend.codeberg4s.repositories.publishing.EditAsset]], while delegating field rendering to
  * [[com.worxbend.codeberg4s.repositories.publishing.wire.EditAttachmentOptionsDto.renderFields]] so the `name` and
  * `browser_download_url` assembly is written once.
  *
  * '''`browser_download_url` must not appear unasked.''' The spec notes it may only be set on an attachment of the
  * external kind, so emitting it by default would turn every rename of an ordinary uploaded attachment into a rejected
  * request.
  */
private[codeberg4s] object EditAttachmentOptionDto:

  /** Renders `command` as the JSON body to `PATCH`; `{}` when it changes nothing. */
  def render(command: EditAttachment): String =
    EditAttachmentOptionsDto.renderFields(command.name, command.browserDownloadUrl)
