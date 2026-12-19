package com.worxbend.codeberg4s.repositories

import com.worxbend.codeberg4s.{PathSegment, SegmentLiteral, ValidationError}

/** The name of a Git tag — `v16.0.2` on `golden/repository/tags-list.json`.
  *
  * A tag name is a ref name that may contain `/` (`release/2026-08`), and Forgejo puts it in a request path
  * (`/repos/{owner}/{repo}/tags/{tag}`, `/releases/tags/{tag}`). It applies standard segmented [[PathSegment]] rules
  * and decomposition without the extra colon (`:`) rejection that [[BranchName]] enforces for
  * [[com.worxbend.codeberg4s.pulls.PullRequestHead.crossRepository]].
  */
opaque type TagName = String

object TagName:

  /** Parses a tag name.
    *
    * Trims surrounding whitespace. Rejects a blank name, a control character, a leading or trailing `/`, an empty
    * segment, and a `.` or `..` segment.
    *
    * @return
    *   the trimmed name, or a [[ValidationError]] on the `"tag"` field
    */
  def from(value: String): Either[ValidationError, TagName] =
    PathSegment.segmented("tag", value)

  /** Builds a tag name from a string literal, checked while the code compiles.
    *
    * `TagName("...")` '''is''' the tag name, with no `Either` to unwrap: a literal is either valid or it is not, and an
    * invalid one is a compile error pointing at the literal itself. The rules are [[from]]'s, minus the trim —
    * surrounding whitespace is refused rather than removed. See [[com.worxbend.codeberg4s.SegmentLiteral]], and use
    * [[from]] for a value known only at run time.
    */
  inline def apply[V <: String & Singleton](inline value: V): TagName =
    SegmentLiteral.segmented("tag", value)

  extension (tag: TagName)

    /** The name as Forgejo spells it. */
    def value: String = tag

    /** The name split on `/`, for appending to a request path one segment at a time. */
    def segments: List[String] = PathSegment.split(tag)
