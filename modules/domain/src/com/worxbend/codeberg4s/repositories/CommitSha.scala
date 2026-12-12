package com.worxbend.codeberg4s.repositories

import com.worxbend.codeberg4s.{TrimmedText, ValidationError, WireVocabulary}

/** A Git object identifier — a commit, a tree or a blob hash.
  *
  * Forgejo renders these as lowercase hexadecimal, and every endpoint that takes one puts it in a request path
  * (`/git/commits/{sha}`, `/git/blobs/{sha}`). A raw `String` would therefore be both a lie about the shape of the
  * value and a path-forging hazard, which is why this type validates rather than merely wrapping. See
  * `com.worxbend.codeberg4s.PathSegment` for the rest of that argument.
  *
  * Both hash algorithms Forgejo supports are accepted: SHA-1 renders as 40 characters and SHA-256 as 64. Abbreviated
  * ids are accepted down to four characters, because that is the shortest prefix Git itself will resolve.
  */
opaque type CommitSha = String

object CommitSha:

  /** The shortest abbreviation Git resolves, and therefore the shortest value accepted here. */
  val MinLength: Int = 4

  /** The length of a full SHA-256 object id, and therefore the longest value accepted here. */
  val MaxLength: Int = 64

  /** Parses an object id.
    *
    * Trims surrounding whitespace and normalises to lowercase, so two spellings of the same commit compare equal.
    * Rejects anything shorter than [[MinLength]] or longer than [[MaxLength]] characters, and anything containing a
    * character that is not a hexadecimal digit — which is also what makes the value safe as a path segment. A
    * non-whitespace control character is rejected rather than trimmed, even at either end.
    *
    * @return
    *   the normalised id, or a [[ValidationError]] on the `"commitSha"` field
    */
  def from(value: String): Either[ValidationError, CommitSha] =
    TrimmedText
      .rejectHardControl("commitSha", value)
      .flatMap: raw =>
        val trimmed = raw.trim
        if trimmed.length < MinLength || trimmed.length > MaxLength then
          Left(ValidationError("commitSha", s"must be between $MinLength and $MaxLength characters"))
        else if !trimmed.forall(isHexDigit) then Left(ValidationError("commitSha", "must be hexadecimal"))
        else Right(WireVocabulary.asciiLowerCase(trimmed))

  private def isHexDigit(char: Char): Boolean =
    (char >= '0' && char <= '9') ||
    (char >= 'a' && char <= 'f') ||
    (char >= 'A' && char <= 'F')

  extension (sha: CommitSha)

    /** The id as a lowercase hexadecimal string, ready to be used as one path segment. */
    def value: String = sha

    /** The seven-character prefix Forgejo and Git use when displaying a commit. Not unique; for display only. */
    def short: String = sha.take(7)
