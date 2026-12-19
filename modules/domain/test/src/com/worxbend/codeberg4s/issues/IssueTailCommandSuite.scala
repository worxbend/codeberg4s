package com.worxbend.codeberg4s.issues

import com.worxbend.codeberg4s.ValidationError

import munit.FunSuite

import scala.concurrent.duration.DurationInt

import java.nio.charset.StandardCharsets
import java.time.Instant

/** The command and query types the issue group grew after its first pass: edits, uploads, tracked time and the two
  * listing windows.
  *
  * Each builder is applied to a value that already has '''every''' field populated and compared against that value with
  * one field replaced, so a builder that quietly reset a sibling fails here. Applying the same builder to an `Empty`
  * would prove nothing, which is why no test below does.
  *
  * The rejections are asserted one per reason rather than one per constructor: a smart constructor that answered the
  * right field with the wrong reason would still be lying to the caller.
  */
final class IssueTailCommandSuite extends FunSuite:

  private val Friday: Instant = Instant.parse("2026-08-07T17:00:00Z")

  private val Monday: Instant = Instant.parse("2026-08-10T09:00:00Z")

  private val June: Instant = Instant.parse("2026-06-01T00:00:00Z")

  private val July: Instant = Instant.parse("2026-07-01T00:00:00Z")

  private val Bug: LabelName = orFail(LabelName.from("bug"))

  private val Chore: LabelName = orFail(LabelName.from("chore"))

  private val Red: LabelColor = orFail(LabelColor.from("eb6420"))

  private val Blue: LabelColor = orFail(LabelColor.from("#0052cc"))

  private val BugId: LabelId = orFail(LabelId.from(102L))

  private val ChoreId: LabelId = orFail(LabelId.from(103L))

  // --- EditLabel ------------------------------------------------------------

  test("every label-edit builder sets its own field and leaves every sibling alone"):
    val edit = populatedLabelEdit

    assertEquals(edit.renamedTo(Chore), edit.copy(name = Some(Chore)))
    assertEquals(edit.colouredAs(Blue), edit.copy(color = Some(Blue)))
    assertEquals(edit.describedAs("replaced"), edit.copy(description = Some("replaced")))
    assertEquals(edit.exclusive(false), edit.copy(isExclusive = Some(false)))
    assertEquals(edit.notExclusive, edit.copy(isExclusive = Some(false)))
    assertEquals(edit.archived(false), edit.copy(isArchived = Some(false)))
    assertEquals(edit.unarchived, edit.copy(isArchived = Some(false)))

    val off = edit.copy(isExclusive = Some(false), isArchived = Some(false))
    assertEquals(off.exclusive(true), off.copy(isExclusive = Some(true)))
    assertEquals(off.asExclusive, off.copy(isExclusive = Some(true)))
    assertEquals(off.archived(true), off.copy(isArchived = Some(true)))
    assertEquals(off.asArchived, off.copy(isArchived = Some(true)))

  test("a label edit can turn a flag off, which an absent flag cannot say and a create cannot express"):
    assertEquals(EditLabel.Empty.isExclusive, None)
    assertEquals(EditLabel.Empty.exclusive(false).isExclusive, Some(false))
    assertEquals(EditLabel.Empty.notExclusive.isExclusive, Some(false))
    assertEquals(EditLabel.Empty.asExclusive.isExclusive, Some(true))
    assertEquals(EditLabel.Empty.archived(false).isArchived, Some(false))
    assertEquals(EditLabel.Empty.unarchived.isArchived, Some(false))
    assertEquals(EditLabel.Empty.asArchived.isArchived, Some(true))

  test("recolouring a label sends no name, so a rename cannot happen by accident"):
    assertEquals(EditLabel.Empty.colouredAs(Blue).name, None)

  // --- EditMilestone --------------------------------------------------------

  test("every milestone-edit builder sets its own field and leaves every sibling alone"):
    val edit = populatedMilestoneEdit

    assertEquals(edit.renamedTo("v1.1"), edit.copy(title = Some("v1.1")))
    assertEquals(edit.describedAs("replaced"), edit.copy(description = Some("replaced")))
    assertEquals(edit.dueBy(Monday), edit.copy(dueOn = Some(Monday)))
    assertEquals(edit.close, edit.copy(state = Some(IssueStateChange.Close)))
    assertEquals(edit.reopen, edit.copy(state = Some(IssueStateChange.Reopen)))

  test("close and reopen are two directions of one field, so the last one asked for is the one sent"):
    assertEquals(EditMilestone.Empty.close.reopen.state, Some(IssueStateChange.Reopen))
    assertEquals(EditMilestone.Empty.reopen.close.state, Some(IssueStateChange.Close))

  test("a milestone edit says nothing about a deadline unless asked, because there is no way to clear one"):
    assertEquals(EditMilestone.Empty.dueOn, None)
    assertEquals(EditMilestone.Empty.renamedTo("v1.1").dueOn, None)

  // --- CreateMilestone ------------------------------------------------------

  test("every milestone-create builder sets its own field and leaves every sibling alone"):
    val command = populatedMilestoneCreate

    assertEquals(command.describedAs("replaced"), command.copy(description = Some("replaced")))
    assertEquals(command.dueBy(Monday), command.copy(dueOn = Some(Monday)))
    assertEquals(command.createdClosed, command.copy(state = Some(IssueStateChange.Close)))

  test("a fresh milestone states no lifecycle, so the instance's default of open applies"):
    assertEquals(orFail(CreateMilestone.of("v1.0")).state, None)
    assertEquals(orFail(CreateMilestone.of("v1.0")).createdClosed.state, Some(IssueStateChange.Close))

  test("a milestone may be created with a comma in its title, which the filter type refuses"):
    assertEquals(CreateMilestone.of("v1.0, hardening").map(_.title), Right("v1.0, hardening"))
    assertEquals(fieldOf(MilestoneTitle.from("v1.0, hardening")), "milestoneTitle")

  test("a blank milestone title is refused on the title field"):
    assertEquals(fieldOf(CreateMilestone.of("   ")), "title")
    assertEquals(messageOf(CreateMilestone.of("   ")), "must not be blank")

  test("a control character at either edge of a milestone title is rejected rather than trimmed away"):
    assertEquals(fieldOf(CreateMilestone.of("\u0000title")), "title")
    assertEquals(messageOf(CreateMilestone.of("\u0000title")), "must not contain a control character")
    assertEquals(fieldOf(CreateMilestone.of("title\u0001")), "title")
    assertEquals(messageOf(CreateMilestone.of("title\u0001")), "must not contain a control character")
    assertEquals(CreateMilestone.of("  title\n").map(_.title), Right("title"))

  // --- EditComment ----------------------------------------------------------

  test("backdating a comment edit leaves the replacement body alone"):
    val edit = orFail(EditComment.of("looks right"))

    assertEquals(edit.recordedAt(Monday), edit.copy(updatedAt = Some(Monday)))
    assertEquals(edit.recordedAt(Monday).body, "looks right")

  test("a comment edit is not backdated unless asked, because an ordinary token has that ignored anyway"):
    assertEquals(orFail(EditComment.of("looks right")).updatedAt, None)

  test("a blank comment body is refused on the body field, since clearing a comment is not what a PATCH is for"):
    assertEquals(fieldOf(EditComment.of("  \n\t ")), "body")

  test("a control character at either edge of a comment edit is rejected rather than trimmed away"):
    Vector("\u0000LGTM", "LGTM\u0007", " \u0001 LGTM").foreach: body =>
      assertEquals(fieldOf(EditComment.of(body)), "body")
      assertEquals(messageOf(EditComment.of(body)), "must not contain a control character")
    assertEquals(EditComment.of("  LGTM\n").map(_.body), Right("LGTM"))

  test("a control character inside a comment edit is the caller's Markdown and is kept"):
    assertEquals(EditComment.of("a\u001bb").map(_.body), Right("a\u001bb"))
    assertEquals(EditComment.of("line one\nline two").map(_.body), Right("line one\nline two"))

  // --- EditAttachment -------------------------------------------------------

  test("every attachment-edit builder sets its own field and leaves the other alone"):
    val edit = EditAttachment(name = Some("run.txt"), browserDownloadUrl = Some("https://old.example/run.txt"))

    assertEquals(edit.renamedTo("failing-run.txt"), edit.copy(name = Some("failing-run.txt")))
    assertEquals(
      edit.pointingAt("https://new.example/run.txt"),
      edit.copy(browserDownloadUrl = Some("https://new.example/run.txt")),
    )

  test("renaming an attachment sends no download url, which Forgejo rejects on anything but an external one"):
    assertEquals(EditAttachment.Empty.renamedTo("failing-run.txt").browserDownloadUrl, None)

  // --- LabelUpdate and LabelRemoval -----------------------------------------

  test("backdating a label update leaves the labels it names alone"):
    val update = LabelUpdate.byId(Vector(BugId, ChoreId))

    assertEquals(update.recordedAt(Monday), update.copy(updatedAt = Some(Monday)))
    assertEquals(update.recordedAt(Monday).labels.length, 2)

  test("backdating a label removal is the only thing that body can say"):
    assertEquals(LabelRemoval.Empty.recordedAt(Monday), LabelRemoval(Some(Monday)))
    assertEquals(LabelRemoval.Empty.recordedAt(Friday).recordedAt(Monday).updatedAt, Some(Monday))

  // --- UploadAttachment -----------------------------------------------------

  test("every upload builder sets its own field and leaves every sibling alone"):
    // Compared field by field rather than against a `copy`: the constructor is
    // private now, which is the point of the type, so `copy` is not reachable
    // from a test either.
    val upload = populatedUpload

    assertEquals(
      fieldsOf(upload.named("failing-run.txt")),
      (upload.fileName, Some("failing-run.txt"), upload.mediaType, upload.updatedAt),
    )
    assertEquals(
      fieldsOf(orFail(upload.as("application/json"))),
      (upload.fileName, upload.storedName, "application/json", upload.updatedAt),
    )
    assertEquals(
      fieldsOf(upload.recordedAt(Monday)),
      (upload.fileName, upload.storedName, upload.mediaType, Some(Monday)),
    )
    assert(upload.named("x").content.eq(upload.content))
    assert(orFail(upload.as("application/json")).content.eq(upload.content))
    assert(upload.recordedAt(Monday).content.eq(upload.content))

  test("a media type that would inject a header into the part is refused, on the mediaType field"):
    val upload = orFail(UploadAttachment.of("run.txt", bytes))

    assertEquals(fieldOf(upload.as("text/plain\r\nX-Injected: 1")), "mediaType")
    assertEquals(messageOf(upload.as("text/plain\r\nX-Injected: 1")), "must not contain a control character")
    assertEquals(messageOf(upload.as(s"text/${Bell}plain")), "must not contain a control character")
    assertEquals(messageOf(upload.as("   ")), "must not be blank")

  test("a control character at either end of the media type is refused, not trimmed away"):
    val upload = orFail(UploadAttachment.of("run.txt", bytes))

    assertEquals(fieldOf(upload.as("\u0000text/plain")), "mediaType")
    assertEquals(messageOf(upload.as("\u0000text/plain")), "must not contain a control character")
    assertEquals(fieldOf(upload.as("text/plain\u001c")), "mediaType")
    assertEquals(messageOf(upload.as("text/plain\u001c")), "must not contain a control character")

  test("Unicode whitespace and space separators only are rejected as blank for mediaType and fileName"):
    val upload = orFail(UploadAttachment.of("run.txt", bytes))
    Vector("\u2003", "\u3000", "\u00a0", "\u2007", "\u202f", " \u00a0\u2007\u202f\n ").foreach: blank =>
      assertEquals(upload.as(blank), Left(ValidationError("mediaType", "must not be blank")))
      assertEquals(UploadAttachment.of(blank, bytes), Left(ValidationError("fileName", "must not be blank")))

  test("the stored name is a second name, and never overwrites the one the multipart part announces"):
    val upload = orFail(UploadAttachment.of("build/logs/run.txt", bytes)).named("failing-run.txt")

    assertEquals(upload.fileName, "build/logs/run.txt")
    assertEquals(upload.storedName, Some("failing-run.txt"))

  test("an upload is not backdated and carries no stored name unless the caller says so"):
    val upload = orFail(UploadAttachment.of("run.txt", bytes))

    assertEquals(upload.storedName, None)
    assertEquals(upload.updatedAt, None)

  test("the bytes are aliased rather than copied, which is the trade the type documents"):
    val payload = "log".getBytes(StandardCharsets.UTF_8)
    val upload  = orFail(UploadAttachment.of("run.txt", payload))

    assert(upload.content.eq(payload), "the upload copied the caller's array instead of aliasing it")
    assertEquals(upload.size, payload.length)

  test("a header-injecting file name and an ordinary control character are refused for different stated reasons"):
    assertEquals(messageOf(UploadAttachment.of("a\"b.log", bytes)), HeaderInjection)
    assertEquals(messageOf(UploadAttachment.of("a\nb.log", bytes)), HeaderInjection)
    assertEquals(messageOf(UploadAttachment.of("a\r\nb.log", bytes)), HeaderInjection)
    assertEquals(messageOf(UploadAttachment.of(s"a${Bell}b.log", bytes)), "must not contain a control character")

  test("every file-name rejection names the fileName field, whichever check caught it"):
    assertEquals(fieldOf(UploadAttachment.of("   ", bytes)), "fileName")
    assertEquals(fieldOf(UploadAttachment.of("a\rb.log", bytes)), "fileName")
    assertEquals(fieldOf(UploadAttachment.of("a\r\nb.log", bytes)), "fileName")
    assertEquals(fieldOf(UploadAttachment.of(s"a${Bell}b.log", bytes)), "fileName")

  test("a file name with a leading control character is refused rather than trimmed, and a newline is still padding"):
    val hidden = UploadAttachment.of("\u0000report.txt", bytes)

    assertEquals(fieldOf(hidden), "fileName")
    assertEquals(messageOf(hidden), "must not contain a control character")
    assertEquals(orFail(UploadAttachment.of("report.txt\n", bytes)).fileName, "report.txt")

  test("two uploads built from equal-but-distinct arrays are equal and hash alike"):
    // `bytes` hands over a fresh array on every call, so these two uploads
    // hold no array in common. An array's own equality is identity, so until
    // the type compared its content they were unequal to each other.
    val one = populatedUpload
    val two = populatedUpload

    assert(!one.content.eq(two.content), "the two arrays must be distinct objects, or the test proves nothing")
    assertEquals(one, two)
    assertEquals(one.hashCode, two.hashCode)
    assertEquals(Set(one, two).size, 1)

  test("an upload differing in one field, the bytes included, is not equal to the original"):
    val upload = populatedUpload

    assertNotEquals(upload, uploadCarrying("other".getBytes(StandardCharsets.UTF_8)))
    assertNotEquals(upload, upload.named("failing-run.txt"))
    assertNotEquals(upload, orFail(upload.as("application/json")))
    assertNotEquals(upload, upload.recordedAt(Monday))
    assertNotEquals(
      upload,
      orFail(orFail(UploadAttachment.of("other.txt", bytes)).named("run.txt").as("text/plain")).recordedAt(Friday),
    )

  test("an upload is not equal to a value of some other type"):
    // A hand-written equals owns this case. Getting it wrong turns a harmless
    // collection lookup into a ClassCastException at the call site.
    assertNotEquals[Any, Any](populatedUpload, "build.log")
    assertNotEquals[Any, Any](populatedUpload, 0)

  // --- AddTrackedTime -------------------------------------------------------

  test("a duration one nanosecond off a whole second is refused, which a truncating check would accept"):
    assertEquals(fieldOf(AddTrackedTime.of(1.second + 1.nano)), "spent")
    assertEquals(fieldOf(AddTrackedTime.of(999999999.nanos)), "spent")
    assertEquals(fieldOf(AddTrackedTime.of(1500.millis)), "spent")
    assertEquals(
      messageOf(AddTrackedTime.of(1.second + 1.nano)),
      "must be a whole number of seconds, which is all Forgejo records",
    )

  test("a whole number of seconds survives whatever unit it was written in, to the second"):
    assertEquals(AddTrackedTime.of(1.second).map(_.spent.toSeconds), Right(1L))
    assertEquals(AddTrackedTime.of(2000.millis).map(_.spent.toSeconds), Right(2L))
    assertEquals(AddTrackedTime.of(90.seconds).map(_.spent.toSeconds), Right(90L))
    assertEquals(AddTrackedTime.of(2.hours).map(_.spent.toSeconds), Right(7200L))

  test("a zero or negative duration is refused as not positive, and not as an unsendable fraction"):
    assertEquals(messageOf(AddTrackedTime.of(0.seconds)), "must be a positive duration")
    assertEquals(messageOf(AddTrackedTime.of((-1).hour)), "must be a positive duration")
    assertEquals(messageOf(AddTrackedTime.of((-1500).millis)), "must be a positive duration")

  test("both tracked-time builders set their own field and leave the recorded duration alone"):
    val entry = populatedTrackedTime

    assertEquals(entry.attributedTo("earl-warren"), entry.copy(userName = Some("earl-warren")))
    assertEquals(entry.recordedAt(Monday), entry.copy(createdAt = Some(Monday)))
    assertEquals(entry.attributedTo("earl-warren").spent, 90.seconds)

  test("a new entry belongs to the authenticated account and is not backdated"):
    val entry = orFail(AddTrackedTime.of(90.seconds))

    assertEquals(entry.userName, None)
    assertEquals(entry.createdAt, None)

  // --- CommentQuery ---------------------------------------------------------

  test("each comment-window builder sets its own end of the window and leaves the other alone"):
    val window = CommentQuery(since = Some(June), before = Some(July))

    assertEquals(window.updatedSince(Friday), window.copy(since = Some(Friday)))
    assertEquals(window.updatedBefore(Monday), window.copy(before = Some(Monday)))

  test("the empty comment window sends neither end, because an empty timestamp is a 422 and an absent one is not"):
    assertEquals(CommentQuery.Empty.since, None)
    assertEquals(CommentQuery.Empty.before, None)
    assertEquals(CommentQuery.Empty.updatedSince(June).before, None)

  // --- TrackedTimeQuery -----------------------------------------------------

  test("each tracked-time filter sets its own field and leaves every sibling alone"):
    val query = TrackedTimeQuery(userName = Some("earl-warren"), since = Some(June), before = Some(July))

    assertEquals(query.forUser("crystal"), query.copy(userName = Some("crystal")))
    assertEquals(query.recordedSince(Friday), query.copy(since = Some(Friday)))
    assertEquals(query.recordedBefore(Monday), query.copy(before = Some(Monday)))

  test("the empty tracked-time query asks for everybody's entries rather than for a nameless account's"):
    assertEquals(TrackedTimeQuery.Empty.userName, None)
    assertEquals(TrackedTimeQuery.Empty.since, None)
    assertEquals(TrackedTimeQuery.Empty.before, None)

  // --- helpers --------------------------------------------------------------

  /** A BEL, built rather than written, so an invisible byte never sits in this source file. */
  private val Bell: String = 7.toChar.toString

  private val HeaderInjection: String = "must not contain a quotation mark or a line break"

  private def bytes: Array[Byte] = "log".getBytes(StandardCharsets.UTF_8)

  private def populatedLabelEdit: EditLabel =
    EditLabel(
      name        = Some(Bug),
      color       = Some(Red),
      description = Some("original"),
      isExclusive = Some(true),
      isArchived  = Some(true),
    )

  private def populatedMilestoneEdit: EditMilestone =
    EditMilestone(
      title       = Some("v1.0"),
      description = Some("original"),
      dueOn       = Some(Friday),
      state       = Some(IssueStateChange.Close),
    )

  private def populatedMilestoneCreate: CreateMilestone =
    CreateMilestone(
      title       = "v1.0",
      description = Some("original"),
      dueOn       = Some(Friday),
      state       = Some(IssueStateChange.Reopen),
    )

  private def populatedUpload: UploadAttachment = uploadCarrying(bytes)

  /** The same fully populated upload, over content the caller chooses — so that a test can vary the bytes and nothing
    * else.
    */
  private def uploadCarrying(content: Array[Byte]): UploadAttachment =
    val named = orFail(UploadAttachment.of("run.txt", content)).named("run.txt")
    orFail(named.as("text/plain")).recordedAt(Friday)

  private def fieldsOf(upload: UploadAttachment): (String, Option[String], String, Option[Instant]) =
    (upload.fileName, upload.storedName, upload.mediaType, upload.updatedAt)

  private def populatedTrackedTime: AddTrackedTime =
    orFail(AddTrackedTime.of(90.seconds)).attributedTo("crystal").recordedAt(Friday)

  private def orFail[A](result: Either[ValidationError, A]): A =
    result match
      case Right(value) => value
      case Left(error)  => fail(s"invalid fixture: ${error.field} ${error.message}")

  private def fieldOf[A](result: Either[ValidationError, A]): String =
    result match
      case Left(error)  => error.field
      case Right(value) => fail(s"expected a rejection, built $value")

  private def messageOf[A](result: Either[ValidationError, A]): String =
    result match
      case Left(error)  => error.message
      case Right(value) => fail(s"expected a rejection, built $value")
