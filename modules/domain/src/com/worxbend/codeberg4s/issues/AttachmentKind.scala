package com.worxbend.codeberg4s.issues

import com.worxbend.codeberg4s.WireVocabulary

/** Whether an [[IssueAttachment]]'s bytes live on the instance or somewhere else.
  *
  * Derived from `spec/swagger.v1.json`: `Attachment.type` is the one field of that model the spec constrains with an
  * `enum`, and it declares exactly two values, `attachment` and `external`. The `attachment` spelling is captured once
  * (issue #2964 in `golden/issue/list-open.json`); `external` is the spec read literally, with no capture behind it.
  *
  * A third case exists on purpose. Forgejo may add a kind, and a caller who has already shipped must not lose an
  * attachment listing over a word this library has not heard of; [[AttachmentKind.Other]] carries that word verbatim so
  * it can be logged or matched on.
  */
enum AttachmentKind:

  /** The instance stores the bytes and serves them from [[IssueAttachment.browserDownloadUrl]]. */
  case Uploaded

  /** The attachment is a link the instance recorded; the bytes are somebody else's.
    *
    * The URL may be on any host; do not send API credentials to it.
    */
  case External

  /** A kind this library does not know, kept verbatim — trimmed, in its own case — rather than discarded. */
  case Other(word: String)

  /** The value this kind is spelled with on the wire. */
  def wireValue: String =
    this match
      case Uploaded    => AttachmentKind.UploadedWire
      case External    => AttachmentKind.ExternalWire
      case Other(word) => word

object AttachmentKind:

  /** The value Forgejo's `Attachment.type` uses for an uploaded attachment. */
  val UploadedWire: String = "attachment"

  /** The value Forgejo's `Attachment.type` uses for an external one. */
  val ExternalWire: String = "external"

  /** Reads the `type` field, matched case-insensitively after trimming.
    *
    * '''Total, and deliberately so.''' An unrecognised value becomes [[AttachmentKind.Other]] rather than a decoding
    * failure, for the reason the type note gives. That is why this returns a kind and not an `Either`. The word `Other`
    * carries is the trimmed original in its own case, not the lower-cased copy the match was made on, so
    * [[AttachmentKind.wireValue]] renders back what arrived; a blank value is `Other("")`, as on
    * [[com.worxbend.codeberg4s.notifications.NotificationSubjectType.from]].
    */
  def from(value: String): AttachmentKind =
    val trimmed = value.trim

    WireVocabulary.asciiLowerCase(trimmed) match
      case UploadedWire => Uploaded
      case ExternalWire => External
      case _            => Other(trimmed)
