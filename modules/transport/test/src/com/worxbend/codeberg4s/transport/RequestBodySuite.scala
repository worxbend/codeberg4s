package com.worxbend.codeberg4s.transport

import com.worxbend.codeberg4s.BaseUri
import com.worxbend.codeberg4s.CodebergConfig
import com.worxbend.codeberg4s.HttpMethod
import com.worxbend.codeberg4s.TransportCause
import com.worxbend.codeberg4s.auth.Auth
import com.worxbend.codeberg4s.core.CodebergRequest
import com.worxbend.codeberg4s.core.CodebergResponse
import com.worxbend.codeberg4s.core.RequestBody
import com.worxbend.codeberg4s.core.Timer
import com.worxbend.codeberg4s.core.TransportFailure

import sttp.client4.ByteArrayBody
import sttp.client4.GenericRequest
import sttp.client4.GenericRequestBody
import sttp.client4.MultipartBody
import sttp.client4.testing.BackendStub
import sttp.client4.testing.RecordingBackend
import sttp.model.HeaderNames

import munit.FunSuite

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.FiniteDuration
import scala.util.Success

import java.nio.charset.StandardCharsets

/** The body shapes core can express, and what each becomes on the wire.
  *
  * Forgejo is not uniform: `/markdown` consumes JSON while `/markdown/raw` consumes `text/plain`, and a release asset
  * is `multipart/form-data`. Getting the content type wrong produces a request the server half-ignores rather than one
  * it rejects, so each case asserts the header as well as the payload.
  */
final class RequestBodySuite extends FunSuite:

  private given ExecutionContext = ExecutionContext.parasitic

  private val config: CodebergConfig =
    CodebergConfig(Auth.Anonymous).copy(baseUri = BaseUri.Codeberg)

  private val Payload: Array[Byte] = "hi".getBytes(StandardCharsets.UTF_8)

  /** A timer whose deadlines never fire: the whole-exchange bound is `SttpHttpPortSuite`'s subject, not this one's. */
  private val Idle: Timer[Future] = new Timer[Future]:
    override def nowMillis: Future[Long] = Future.successful(0L)

    override def sleep(duration: FiniteDuration): Future[Unit] = Promise[Unit]().future

  /** Sends `body` and reports both what the port answered and every request the backend actually saw.
    *
    * The backend list matters for the refusal case: a body the transport rejects must never reach a socket, and an
    * assertion on the answer alone would not notice a request that was sent and then reported as failed.
    */
  private def attempt(body: RequestBody): (Either[TransportFailure, CodebergResponse], List[GenericRequest[?, ?]]) =
    val recording = RecordingBackend(BackendStub.asynchronousFuture.whenAnyRequest.thenRespondOk())
    val port      = SttpHttpPort(recording, config, Idle)
    val request   = CodebergRequest(
      operation = "probe",
      method    = HttpMethod.Post,
      path      = List("probe"),
      query     = Nil,
      headers   = Nil,
      body      = Some(body),
    )
    port.send(request, "probe", CodebergConfig.DefaultMaxResponseBodyBytes).value match
      case Some(Success(answer)) => (answer, recording.allInteractions.map(_._1))
      case other                 => fail(s"expected the send to have completed, got $other")

  private def send(body: RequestBody): GenericRequest[?, ?] =
    attempt(body) match
      case (_, request :: _) => request
      case (answer, Nil)     => fail(s"the backend saw no request; the port answered $answer")

  private def contentTypeOf(request: GenericRequest[?, ?]): Option[String] =
    request.header(HeaderNames.ContentType)

  /** Asserts the port refused `body` with `detail` and that no request reached the backend. */
  private def assertRefused(body: RequestBody, detail: String): Unit =
    val (answer, seen) = attempt(body)

    val expected: Either[TransportFailure, CodebergResponse] =
      Left(TransportFailure(TransportCause.Unknown(detail)))

    assertEquals(answer, expected)
    assert(seen.isEmpty, s"the request was sent anyway: $seen")

  private def bytesOf(body: GenericRequestBody[?]): List[Byte] =
    body match
      case ByteArrayBody(bytes, _) => bytes.toList
      case other                   => fail(s"expected a byte array body, got $other")

  test("a JSON body is sent as application/json"):
    val request = send(RequestBody.Json("""{"a":1}"""))

    assertEquals(contentTypeOf(request), Some(RequestBody.JsonMediaType))
    assert(request.body.show.contains("""{"a":1}"""), request.body.show)

  test("a text body keeps the media type the caller chose"):
    val request = send(RequestBody.Text("# heading", RequestBody.TextMediaType))

    assertEquals(contentTypeOf(request), Some(RequestBody.TextMediaType))

  test("a text body is not wrapped in JSON quoting"):
    val request = send(RequestBody.Text("# heading", RequestBody.TextMediaType))

    assert(request.body.show.contains("# heading"))

  test("a binary body keeps the media type the caller chose"):
    val request = send(RequestBody.Binary(Payload, "image/png"))

    assertEquals(contentTypeOf(request), Some("image/png"))
    assertEquals(bytesOf(request.body), Payload.toList)

  test("a multipart body is sent as multipart/form-data"):
    val request =
      send(RequestBody.Multipart("attachment", "notes.txt", "hi".getBytes(StandardCharsets.UTF_8), "text/plain"))

    assert(contentTypeOf(request).exists(_.startsWith("multipart/form-data")))

  test("a multipart body names the field and file the endpoint expects"):
    // The boundary is sttp's to choose when it serialises, which is why the
    // transport never sets Content-Type for this case by hand — a boundary that
    // disagreed with the body sttp writes would be rejected as malformed.
    val request =
      send(RequestBody.Multipart("attachment", "notes.txt", "hi".getBytes(StandardCharsets.UTF_8), "text/plain"))

    request.body match
      case multipart: MultipartBody[?] =>
        assertEquals(multipart.parts.map(_.name).toList, List("attachment"))
        assertEquals(multipart.parts.map(_.fileName).toList, List(Some("notes.txt")))
        assertEquals(multipart.parts.map(_.contentType).toList, List(Some("text/plain")))
        assertEquals(multipart.parts.map(part => bytesOf(part.body)).toList, List(Payload.toList))
      case other                       => fail(s"expected a multipart body, got ${other.show}")

  test("a multipart media type carrying a line break is refused, and no request reaches the backend"):
    // Defence in depth: UploadAttachment.as and UploadAsset.as already refuse
    // this, so getting here means a Multipart was built from a raw string. The
    // value would have become the part's own Content-Type header, and the CRLF
    // in it would have ended that header and opened one of the caller's
    // choosing.
    assertRefused(
      RequestBody.Multipart("attachment", "notes.txt", Payload, "text/plain\r\nX-Injected: 1"),
      SttpHttpPort.UnsafeMultipartMediaType,
    )

  test("a blank multipart media type is refused for the same reason"):
    assertRefused(
      RequestBody.Multipart("attachment", "notes.txt", Payload, "   "),
      SttpHttpPort.UnsafeMultipartMediaType
    )

  test("a multipart file name carrying a line break is refused, and no request reaches the backend"):
    // sttp escapes only '"' and '\' in Content-Disposition, so a CRLF here
    // would end that header and open one of the caller's choosing.
    assertRefused(
      RequestBody.Multipart("attachment", "a.txt\r\nX-Injected: 1", Payload, "application/octet-stream"),
      SttpHttpPort.UnsafeMultipartName,
    )

  test("a multipart field name carrying a line break is refused for the same reason"):
    assertRefused(
      RequestBody.Multipart("attach\nment", "a.txt", Payload, "application/octet-stream"),
      SttpHttpPort.UnsafeMultipartName,
    )

  test("a text media type carrying a line break is refused, and no request reaches the backend"):
    // Text and Binary are public case classes with a bare String media type,
    // which sttp would otherwise write straight into the Content-Type header.
    assertRefused(RequestBody.Text("x", "text/plain\r\nX-Injected: 1"), SttpHttpPort.UnsafeMediaType)

  test("a binary media type carrying a line break is refused, and no request reaches the backend"):
    assertRefused(RequestBody.Binary(Payload, "image/png\r\nX: 1"), SttpHttpPort.UnsafeMediaType)

  test("a blank binary media type is refused for the same reason"):
    assertRefused(RequestBody.Binary(Payload, "   "), SttpHttpPort.UnsafeMediaType)

  test("a multipart media type with characters > 0xFF is refused before reaching the backend"):
    assertRefused(
      RequestBody.Multipart("attachment", "notes.txt", Payload, "text/plain; charset=☃"),
      SttpHttpPort.UnsafeMultipartMediaType,
    )

  test("a text media type with characters > 0xFF is refused before reaching the backend"):
    assertRefused(RequestBody.Text("x", "text/plain\u0100"), SttpHttpPort.UnsafeMediaType)

  test("a binary media type with characters > 0xFF is refused before reaching the backend"):
    assertRefused(RequestBody.Binary(Payload, "image/png\u2603"), SttpHttpPort.UnsafeMediaType)

  test("Unicode space separators only are refused on media types and multipart names before reaching the backend"):
    Vector("\u00a0", "\u2007", "\u202f", " \u00a0\u2007\u202f ").foreach: blank =>
      assertRefused(
        RequestBody.Multipart("attachment", "notes.txt", Payload, blank),
        SttpHttpPort.UnsafeMultipartMediaType,
      )
      assertRefused(
        RequestBody.Multipart(blank, "notes.txt", Payload, "application/octet-stream"),
        SttpHttpPort.UnsafeMultipartName,
      )
      assertRefused(
        RequestBody.Multipart("attachment", blank, Payload, "application/octet-stream"),
        SttpHttpPort.UnsafeMultipartName,
      )
      assertRefused(RequestBody.Text("x", blank), SttpHttpPort.UnsafeMediaType)
      assertRefused(RequestBody.Binary(Payload, blank), SttpHttpPort.UnsafeMediaType)

  test("a multipart body still accepts a UTF-8 file name with characters > 0xFF"):
    val request = send(RequestBody.Multipart("attachment", "отчёт-雪.txt", Payload, "text/plain"))

    request.body match
      case multipart: MultipartBody[?] =>
        assertEquals(multipart.parts.map(_.fileName).toList, List(Some("отчёт-雪.txt")))
      case other                       => fail(s"expected a multipart body, got ${other.show}")

  test("an empty body sends no content"):
    val request = send(RequestBody.Empty)

    assertEquals(request.body.show, "string: ")
