package com.worxbend.codeberg4s.repositories.hooks.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, NestedMembers, Wire, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.repositories.hooks.{WikiCommit, WikiPage, WikiPageMeta}
import com.worxbend.codeberg4s.repositories.wire.GitIdentityDto
import com.worxbend.codeberg4s.repositories.{CommitSha, FileContent}

/** Forgejo's `WikiCommit` model — one revision of a wiki page.
  *
  * '''Derived from `spec/swagger.v1.json`, not from a capture'''; see [[WebhookDto]].
  *
  * ==The committer key is misspelled on the wire==
  *
  * The definition spells it `commiter`, with one `t`. That is not a transcription error in this file: it is what the
  * spec declares and what Forgejo sends, and it cannot be corrected upstream without breaking every existing client.
  * Rule 4 of [[com.worxbend.codeberg4s.codec.WireConventions]] says a wire spelling is written exactly once, so the
  * misspelling appears once, here, and the domain spells it
  * [[com.worxbend.codeberg4s.repositories.hooks.WikiCommit.committer]].
  */
final case class WikiCommitDto(
    sha: Option[String],
    author: Option[GitIdentityDto],
    committer: Option[GitIdentityDto],
    message: Option[String],
) extends WireModel[WikiCommit]:

  /** Converts to the domain, reporting failure paths relative to `at`.
    *
    * `sha` is required and goes through [[com.worxbend.codeberg4s.repositories.CommitSha.from]]: a revision that cannot
    * be named is one no caller can fetch, compare or report. A `sha` that is not an object id is refused at the same
    * place, which is what stops a value that could forge a path from reaching the domain.
    *
    * Only `sha` can fail: `author` and `committer` are infallible projections through
    * [[com.worxbend.codeberg4s.repositories.wire.GitIdentityDto.toDomain]]. The misspelled `commiter` key matters only
    * for reading; see [[WikiCommitDto.CommitterKey]].
    */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, WikiCommit] =
    Wire
      .validated(at, "sha", sha)(CommitSha.from)
      .map: identifier =>
        WikiCommit(
          sha       = identifier,
          author    = author.map(_.toDomain),
          committer = committer.map(_.toDomain),
          message   = message,
        )

object WikiCommitDto:

  /** The wire spelling of the committer key, misspelled by the API; see the class note. */
  val CommitterKey: String = "commiter"

  /** Reads a `WikiCommit` object. Absent and `null` are the same thing for every field; see
    * [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[WikiCommitDto] =
    JsonFields.reader(fromFields)

  /** Projects an already-decoded object, for the DTOs that embed this one. */
  def fromFields(fields: JsonFields): WikiCommitDto =
    WikiCommitDto(
      sha       = fields.text("sha"),
      author    = fields.nested("author").map(GitIdentityDto.fromFields),
      committer = fields.nested(CommitterKey).map(GitIdentityDto.fromFields),
      message   = fields.rawText("message"),
    )

/** Forgejo's `WikiPage` model — one wiki page with its content.
  *
  * '''Derived from `spec/swagger.v1.json`, not from a capture'''; see [[WebhookDto]].
  *
  * `content_base64` is the only property the spec annotates as base64, which is why it alone becomes a
  * [[com.worxbend.codeberg4s.repositories.FileContent]] while `sidebar` and `footer` are not decoded — a blank (empty
  * or whitespace-only) value is reported as absent, any other is returned as sent — see
  * [[com.worxbend.codeberg4s.repositories.hooks.WikiPage]] for that argument in full.
  */
final case class WikiPageDto(
    title: Option[String],
    contentBase64: Option[String],
    sidebar: Option[String],
    footer: Option[String],
    htmlUrl: Option[String],
    subUrl: Option[String],
    lastCommit: Option[WikiCommitDto],
    commitCount: Option[Long],
) extends WireModel[WikiPage]:

  /** Converts to the domain, reporting failure paths relative to `at`.
    *
    * `title` is required: it is what addresses the page on every other wiki route, so a page without one cannot be read
    * again, edited or deleted. Everything else is absence-tolerant.
    *
    * A `last_commit` that is present but does not convert fails the whole page at `at.field("last_commit")`, rather
    * than being silently dropped — an unreadable revision is evidence that the payload is not what this model
    * describes.
    */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, WikiPage] =
    for
      pageTitle <- Wire.required(at, WikiPageDto.TitleKey, title)
      revision  <- WikiPageDto.revision(at, lastCommit)
    yield WikiPage(
      title       = pageTitle,
      content     = contentBase64.map(FileContent.Base64.apply),
      sidebar     = sidebar,
      footer      = footer,
      htmlUrl     = htmlUrl,
      subUrl      = subUrl,
      lastCommit  = revision,
      commitCount = commitCount,
    )

object WikiPageDto:

  /** The wire key a page's base64 content arrives under. */
  val ContentKey: String = "content_base64"

  /** The wire key a page's most recent revision arrives under. */
  val LastCommitKey: String = "last_commit"

  private[wire] val TitleKey: String = "title"

  /** Reads a `WikiPage` object. Absent and `null` are the same thing for every field; see
    * [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[WikiPageDto] =
    JsonFields.reader(fromFields)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): WikiPageDto =
    WikiPageDto(
      title         = fields.text(TitleKey),
      contentBase64 = fields.rawText(ContentKey),
      sidebar       = fields.text("sidebar"),
      footer        = fields.text("footer"),
      htmlUrl       = fields.text("html_url"),
      subUrl        = fields.text("sub_url"),
      lastCommit    = fields.nested(LastCommitKey).map(WikiCommitDto.fromFields),
      commitCount   = fields.number("commit_count"),
    )

  /** Converts an embedded revision, reporting its failure at the enclosing model's `last_commit`. */
  private[wire] def revision(
      at: JsonPath,
      commit: Option[WikiCommitDto],
  ): Either[DecodeFailure, Option[WikiCommit]] =
    Wire.nestedModel(at, LastCommitKey, commit)

/** Forgejo's `WikiPageMetaData` model — one entry of the wiki page listing.
  *
  * '''Derived from `spec/swagger.v1.json`, not from a capture'''; see [[WebhookDto]]. It is [[WikiPageDto]] without the
  * body, the sidebar, the footer and the commit count, which is how listing a wiki avoids transferring every page's
  * text.
  */
final case class WikiPageMetaDto(
    title: Option[String],
    htmlUrl: Option[String],
    subUrl: Option[String],
    lastCommit: Option[WikiCommitDto],
) extends WireModel[WikiPageMeta]:

  /** Converts to the domain, reporting failure paths relative to `at`. `title` is required, for the reason
    * [[WikiPageDto.toDomainAt]] gives.
    */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, WikiPageMeta] =
    for
      pageTitle <- Wire.required(at, WikiPageDto.TitleKey, title)
      revision  <- WikiPageDto.revision(at, lastCommit)
    yield WikiPageMeta(title = pageTitle, htmlUrl = htmlUrl, subUrl = subUrl, lastCommit = revision)

object WikiPageMetaDto:

  /** Reads a `WikiPageMetaData` object. Absent and `null` are the same thing for every field; see
    * [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[WikiPageMetaDto] =
    JsonFields.reader(fromFields)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): WikiPageMetaDto =
    WikiPageMetaDto(
      title      = fields.text(WikiPageDto.TitleKey),
      htmlUrl    = fields.text("html_url"),
      subUrl     = fields.text("sub_url"),
      lastCommit = fields.nested(WikiPageDto.LastCommitKey).map(WikiCommitDto.fromFields),
    )

/** Forgejo's `WikiCommitList` model — the envelope the revision listing returns.
  *
  * '''This listing is not a bare array''', unlike the wiki page listing beside it: it answers
  * `{"commits": [...], "count": n}`. The elements are therefore reported at `$.commits[n]` and not at `$[n]`, which is
  * what [[WikiCommitListDto.EntriesKey]] exists to keep true in one place.
  *
  * The body's own `count` is read here as [[WikiCommitListDto.count]] and becomes the page's total when the response
  * carries no `X-Total-Count` header — Forgejo sends no `Link` header for this listing, so the total is what lets
  * [[com.worxbend.codeberg4s.core.Pages]].fromEnvelope offer a next page at all. The header wins when both are present.
  *
  * '''Derived from `spec/swagger.v1.json`, not from a capture'''; see [[WebhookDto]].
  */
final case class WikiCommitListDto(entries: Vector[WikiCommitDto], count: Option[Long])

object WikiCommitListDto:

  /** The wire key the revisions sit under. */
  val EntriesKey: String = "commits"

  /** Reads a `WikiCommitList` envelope. A missing or `null` `commits` key is an empty listing, not a failure. */
  given JsonDecoder[WikiCommitListDto] =
    JsonDecoder.envelopeOf[WikiCommitDto, WikiCommitListDto](EntriesKey)((fields, decoded) =>
      WikiCommitListDto(entries = decoded, count = fields.number("count"))
    )

  /** Validates only consumed array members, including embedded DTOs, before lenient projection. */
  @deprecated("Superseded by JsonDecoder.envelopeOf; retained for 0.1.x MiMa binary compatibility", "0.1.2")
  private[codeberg4s] def validateMembers(fields: JsonFields, at: JsonPath): Either[DecodeFailure, Unit] =
    NestedMembers.objectArray(fields, at, EntriesKey)
