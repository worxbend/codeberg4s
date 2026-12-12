package com.worxbend.codeberg4s.repositories.publishing.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue}
import com.worxbend.codeberg4s.repositories.publishing.EditAsset
import com.worxbend.codeberg4s.syntax.discard

import scala.collection.immutable.VectorBuilder

/** Forgejo's `EditAttachmentOptions` request model — the body of
  * `PATCH /repos/{owner}/{repo}/releases/{id}/assets/{attachment_id}`.
  *
  * An object rather than a case class, for the reason [[CreateReleaseOptionDto]] gives. Derived from
  * `spec/swagger.v1.json`; no golden capture of this request exists.
  *
  * '''Only what the caller set is emitted.''' `browser_download_url` in particular must not appear unasked: the spec
  * notes it may only be set on an attachment of the external kind, so sending it by default would turn every rename of
  * an ordinary uploaded attachment into a rejected request.
  */
private[codeberg4s] object EditAttachmentOptionsDto:

  /** The wire key of the attachment's filename, shared with
    * [[com.worxbend.codeberg4s.issues.wire.EditAttachmentOptionDto]].
    */
  val NameKey: String = "name"

  /** The wire key of an external attachment's download URL, shared with
    * [[com.worxbend.codeberg4s.issues.wire.EditAttachmentOptionDto]].
    */
  val BrowserDownloadUrlKey: String = "browser_download_url"

  /** Renders `command` as the JSON body to `PATCH`. */
  def render(command: EditAsset): String =
    renderFields(command.name, command.browserDownloadUrl)

  /** Renders the `name` and `browser_download_url` fields of Forgejo's `EditAttachmentOptions` body. */
  private[codeberg4s] def renderFields(name: Option[String], browserDownloadUrl: Option[String]): String =
    val builder          = VectorBuilder[(String, JsonValue)]()
    name.foreach(fileName          => builder.addOne(NameKey -> JsonValue.Str(fileName)).discard)
    browserDownloadUrl.foreach(url => builder.addOne(BrowserDownloadUrlKey -> JsonValue.Str(url)).discard)
    Json.render(JsonValue.Obj(builder.result()))
