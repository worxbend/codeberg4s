package com.worxbend.codeberg4s.repositories.gitdata

import com.worxbend.codeberg4s.{PathSegment, ValidationError}

/** The `basehead` path parameter of `GET /repos/{owner}/{repo}/compare/{basehead}` — two refs joined by `...`.
  *
  * Forgejo spells a comparison as one path parameter, `base...head`, and matches it with a wildcard because either half
  * may itself contain `/`. `main...renovate/deps` is three URI segments (`main...renovate`, `deps`) and not one, which
  * is why this is an opaque type over the joined string with a [[segments]] accessor rather than a pair of refs the
  * request builder would have to re-join. See [[RefName]] for the same argument in more detail.
  *
  * The separator is `...`, three dots, which is Git's symmetric-difference spelling and the only one this endpoint
  * accepts. Nothing here rewrites `..` into `...`: a caller who wrote the wrong separator gets a `404` from the
  * instance rather than a silently different comparison.
  */
opaque type CompareRange = String

object CompareRange:

  /** The separator Forgejo puts between the two refs. */
  val Separator: String = "..."

  /** The comparison from `base` to `head`.
    *
    * '''Cannot fail.''' Both halves are already valid multi-segment paths, and joining two of them with `...` can
    * introduce neither an empty segment nor a `.`/`..` segment: the last segment of `base` and the first of `head` are
    * both non-empty, so the segment they fuse into is at least five characters long.
    */
  def between(base: RefName, head: RefName): CompareRange =
    s"${base.value}$Separator${head.value}"

  /** Parses a `basehead` a caller already holds as one string, for example one copied out of a browser URL.
    *
    * Trims surrounding whitespace. Rejects anything [[RefName]] rejects — a blank value, a control character, a leading
    * or trailing `/`, an empty segment, a `.` or `..` segment — and additionally rejects a value that cannot be split
    * at some `...` into a base and a head that are each a valid ref path. So `a.../b` and `a/...b` are rejected: their
    * only split leaves a half that starts or ends with `/`, a value [[between]] can never build.
    *
    * @return
    *   the trimmed range, or a [[ValidationError]] on the `"basehead"` field
    */
  def from(value: String): Either[ValidationError, CompareRange] =
    PathSegment
      .segmented("basehead", value)
      .filterOrElse(joinsTwoRefs, ValidationError("basehead", s"must join two refs with '$Separator'"))

  /** True when some [[Separator]] in `value` has a valid ref path on each side, neither starting nor ending with `/`.
    *
    * Every occurrence is tried, not only the first, because a ref may itself contain `...`: [[between]] builds
    * `x/...y...z` from `x/...y` and `z`, and splitting it at the first `...` would leave the base `x/`.
    */
  private def joinsTwoRefs(value: String): Boolean =
    separatorIndices(value).exists: at =>
      isRefPath(value.substring(0, at)) && isRefPath(value.substring(at + Separator.length))

  /** The index of every [[Separator]] occurrence in `value`, overlapping ones included. */
  private def separatorIndices(value: String): Iterator[Int] =
    Iterator.iterate(value.indexOf(Separator))(at => value.indexOf(Separator, at + 1)).takeWhile(_ >= 0)

  /** True when `half` is a valid multi-segment path as given; an empty half is not one. */
  private def isRefPath(half: String): Boolean =
    PathSegment.segmentedExact("basehead", half).isRight

  extension (range: CompareRange)

    /** The range as Forgejo spells it, `base...head`. */
    def value: String = range

    /** The range split on `/`, for appending to a request path one segment at a time. */
    def segments: List[String] = range.split('/').toList
