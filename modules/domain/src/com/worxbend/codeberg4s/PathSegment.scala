package com.worxbend.codeberg4s

import scala.annotation.tailrec

/** Validation shared by every identifier that becomes part of a URI path.
  *
  * This is a security boundary, not a convenience: an identifier such as [[com.worxbend.codeberg4s.Owner]] or
  * [[com.worxbend.codeberg4s.users.Username]] is interpolated into a request path, so a value containing `/` would let
  * a caller reach an endpoint the API surface never offered, and a control character would corrupt the request line.
  * Both are rejected here, once, rather than at each call site — rejected, not repaired: surrounding whitespace is
  * trimmed away, but a control character makes the whole value a `Left` even when it sits where the trim would have
  * removed it, because handing back a silently rewritten identifier is worse than refusing the one that was passed in.
  *
  * '''It lives in the root package so that "once" is true.''' The rule used to sit in
  * `com.worxbend.codeberg4s.repositories` and be visible only there, which meant the three identifiers outside that
  * package — [[com.worxbend.codeberg4s.users.Username]], [[com.worxbend.codeberg4s.organizations.OrgName]] and
  * [[com.worxbend.codeberg4s.users.social.AccessTokenName]] — spelled the same four checks out inline. Four copies of a
  * security rule is four places to forget the next clause, which is exactly what happened: the traversal check reached
  * `segmented` and not the copies. A rule that every package can reach cannot drift that way.
  *
  * [[from]] is for an identifier that must occupy exactly one segment. [[segmented]] is for the two that legitimately
  * span several — [[com.worxbend.codeberg4s.repositories.BranchName]] and
  * [[com.worxbend.codeberg4s.repositories.ContentPath]], whose routes Forgejo matches with a wildcard. Both reject the
  * traversal segments `.` and `..`: they carry no slash, so a slash rule alone never sees them, and they survive
  * percent-encoding untouched, so one would reach the request path as a dot segment rather than as a name.
  */
private[codeberg4s] object PathSegment:

  /** Trims `value` and accepts it only if it can stand alone as one path segment.
    *
    * Rejects an empty or blank value, a value containing `/`, a value containing any control character, and the
    * traversal segments `.` and `..`.
    *
    * @param field
    *   the field name to report in a [[ValidationError]]
    */
  def from(field: String, value: String): Either[ValidationError, String] =
    TrimmedText.nonBlank(field, value).flatMap(fromTrimmed(field, _))

  private def fromTrimmed(field: String, trimmed: String): Either[ValidationError, String] =
    if trimmed.contains('/') then Left(ValidationError(field, "must not contain a slash"))
    else
      TrimmedText
        .rejectControl(field, trimmed)
        .flatMap(rejectTraversal(field, _))

  /** Trims `value` and accepts it only if every `/`-separated part can stand alone as one path segment.
    *
    * Rejects an empty or blank value, any control character, a leading or trailing `/`, an empty segment such as the
    * middle of `a//b`, and a `.` or `..` segment. The last of those is the one that matters: `..` survives
    * percent-encoding untouched, so a value carrying it would walk out of the route it was meant for.
    *
    * @param field
    *   the field name to report in a [[ValidationError]]
    */
  def segmented(field: String, value: String): Either[ValidationError, String] =
    TrimmedText.nonBlank(field, value).flatMap(segmentedChecked(field, _))

  /** Validates a wire filename without trimming or folding whitespace-only names into absence. */
  def segmentedExact(field: String, value: String): Either[ValidationError, String] =
    segmentedChecked(field, value)

  /** Applies the multi-segment rules to `candidate` as given; the caller decides whether it was trimmed first. */
  private def segmentedChecked(field: String, candidate: String): Either[ValidationError, String] =
    if candidate.isEmpty then Left(ValidationError(field, "must not be blank"))
    else TrimmedText.rejectControl(field, candidate).flatMap(segmentedParts(field, _))

  /** The slash and segment rules of [[segmentedChecked]], applied once the value is known to be control-free. */
  private def segmentedParts(field: String, candidate: String): Either[ValidationError, String] =
    if candidate.startsWith("/") || candidate.endsWith("/") then
      Left(ValidationError(field, "must not start or end with a slash"))
    else if candidate.contains("//") then Left(ValidationError(field, "must not contain an empty segment"))
    else if hasTraversalSegment(candidate) then Left(ValidationError(field, "must not contain a '.' or '..' segment"))
    else Right(candidate)

  /** Whether any `/`-separated segment of `candidate` is `.` or `..`. */
  private[codeberg4s] def hasTraversalSegment(candidate: String): Boolean =
    val length = candidate.length

    def isDot(char: Char): Boolean =
      char match
        case '.' => true
        case _   => false

    @tailrec def loop(start: Int): Boolean =
      if start >= length then false
      else
        val slash = candidate.indexOf('/', start)
        val end   = if slash < 0 then length else slash
        val size  = end - start
        val dot   =
          size match
            case 1 => isDot(candidate.charAt(start))
            case 2 => isDot(candidate.charAt(start)) && isDot(candidate.charAt(start + 1))
            case _ => false
        if dot then true
        else if slash < 0 then false
        else loop(slash + 1)

    loop(0)

  /** Accepts `token` unless it is the traversal segment `.` or `..`, which every single-segment rule rejects. */
  private[codeberg4s] def rejectTraversal(field: String, token: String): Either[ValidationError, String] =
    if isTraversal(token) then Left(ValidationError(field, "must not be '.' or '..'"))
    else Right(token)

  /** Splits `value` on `/` without regex or array allocation, fast-pathing slash-free values. */
  private[codeberg4s] def split(value: String): List[String] =
    val lastSlash = value.lastIndexOf('/')
    if lastSlash < 0 then value :: Nil
    else
      @tailrec def loop(end: Int, slash: Int, acc: List[String]): List[String] =
        if slash < 0 then value.substring(0, end) :: acc
        else loop(slash, value.lastIndexOf('/', slash - 1), value.substring(slash + 1, end) :: acc)

      loop(value.length, lastSlash, Nil)

  /** Whether `segment` is `.` or `..`: the one traversal predicate, shared by every path-bound validator. */
  private[codeberg4s] def isTraversal(segment: String): Boolean =
    segment match
      case "." | ".." => true
      case _ => false
