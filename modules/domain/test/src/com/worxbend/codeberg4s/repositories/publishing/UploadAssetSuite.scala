package com.worxbend.codeberg4s.repositories.publishing

import com.worxbend.codeberg4s.ValidationError

import munit.FunSuite

import java.nio.charset.StandardCharsets

/** [[UploadAsset]]'s constructor is a header-injection boundary, so most of this suite is about what it refuses. */
final class UploadAssetSuite extends FunSuite:

  private val Bytes: Array[Byte] = "checksums".getBytes(StandardCharsets.UTF_8)

  private val Bell: String = 7.toChar.toString

  test("an ordinary file name is accepted and the media type defaults to octet-stream"):
    val upload = accepted("forgejo-16.0.2-linux-amd64")

    assertEquals(upload.fileName, "forgejo-16.0.2-linux-amd64")
    assertEquals(upload.mediaType, UploadAsset.DefaultMediaType)
    assertEquals(upload.name, None)
    assertEquals(upload.size, Bytes.length)

  test("the default media type is the one core sends binary bodies under"):
    // Asserted rather than imported: the domain module depends on nothing, so
    // the two constants agree by test and not by a compile-time reference.
    assertEquals(UploadAsset.DefaultMediaType, "application/octet-stream")

  test("surrounding whitespace in the file name is trimmed"):
    assertEquals(accepted("  notes.txt  ").fileName, "notes.txt")

  test("a blank file name is rejected"):
    assertEquals((rejected("  ").field, rejected("  ").message), ("fileName", "must not be blank"))

  test("a quotation mark is rejected, because it would close the Content-Disposition parameter"):
    assertEquals(rejected("evil\".txt").message, "must not contain a quotation mark or a line break")

  test("a carriage return or a newline is rejected, because either would inject a header"):
    assertEquals(rejected("a\r\nX-Injected: 1").message, "must not contain a quotation mark or a line break")

  test("another control character is rejected too"):
    assertEquals(rejected("a\tb").message, "must not contain a control character")

  test("a slash is allowed — a multipart file name is a quoted parameter, not a path segment"):
    assertEquals(accepted("linux/amd64.tar.gz").fileName, "linux/amd64.tar.gz")

  test("the stored name is separate from the file name, so a local path can be uploaded under a release name"):
    val upload = accepted("out.tar.gz").named("forgejo-16.0.2-linux-amd64")

    assertEquals(upload.fileName, "out.tar.gz")
    assertEquals(upload.name, Some("forgejo-16.0.2-linux-amd64"))

  test("the media type can be stated"):
    assertEquals(accepted("notes.txt").as("text/plain").map(_.mediaType), Right("text/plain"))

  test("surrounding whitespace in the media type is trimmed"):
    assertEquals(accepted("notes.txt").as("  text/plain  ").map(_.mediaType), Right("text/plain"))

  test("a blank media type is rejected, and the rejection names the mediaType field"):
    assertEquals((refusedMedia("   ").field, refusedMedia("   ").message), ("mediaType", "must not be blank"))

  test("a media type carrying a line break is rejected, because it would inject a header into the part"):
    val injected = refusedMedia("text/plain\r\nX-Injected: 1")

    assertEquals((injected.field, injected.message), ("mediaType", "must not contain a control character"))

  test("any other control character in the media type is rejected too"):
    assertEquals(refusedMedia(s"text/${Bell}plain").message, "must not contain a control character")

  test("a control character at either end of the media type is rejected, not trimmed away"):
    val leading  = refusedMedia("\u0000text/plain")
    val trailing = refusedMedia("text/plain\u001c")

    assertEquals((leading.field, leading.message), ("mediaType", "must not contain a control character"))
    assertEquals((trailing.field, trailing.message), ("mediaType", "must not contain a control character"))

  test("a media type of Unicode whitespace or space separators only is blank, not a control character"):
    Vector("\u2003", "\u3000", "\u00a0", "\u2007", "\u202f", " \u00a0\u2007\u202f\n ").foreach: candidate =>
      val blank = refusedMedia(candidate)
      assertEquals((blank.field, blank.message), ("mediaType", "must not be blank"))

  test("a media type carrying non-Latin-1 characters is rejected without echoing input"):
    val rejected = refusedMedia("text/plain; charset=☃-MARKER")

    assertEquals((rejected.field, rejected.message), ("mediaType", "must contain only Latin-1 characters"))
    assert(!rejected.message.contains("MARKER"))

  test("a UTF-8 multipart file name remains accepted"):
    assertEquals(accepted("リリース-☃.tar.gz").fileName, "リリース-☃.tar.gz")

  test("padding controls around the media type are still trimmed"):
    assertEquals(accepted("notes.txt").as(" text/plain\n").map(_.mediaType), Right("text/plain"))

  test("the bytes are held, not copied — the caller keeps ownership of the array"):
    val content = "one".getBytes(StandardCharsets.UTF_8)
    val upload  = UploadAsset.of("one.txt", content) match
      case Right(value) => value
      case Left(error)  => fail(s"expected acceptance, got ${error.message}")

    assert(upload.content eq content, "the constructor copied the array, which the Scaladoc promises it does not")

  test("two uploads built from equal-but-distinct arrays are equal and hash alike"):
    // Holding the caller's array rather than copying it says nothing about
    // equality: an array's own equality is identity, so these two uploads were
    // unequal until the type started comparing its content.
    val one = accepted("checksums.txt", "sha256".getBytes(StandardCharsets.UTF_8))
    val two = accepted("checksums.txt", "sha256".getBytes(StandardCharsets.UTF_8))

    assert(!one.content.eq(two.content), "the two arrays must be distinct objects, or the test proves nothing")
    assertEquals(one, two)
    assertEquals(one.hashCode, two.hashCode)
    assertEquals(Set(one, two).size, 1)

  test("an upload differing in one field, the bytes included, is not equal to the original"):
    val upload = accepted("checksums.txt", "sha256".getBytes(StandardCharsets.UTF_8))

    assertNotEquals(upload, accepted("checksums.txt", "sha512".getBytes(StandardCharsets.UTF_8)))
    assertNotEquals(upload, accepted("other.txt", "sha256".getBytes(StandardCharsets.UTF_8)))
    assertNotEquals(upload, upload.named("release-checksums"))
    assertNotEquals(upload, retyped(upload, "text/plain"))

  test("a file name with a leading control character is refused rather than trimmed, and a newline is still padding"):
    val error = rejected("\u0000report.txt")

    assertEquals(error.field, "fileName")
    assertEquals(error.message, "must not contain a control character")
    assertEquals(accepted("report.txt\n").fileName, "report.txt")

  test("an upload is not equal to a value of some other type"):
    // A hand-written equals has to answer this case itself, and answering it
    // wrongly is how a type ends up throwing a ClassCastException out of a
    // collection lookup rather than returning false.
    val upload = accepted("checksums.txt", "sha256".getBytes(StandardCharsets.UTF_8))

    assertNotEquals[Any, Any](upload, "checksums.txt")
    assertNotEquals[Any, Any](upload, 0)

  test("a Unicode-whitespace or space-separator-only file name is rejected as blank at the domain boundary"):
    Vector("\u2003", "\u3000", "\u00a0", "\u2007", "\u202f", " \u00a0\u2007\u202f\n ").foreach: blank =>
      assertEquals(rejected(blank), ValidationError("fileName", "must not be blank"))

  private def accepted(fileName: String): UploadAsset = accepted(fileName, Bytes)

  private def accepted(fileName: String, content: Array[Byte]): UploadAsset =
    UploadAsset.of(fileName, content) match
      case Right(upload) => upload
      case Left(error)   => fail(s"expected $fileName to be accepted, got ${error.message}")

  private def retyped(upload: UploadAsset, media: String): UploadAsset =
    upload.as(media) match
      case Right(value) => value
      case Left(error)  => fail(s"expected $media to be accepted, got ${error.message}")

  private def rejected(fileName: String): ValidationError =
    UploadAsset.of(fileName, Bytes) match
      case Left(error)   => error
      case Right(upload) => fail(s"expected $fileName to be rejected, got ${upload.fileName}")

  private def refusedMedia(media: String): ValidationError =
    accepted("notes.txt").as(media) match
      case Left(error)   => error
      case Right(upload) => fail(s"expected the media type to be rejected, got ${upload.mediaType}")
