package com.worxbend.codeberg4s

import scala.util.Try

import java.util.Base64

/** An avatar image, already in the encoding the three avatar endpoints want.
  *
  * One type serves `POST /user/avatar`, `POST /orgs/{org}/avatar` and `POST /repos/{owner}/{repo}/avatar`. The first
  * two take `UpdateUserAvatarOption` and the third `UpdateRepoAvatarOption`, and `spec/swagger.v1.json` declares both
  * as an object with a single `image` property whose description reads "image must be base64 encoded". Two spec models
  * with one property each of the same meaning are one domain type, not two: this library used to carry a second
  * `AvatarImage` beside the repository commands, with a looser constructor, and `docs/LEDGER.md` calls a forked copy of
  * a shared model a review-blocking defect. It lives in the root package for the reason [[PathSegment]] does — so that
  * `users`, `organizations` and `repositories` can all reach it without one of them owning it.
  *
  * ==These endpoints are JSON, not multipart, and that is worth stating==
  *
  * Release assets are `multipart/form-data`, which is why [[com.worxbend.codeberg4s.core.RequestBody.Multipart]] exists
  * at all. The avatars are not: each is an ordinary [[com.worxbend.codeberg4s.core.RequestBody.Json]] carrying one
  * string, and a caller who reaches for a multipart upload is looking at the wrong endpoint.
  *
  * ==Two ways in, because callers arrive from two directions==
  *
  * [[AvatarImage.ofBytes]] takes the file a caller read from disk and encodes it, which is the common case and cannot
  * fail. [[AvatarImage.ofBase64]] takes a value that is already encoded — copied out of a data URI, or read from a
  * configuration file — and validates it, because a body carrying text that is not base64 is rejected by Forgejo with a
  * status a caller then has to interpret.
  *
  * '''No image format or size is checked here.''' Which types an instance accepts and how large an avatar may be are
  * deployment settings, and a limit this library invented would be one a caller could not raise; both arrive as a
  * `4xx`.
  *
  * The encoding is the standard base64 alphabet with padding, which is what `encoding/base64`'s `StdEncoding` — the
  * decoder Forgejo uses — expects. It is not the URL-safe alphabet.
  */
opaque type AvatarImage = String

object AvatarImage:

  private val Field: String = "avatarImage"

  /** The image bytes, encoded with the standard base64 alphabet.
    *
    * Total: every byte sequence has a base64 rendering, including the empty one — an empty image is something Forgejo
    * gets to reject, not something this library decides is impossible.
    */
  def ofBytes(bytes: Array[Byte]): AvatarImage =
    Base64.getEncoder.encodeToString(bytes)

  /** Accepts a value that is already base64.
    *
    * Trims padding whitespace, because an encoded blob copied out of a file routinely carries a trailing newline, and
    * rejects any other control character, even at either end, rather than trimming it away. Rejects an empty or blank
    * value, and rejects text that the standard base64 decoder will not read — which is the whole point of this
    * constructor, since the alternative is discovering it from a `4xx`.
    *
    * '''Line breaks inside the value are rejected.''' The value is held and sent exactly as given, and this constructor
    * accepts only the unwrapped standard alphabet. A caller with MIME-wrapped input should strip the line breaks first,
    * or decode it and use [[ofBytes]].
    *
    * @return
    *   the image, or a [[ValidationError]] on the `"avatarImage"` field
    */
  def ofBase64(value: String): Either[ValidationError, AvatarImage] =
    TrimmedText
      .nonBlank(Field, value)
      .flatMap: trimmed =>
        if isBase64(trimmed) then Right(trimmed)
        else Left(ValidationError(Field, "must be standard base64 with padding"))

  extension (image: AvatarImage)

    /** The encoded image, ready to be rendered into the `image` property of the request body. */
    def base64: String = image

  /** Whether `value` is standard base64 with the padding Forgejo's `StdEncoding` requires.
    *
    * `java.util.Base64.getDecoder` treats `=` as optional, so a length that is not a multiple of four — a final quantum
    * written without its `=` — is rejected before the decoder runs. A full three-byte group is four alphabet characters
    * and has no `=`; that form is padding of length zero and is accepted.
    */
  private def isBase64(value: String): Boolean =
    value.length % 4 match
      case 0 => Try(Base64.getDecoder.decode(value)).isSuccess
      case _ => false
