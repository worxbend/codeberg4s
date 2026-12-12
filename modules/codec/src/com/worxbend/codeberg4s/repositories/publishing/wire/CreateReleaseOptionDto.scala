package com.worxbend.codeberg4s.repositories.publishing.wire

import com.worxbend.codeberg4s.repositories.publishing.{CreateRelease, EditRelease}

/** Forgejo's `CreateReleaseOption` request model — the body of `POST /repos/{owner}/{repo}/releases`.
  *
  * An object rather than a case class with a `Writer`, as every request model in this library is: a request body is
  * only ever '''written''', so a case class in between would have to be built and then rendered while the interesting
  * decision — which keys appear at all — stayed in the rendering.
  *
  * Derived from `spec/swagger.v1.json`; there is no golden capture of a release request, only of the response.
  *
  * '''Only what the caller set is emitted.''' `tag_name` is the one property the spec marks required and is always
  * present. The three flags are emitted only when `true`, because `false` is what Forgejo assumes and asserting a
  * default is not the same as staying quiet about it.
  */
private[codeberg4s] object CreateReleaseOptionDto:

  /** The wire key the release's tag is sent under; shared with [[EditReleaseOptionDto]]. */
  val TagNameKey: String = "tag_name"

  /** The wire key the commit-ish a new tag points at is sent under. */
  val TargetCommitishKey: String = "target_commitish"

  /** The wire key the release title is sent under. */
  val NameKey: String = "name"

  /** The wire key the release notes are sent under. */
  val BodyKey: String = "body"

  /** The wire key the draft flag is sent under. */
  val DraftKey: String = "draft"

  /** The wire key the prerelease flag is sent under. */
  val PrereleaseKey: String = "prerelease"

  /** The wire key the hide-archive-links flag is sent under. */
  val HideArchiveLinksKey: String = "hide_archive_links"

  /** Renders `command` as the JSON body to `POST`. */
  def render(command: CreateRelease): String =
    EditReleaseOptionDto.render(
      EditRelease(
        tagName           = Some(command.tagName),
        target            = command.target,
        name              = command.name,
        body              = command.body,
        isDraft           = Option.when(command.isDraft)(true),
        isPrerelease      = Option.when(command.isPrerelease)(true),
        hidesArchiveLinks = Option.when(command.hidesArchiveLinks)(true),
      )
    )
