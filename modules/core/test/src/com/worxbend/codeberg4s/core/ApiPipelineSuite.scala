package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.ApiErrorBody
import com.worxbend.codeberg4s.BaseUri
import com.worxbend.codeberg4s.CallContext
import com.worxbend.codeberg4s.CodebergConfig
import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.HttpMethod
import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.TransportCause
import com.worxbend.codeberg4s.auth.ApiToken
import com.worxbend.codeberg4s.auth.Auth
import com.worxbend.codeberg4s.paging.PageNumber
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.paging.PageSize
import com.worxbend.codeberg4s.retry.Jitter
import com.worxbend.codeberg4s.retry.RetryPolicy
import com.worxbend.codeberg4s.syntax.discard

import munit.FunSuite

import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

import java.util.concurrent.atomic.AtomicLong

final class ApiPipelineSuite extends FunSuite:

  private val config: CodebergConfig =
    CodebergConfig(Auth.Anonymous).copy(retry = RetryPolicy.Default.copy(jitter = Jitter.None))

  private val expectedUri: String = "https://codeberg.org/api/v1/repos/owner/name/issues?page=1"

  private val listing: CodebergRequest = CodebergRequest(
    operation = "issues.list",
    method    = HttpMethod.Get,
    path      = List("repos", "owner", "name", "issues"),
    query     = List(("page", "1")),
    headers   = Nil,
    body      = None,
  )

  private val creation: CodebergRequest = listing.copy(operation = "issues.create", method = HttpMethod.Post)

  private val credentialled: CodebergRequest = listing.copy(query = List(("page", "1"), ("token", "s3cret")))

  private val forgejoErrorBody: String =
    """{"message":"GetUserByName","url":"https://codeberg.org/api/swagger",""" +
      """"errors":["user redirect does not exist [name: definitely]"]}"""

  /** Stands in for the codec module's real parser: it reports the raw payload as the single detail, which is enough to
    * prove the parsed body reached the failure.
    */
  private val stubErrorBody: String => ApiErrorBody =
    body => ApiErrorBody(Some("GetUserByName"), Some("https://codeberg.org/api/swagger"), List(body.trim))

  /** Stands in for a parser that blows up on the payload it was handed — an HTML error page from a reverse proxy. */
  private val failingErrorBody: String => ApiErrorBody =
    _ => sys.error("this parser cannot read anything")

  private val silent: Telemetry[Exec.Result] = Telemetry.noOp[Exec.Result]

  private def pipelineOf(
      http: HttpPort[Exec.Result],
      timer: Timer[Exec.Result],
      telemetry: Telemetry[Exec.Result],
      errorBody: String => ApiErrorBody,
  ): ApiPipeline[Exec.Result] =
    ApiPipeline[Exec.Result](http, config, timer, telemetry, errorBody)(using Exec.eitherExec)(using
      JitterSource.Deterministic)

  private def responseOf(status: Int, body: String, headers: (String, List[String])*): CodebergResponse =
    CodebergResponse(status, headers.toMap, ResponseBody.utf8(body))

  private def contextOf(operation: String, method: HttpMethod, requestId: Option[String]): CallContext =
    CallContext(operation, method, expectedUri, requestId, 0L)

  test("a 2xx body is decoded and returned"):
    given Decode[String] = body => Right(body.text)
    val http             = FakeHttpPort.always(responseOf(200, "payload"))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    assertEquals(result, Right("payload"))
    assertEquals(http.sends, 1)

  test("the URI handed to the transport is redacted"):
    given Decode[String] = body => Right(body.text)
    val http             = FakeHttpPort.always(responseOf(200, "payload"))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](credentialled, RetryEligibility.IdempotentOnly)

    assertEquals(result, Right("payload"))
    assertEquals(
      http.uris,
      Vector("https://codeberg.org/api/v1/repos/owner/name/issues?page=1&token=***"),
    )

  test("query parameters whose names are altered by secret scrubbing still mask sensitive values"):
    given Decode[String] = body => Right(body.text)
    val shortSecret      = ApiToken.from("ok").getOrElse(fail("valid test token"))
    val keySecret        = ApiToken.from("mykey").getOrElse(fail("valid test token"))
    val base             = BaseUri.from("https://codeberg.org/api/v1").getOrElse(fail("valid test base uri"))

    val shortPort = FakeHttpPort.always(responseOf(200, "payload"))
    val shortPipe = ApiPipeline[Exec.Result](
      shortPort,
      config.copy(auth = Auth.Token(shortSecret), baseUri = base),
      FakeTimer(0L),
      silent,
      stubErrorBody,
    )(using Exec.eitherExec)(using JitterSource.Deterministic)
    val shortReq  = listing.copy(query = List(("token", "raw-token"), ("other", "ok")))
    assertEquals(shortPipe.call[String](shortReq, RetryEligibility.IdempotentOnly), Right("payload"))
    assertEquals(
      shortPort.uris,
      Vector("https://codeberg.org/api/v1/repos/owner/name/issues?t%2A%2A%2Aen=***&other=%2A%2A%2A"),
    )

    val keyPort = FakeHttpPort.always(responseOf(200, "payload"))
    val keyPipe = ApiPipeline[Exec.Result](
      keyPort,
      config.copy(auth = Auth.Token(keySecret), baseUri = base),
      FakeTimer(0L),
      silent,
      stubErrorBody,
    )(using Exec.eitherExec)(using JitterSource.Deterministic)
    val keyReq  = listing.copy(query = List(("mykey", "val")))
    assertEquals(keyPipe.call[String](keyReq, RetryEligibility.IdempotentOnly), Right("payload"))
    assertEquals(keyPort.uris, Vector("https://codeberg.org/api/v1/repos/owner/name/issues?%2A%2A%2A=val"))

  test(
    "a sensitive query parameter whose name matches a configured secret renders literal *** without percent-encoding"
  ):
    given Decode[String] = body => Right(body.text)
    val tokenSecret      = ApiToken.from("token").getOrElse(fail("valid test token"))
    val base             = BaseUri.from("https://codeberg.org/api/v1").getOrElse(fail("valid test base uri"))
    val port             = FakeHttpPort.always(responseOf(200, "payload"))
    val pipe             = ApiPipeline[Exec.Result](
      port,
      config.copy(auth = Auth.Token(tokenSecret), baseUri = base),
      FakeTimer(0L),
      silent,
      stubErrorBody,
    )(using Exec.eitherExec)(using JitterSource.Deterministic)
    val req              = listing.copy(query = List(("token", "val")))

    assertEquals(pipe.call[String](req, RetryEligibility.IdempotentOnly), Right("payload"))
    assertEquals(port.uris, Vector("https://codeberg.org/api/v1/repos/owner/name/issues?%2A%2A%2A=***"))

  test("the URI is scrubbed per segment, per query parameter, and across boundaries when auth carries secrets"):
    given Decode[String] = body => Right(body.text)
    val secret           = "sec/ret"
    val token            = ApiToken.from(secret).getOrElse(fail("valid test token"))
    val base             = BaseUri.from("https://codeberg.org/api/v1").getOrElse(fail("valid test base uri"))
    val authedConfig     = config.copy(auth = Auth.Token(token), baseUri = base)
    val http             = FakeHttpPort.always(responseOf(200, "payload"))
    val pipeline         = ApiPipeline[Exec.Result](http, authedConfig, FakeTimer(0L), silent, stubErrorBody)(using
      Exec.eitherExec)(using JitterSource.Deterministic)
    val request          = CodebergRequest(
      operation = "repos.get",
      method    = HttpMethod.Get,
      path      = List("repos", s"pre $secret", "sec", "ret"),
      query     = List(("Token", "raw-token"), ("q", s"find $secret"), ("ok", "a b")),
      headers   = Nil,
      body      = None,
    )

    val result = pipeline.call[String](request, RetryEligibility.IdempotentOnly)

    assertEquals(result, Right("payload"))
    assertEquals(
      http.uris,
      Vector("https://codeberg.org/api/v1/repos/pre%20%2A%2A%2A/***?Token=***&q=find%20%2A%2A%2A&ok=a%20b"),
    )

  test("an ordinary call reads its body under the configured response bound"):
    given Decode[String] = body => Right(body.text)
    val http             = FakeHttpPort.always(responseOf(200, "payload"))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    assertEquals(result, Right("payload"))
    assertEquals(http.bounds, Vector(config.maxResponseBodyBytes))

  test("every entry point reads its body under the bound of its kind"):
    val bounded                                = config.copy(maxResponseBodyBytes = 1000L, maxDownloadBodyBytes = 5000L)
    val text: Decode[String]                   = body => Right(body.text)
    val items: Decode[Vector[String]]          = _    => Right(Vector.empty)
    val envelope: Decode[ListEnvelope[String]] = _    => Right(ListEnvelope(Vector.empty, None))
    val eligibility                            = RetryEligibility.IdempotentOnly
    val response                               = bounded.maxResponseBodyBytes
    val download                               = bounded.maxDownloadBodyBytes
    val entryPoints: Vector[(String, ApiPipeline[Exec.Result] => Exec.Result[Any], Long)] = Vector(
      ("call", _.call[String](listing, eligibility)(using text), response),
      ("callSensitive", _.callSensitive[String](listing, eligibility)(using text), response),
      ("callUnit", _.callUnit(listing, eligibility), response),
      ("callUnitSensitive", _.callUnitSensitive(listing, eligibility), response),
      ("callStatus", _.callStatus(listing, eligibility, true)(PartialFunction.empty), response),
      ("callPage", _.callPage[String](listing, PageParams.First)(using items), response),
      ("callPageSensitive", _.callPageSensitive[String](listing, PageParams.First)(using items), response),
      ("callEnvelopePage", _.callEnvelopePage[String](listing, PageParams.First)(using envelope), response),
      (
        "callEnvelopePageSensitive",
        _.callEnvelopePageSensitive[String](listing, PageParams.First)(using envelope),
        response,
      ),
      ("callDownload", _.callDownload(listing), download),
      ("callDownloadSensitive", _.callDownloadSensitive(listing), download),
    )

    entryPoints.foreach: (entry, invoke, expected) =>
      val http     = FakeHttpPort.always(responseOf(200, "payload"))
      val pipeline = ApiPipeline[Exec.Result](http, bounded, FakeTimer(0L), silent, stubErrorBody)(using
        Exec.eitherExec)(using JitterSource.Deterministic)

      assert(invoke(pipeline).isRight, entry)
      assertEquals(http.bounds, Vector(expected), entry)

  test("a 404 becomes an Api failure carrying the parsed error body and the request id"):
    given Decode[String] = body => Right(body.text)
    val http             = FakeHttpPort.always(responseOf(404, forgejoErrorBody, "x-request-id" -> List("abc123")))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    assertEquals(
      result,
      Left(
        CodebergError.Api(
          contextOf("issues.list", HttpMethod.Get, Some("abc123")),
          404,
          ApiErrorBody(Some("GetUserByName"), Some("https://codeberg.org/api/swagger"), List(forgejoErrorBody)),
          None,
        )
      ),
    )
    assertEquals(http.sends, 1)

  test("a 500 is attempted again and the later success is returned"):
    given Decode[String] = body => Right(body.text)
    val timer            = FakeTimer(0L)
    val http             = FakeHttpPort(Vector(Right(responseOf(500, "boom")), Right(responseOf(200, "payload"))))

    val result = pipelineOf(http, timer, silent, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    assertEquals(result, Right("payload"))
    assertEquals(http.sends, 2)
    assertEquals(timer.sleeps, Vector(250.millis))

  test("a 429 is retried after the delay the server asked for"):
    given Decode[String] = body => Right(body.text)
    val timer            = FakeTimer(0L)

    val http = FakeHttpPort(
      Vector(
        Right(responseOf(429, "slow down", "retry-after" -> List("2"))),
        Right(responseOf(200, "payload")),
      )
    )

    val result = pipelineOf(http, timer, silent, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    assertEquals(result, Right("payload"))
    assertEquals(timer.sleeps, Vector(2.seconds))

  test("the Retry-After the server sent reaches the caller on the error"):
    val http = FakeHttpPort.always(responseOf(429, "slow down", "retry-after" -> List("2")))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .callUnit(creation, RetryEligibility.Never)

    result match
      case Left(CodebergError.Api(_, 429, _, retryAfter)) => assertEquals(retryAfter, Some(2.seconds))
      case other                                          => fail(s"expected a 429 carrying Retry-After, got $other")

  test("a mutating call is not repeated under IdempotentOnly, whatever the status"):
    val timer = FakeTimer(0L)
    val http  = FakeHttpPort.always(responseOf(503, "unavailable"))

    val result = pipelineOf(http, timer, silent, stubErrorBody)
      .callUnit(creation, RetryEligibility.IdempotentOnly)

    result match
      case Left(CodebergError.Api(ctx, 503, _, _)) =>
        assertEquals(ctx.operation, "issues.create")
        assertEquals(ctx.method, HttpMethod.Post)
      case other => fail(s"expected the unwrapped 503 of the single attempt, got $other")
    assertEquals(http.sends, 1)
    assertEquals(timer.sleeps, Vector.empty[FiniteDuration])

  test("a body that does not decode becomes DecodingFailed with a snippet bounded at MaxSnippetLength"):
    given Decode[String] = _ => Left(DecodeFailure(JsonPath.of("items"), "expected an array"))
    val http             = FakeHttpPort.always(responseOf(200, "x" * 2000))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    result match
      case Left(CodebergError.DecodingFailed(ctx, snippet, path, cause)) =>
        assertEquals(ctx, contextOf("issues.list", HttpMethod.Get, None))
        assertEquals(snippet.length, CodebergError.MaxSnippetLength)
        assertEquals(path, JsonPath.of("items"))
        assertEquals(cause, "expected an array")
      case other                                                         =>
        fail(s"expected a decoding failure, got $other")

    assertEquals(http.sends, 1)

  test("a decode path whose rendering exceeds MaxSnippetLength is reported as the root"):
    given Decode[String] = _ => Left(DecodeFailure(JsonPath.Root.field("k" * 600), "r"))
    val http             = FakeHttpPort.always(responseOf(200, "{}"))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    result match
      case Left(CodebergError.DecodingFailed(_, _, path, cause)) =>
        assertEquals(path, JsonPath.Root)
        assertEquals(cause, "r")
      case other                                                 => fail(s"expected a decoding failure, got $other")

  test("a decode reason beyond MaxSnippetLength is clipped while a short path is kept"):
    given Decode[String] = _ => Left(DecodeFailure(JsonPath.Root.field("items"), "x" * 600))
    val http             = FakeHttpPort.always(responseOf(200, "{}"))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    result match
      case Left(CodebergError.DecodingFailed(_, _, path, cause)) =>
        assertEquals(path, JsonPath.Root.field("items"))
        assertEquals(cause, "x" * CodebergError.MaxSnippetLength)
      case other                                                 => fail(s"expected a decoding failure, got $other")

  test("a sensitive body is replaced by the placeholder, never excerpted"):
    val credential = "gto_thisisarealtoken"
    val payload    = s"""{"sha1": "$credential"}"""

    given Decode[String] =
      Decode.sensitive(_ => Left(DecodeFailure(JsonPath.of("id"), "no such field")))

    val http = FakeHttpPort.always(responseOf(201, payload))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](creation, RetryEligibility.Never)

    result match
      case Left(error @ CodebergError.DecodingFailed(_, snippet, path, cause)) =>
        assertEquals(snippet, ApiPipeline.redactedSnippet(payload.length))
        assertEquals(path, JsonPath.Root)
        assert(!cause.contains("no such field"), "sensitive reader reasons must be withheld")
        assert(!error.describe.contains(credential), s"the body reached the rendered failure: ${error.describe}")
      case other                                                               =>
        fail(s"expected a decoding failure, got $other")

  test("the placeholder is what a telemetry sink observes, not only what the caller receives"):
    val credential = "gto_thisisarealtoken"

    given Decode[String] = Decode.sensitive(_ => Left(DecodeFailure(JsonPath.Root, "not an object")))

    val http      = FakeHttpPort.always(responseOf(201, s"""{"sha1": "$credential"}"""))
    val telemetry = RecordingTelemetry(failing = false)

    pipelineOf(http, FakeTimer(0L), telemetry, stubErrorBody)
      .call[String](creation, RetryEligibility.Never)
      .discard

    val rendered = telemetry.observed.map(_.describe)

    assert(rendered.nonEmpty, "the sink observed no failure at all")
    rendered.foreach(line => assert(!line.contains(credential), s"a credential was observed: $line"))

  test("an ordinary decoder keeps its excerpt, because that is what makes a failure diagnosable"):
    given Decode[String] = _ => Left(DecodeFailure(JsonPath.Root, "not an object"))
    val http             = FakeHttpPort.always(responseOf(200, """{"unexpected": true}"""))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.Never)

    result match
      case Left(CodebergError.DecodingFailed(_, snippet, _, _)) => assertEquals(snippet, """{"unexpected": true}""")
      case other                                                => fail(s"expected a decoding failure, got $other")

  test("a decoding failure is never attempted again"):
    given Decode[String] = _ => Left(DecodeFailure(JsonPath.Root, "not an object"))
    val http             = FakeHttpPort.always(responseOf(200, "{}"))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.AlwaysRetry)

    result match
      case Left(CodebergError.DecodingFailed(_, _, _, _)) => ()
      case other                                          => fail(s"expected an unwrapped decoding failure, got $other")
    assertEquals(http.sends, 1)

  test("a request that never reaches the server becomes a Transport failure"):
    given Decode[String] = body => Right(body.text)
    val cause            = TransportCause.Tls("certificate expired")
    val http             = FakeHttpPort.broken(TransportFailure(cause))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    assertEquals(result, Left(CodebergError.Transport(contextOf("issues.list", HttpMethod.Get, None), cause)))
    assertEquals(http.sends, 1)

  test("a transport detail already clipped to the bound keeps its truncation marker"):
    given Decode[String] = body => Right(body.text)
    val clipped          = "y".repeat(DiagnosticRedaction.MaxCauseDetailLength - 3) + "..."
    val cause            = TransportCause.Tls(clipped)
    val http             = FakeHttpPort.broken(TransportFailure(cause))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    assertEquals(clipped.length, DiagnosticRedaction.MaxCauseDetailLength)
    assertEquals(result, Left(CodebergError.Transport(contextOf("issues.list", HttpMethod.Get, None), cause)))

  test("a transport detail beyond the bound is clipped to it"):
    given Decode[String] = body => Right(body.text)
    val http             = FakeHttpPort.broken(TransportFailure(TransportCause.Tls("y".repeat(300))))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    val clipped = TransportCause.Tls("y".repeat(DiagnosticRedaction.MaxCauseDetailLength))
    assertEquals(result, Left(CodebergError.Transport(contextOf("issues.list", HttpMethod.Get, None), clipped)))

  test("a transport failure that keeps recurring ends as RetriesExhausted preserving the last failure"):
    given Decode[String] = body => Right(body.text)
    val cause            = TransportCause.Timeout("read timed out")
    val http             = FakeHttpPort.broken(TransportFailure(cause))
    val context          = contextOf("issues.list", HttpMethod.Get, None)

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    assertEquals(result, Left(CodebergError.RetriesExhausted(context, 3, CodebergError.Transport(context, cause))))
    assertEquals(http.sends, 3)

  test("a successful call reports a request and a response and no error"):
    given Decode[String] = body => Right(body.text)
    val telemetry        = RecordingTelemetry(failing = false)
    val http             = FakeHttpPort.always(responseOf(200, "payload"))

    val result = pipelineOf(http, FakeTimer(0L), telemetry, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    assertEquals(result, Right("payload"))
    assertEquals(telemetry.events, Vector("request issues.list", "response 200"))

  test("a failing call reports the attempt in order and then the failure the caller receives"):
    given Decode[String] = body => Right(body.text)
    val telemetry        = RecordingTelemetry(failing = false)
    val http             = FakeHttpPort.always(responseOf(404, forgejoErrorBody))

    val result = pipelineOf(http, FakeTimer(0L), telemetry, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    assert(result.isLeft)
    assertEquals(telemetry.events, Vector("request issues.list", "response 404", "error Api", "error Api"))

  test("a retried call reports one request and one response per attempt"):
    given Decode[String] = body => Right(body.text)
    val telemetry        = RecordingTelemetry(failing = false)
    val http             = FakeHttpPort(Vector(Right(responseOf(503, "down")), Right(responseOf(200, "payload"))))

    val result = pipelineOf(http, FakeTimer(0L), telemetry, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    assertEquals(result, Right("payload"))
    assertEquals(
      telemetry.events,
      Vector("request issues.list", "response 503", "error Api", "request issues.list", "response 200"),
    )

  test("a telemetry sink that fails does not fail the call it is only watching"):
    given Decode[String] = body => Right(body.text)
    val telemetry        = RecordingTelemetry(failing = true)
    val http             = FakeHttpPort.always(responseOf(200, "payload"))

    val result = pipelineOf(http, FakeTimer(0L), telemetry, stubErrorBody)
      .call[String](listing, RetryEligibility.IdempotentOnly)

    assertEquals(result, Right("payload"))
    assertEquals(telemetry.events, Vector("request issues.list", "response 200"))

  test("an error body the parser cannot read falls back to Empty and never masks the status"):
    given Decode[String] = body => Right(body.text)
    val http             = FakeHttpPort.always(responseOf(422, "<html>not json</html>"))

    val result = pipelineOf(http, FakeTimer(0L), silent, failingErrorBody)
      .call[String](listing, RetryEligibility.Never)

    assertEquals(
      result,
      Left(CodebergError.Api(contextOf("issues.list", HttpMethod.Get, None), 422, ApiErrorBody.Empty, None)),
    )

  test("an error body beyond the bound is withheld without handing a clipped credential to the parser"):
    // A reverse proxy answering a 502 with a multi-megabyte page must not make
    // every failed attempt decode and parse the whole of it.
    given Decode[String]                  = body => Right(body.text)
    val handed                            = AtomicLong(0L)
    val recording: String => ApiErrorBody = text =>
      handed.set(text.length.toLong)
      sys.error("not an error object")
    val http = FakeHttpPort.always(responseOf(502, "<html>" + "x".repeat(4 * ApiPipeline.MaxErrorBodyBytes)))

    val result = pipelineOf(http, FakeTimer(0L), silent, recording).call[String](listing, RetryEligibility.Never)

    assertEquals(handed.get(), 0L)
    assertEquals(
      result,
      Left(CodebergError.Api(contextOf("issues.list", HttpMethod.Get, None), 502, ApiErrorBody.Empty, None)),
    )

  test("an error body within the bound reaches the parser whole"):
    given Decode[String] = body => Right(body.text)
    val http             = FakeHttpPort.always(responseOf(404, forgejoErrorBody))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody).call[String](listing, RetryEligibility.Never)

    result match
      case Left(CodebergError.Api(_, 404, body, _)) => assertEquals(body.errors, List(forgejoErrorBody))
      case other                                    => fail(s"expected a 404, got $other")

  test("every parsed error detail reaches the caller, each clipped, so describe can count the elided tail"):
    // A 422 with more field errors than describe shows must still say how many it left out.
    given Decode[String]                   = body => Right(body.text)
    val long                               = "z" * 600
    val manyErrors: String => ApiErrorBody =
      _ => ApiErrorBody(Some("m" * 600), Some("u" * 600), List.tabulate(11)(i => s"e$i") :+ long)
    val http = FakeHttpPort.always(responseOf(422, "{}"))

    val result = pipelineOf(http, FakeTimer(0L), silent, manyErrors).call[String](listing, RetryEligibility.Never)

    result match
      case Left(error @ CodebergError.Api(_, 422, body, _)) =>
        assertEquals(
          body,
          ApiErrorBody(
            Some("m" * CodebergError.MaxSnippetLength),
            Some("u" * CodebergError.MaxSnippetLength),
            List.tabulate(11)(i => s"e$i") :+ long.take(CodebergError.MaxSnippetLength),
          ),
        )
        assert(error.describe.contains("; and 4 more)"), error.describe)
      case other                                            => fail(s"expected a 422, got $other")

  test("an error body of exactly the bound reaches the parser whole"):
    given Decode[String]                  = body => Right(body.text)
    val handed                            = AtomicLong(0L)
    val recording: String => ApiErrorBody = text =>
      handed.set(text.length.toLong)
      ApiErrorBody.Empty
    val http                              = FakeHttpPort.always(responseOf(502, "x" * ApiPipeline.MaxErrorBodyBytes))

    pipelineOf(http, FakeTimer(0L), silent, recording).call[String](listing, RetryEligibility.Never).discard

    assertEquals(handed.get(), ApiPipeline.MaxErrorBodyBytes.toLong)

  test("an error body one byte beyond the bound is withheld without consulting the parser"):
    given Decode[String]                  = body => Right(body.text)
    val handed                            = AtomicLong(0L)
    val recording: String => ApiErrorBody = text =>
      handed.set(text.length.toLong)
      ApiErrorBody(Some("parsed"), None, Nil)
    val http = FakeHttpPort.always(responseOf(502, "x" * (ApiPipeline.MaxErrorBodyBytes + 1)))

    val result = pipelineOf(http, FakeTimer(0L), silent, recording).call[String](listing, RetryEligibility.Never)

    assertEquals(handed.get(), 0L)
    assertEquals(
      result,
      Left(CodebergError.Api(contextOf("issues.list", HttpMethod.Get, None), 502, ApiErrorBody.Empty, None)),
    )

  test("an empty error body becomes Empty without consulting the parser"):
    given Decode[String] = body => Right(body.text)
    val http             = FakeHttpPort.always(responseOf(500, "   "))

    val result = pipelineOf(http, FakeTimer(0L), silent, failingErrorBody)
      .call[String](listing, RetryEligibility.Never)

    assertEquals(
      result,
      Left(CodebergError.Api(contextOf("issues.list", HttpMethod.Get, None), 500, ApiErrorBody.Empty, None)),
    )

  test("callUnit succeeds on a 204 and never looks at the body"):
    val http = FakeHttpPort.always(responseOf(204, "an unexpected payload"))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .callUnit(listing, RetryEligibility.IdempotentOnly)

    assertEquals(result, Right(()))

  test("callUnit classifies a non-2xx exactly as call does"):
    val http = FakeHttpPort.always(responseOf(403, forgejoErrorBody))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .callUnit(listing, RetryEligibility.Never)

    assertEquals(
      result,
      Left(
        CodebergError.Api(
          contextOf("issues.list", HttpMethod.Get, None),
          403,
          ApiErrorBody(Some("GetUserByName"), Some("https://codeberg.org/api/swagger"), List(forgejoErrorBody)),
          None,
        )
      ),
    )

  test("callStatus answers a status it was told to, as a success that reports no error and is not retried"):
    val http      = FakeHttpPort.always(responseOf(404, forgejoErrorBody))
    val telemetry = RecordingTelemetry(failing = false)

    val result = pipelineOf(http, FakeTimer(0L), telemetry, stubErrorBody)
      .callStatus(listing, RetryEligibility.IdempotentOnly, true):
        case 404 => false

    assertEquals(result, Right(false))
    assertEquals(telemetry.events, Vector("request issues.list", "response 404"))
    assertEquals(http.sends, 1)

  test("callStatus still fails an unanswered status, final telemetry report included"):
    val http      = FakeHttpPort.always(responseOf(403, forgejoErrorBody))
    val telemetry = RecordingTelemetry(failing = false)

    val result = pipelineOf(http, FakeTimer(0L), telemetry, stubErrorBody)
      .callStatus(listing, RetryEligibility.IdempotentOnly, true):
        case 404 => false

    result match
      case Left(CodebergError.Api(_, status, _, _)) => assertEquals(status, 403)
      case other                                    => fail(s"expected an Api failure, got $other")
    assertEquals(telemetry.events, Vector("request issues.list", "response 403", "error Api", "error Api"))

  test("callPage assembles a page from the response headers, not from the item count"):
    given Decode[Vector[Int]] = _ => Right(Vector(1, 2, 3))

    val http = FakeHttpPort.always(
      responseOf(
        200,
        "[1,2,3]",
        "link"          -> List("<https://codeberg.org/api/v1/x?limit=50&page=2>; rel=\"next\""),
        "x-total-count" -> List("1589"),
      )
    )

    val params = PageParams(PageNumber.First, PageSize.from(50).getOrElse(PageSize.Default))
    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody).callPage[Int](listing, params)

    result match
      case Right(page) =>
        assertEquals(page.items, Vector(1, 2, 3))
        assertEquals(page.params, params)
        assertEquals(page.totalCount, Some(1589))
        assertEquals(page.nextPage, PageNumber.from(2).toOption)
        assertEquals(page.isLast, false)
      case Left(error) =>
        fail(s"expected a page, got $error")

  test("callPage reports the last page when the response carried no next relation"):
    given Decode[Vector[Int]] = _ => Right(Vector.empty[Int])
    val http                  = FakeHttpPort.always(responseOf(200, "[]"))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .callPage[Int](listing, PageParams.First)

    result match
      case Right(page) => assertEquals(page.isLast, true)
      case Left(error) => fail(s"expected a page, got $error")

  test("callPage synthesises the next page from x-total-count when the response offered no Link header"):
    given Decode[Vector[Int]] = _ => Right(Vector(1, 2, 3))
    val http                  = FakeHttpPort.always(responseOf(200, "[1,2,3]", "x-total-count" -> List("10")))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody).callPage[Int](listing, PageParams.First)

    result match
      case Right(page) =>
        assertEquals(page.totalCount, Some(10))
        assertEquals(page.nextPage, PageNumber.from(2).toOption)
      case Left(error) =>
        fail(s"expected a page, got $error")

  test("callEnvelopePage takes the total from the envelope when no header carries one"):
    given Decode[ListEnvelope[Int]] = _ => Right(ListEnvelope(Vector(1, 2, 3), Some(4210)))
    val http                        = FakeHttpPort.always(responseOf(200, """{"tree":[1,2,3],"total_count":4210}"""))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody).callEnvelopePage[Int](listing, PageParams.First)

    result match
      case Right(page) =>
        assertEquals(page.items, Vector(1, 2, 3))
        assertEquals(page.totalCount, Some(4210))
        assertEquals(page.nextPage, PageNumber.from(2).toOption)
        assertEquals(page.isLast, false)
      case Left(error) =>
        fail(s"expected a page, got $error")

  test("callEnvelopePage is retried and classified exactly as callPage"):
    given Decode[ListEnvelope[Int]] = _ => Right(ListEnvelope(Vector(1), None))
    val http = FakeHttpPort(Vector(Right(responseOf(503, "")), Right(responseOf(200, """{"tree":[1]}"""))))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody).callEnvelopePage[Int](listing, PageParams.First)

    assertEquals(result.map(_.items), Right(Vector(1)))
    assertEquals(http.sends, 2)

  test("callPage reports a body that does not decode as DecodingFailed"):
    given Decode[Vector[Int]] = _ => Left(DecodeFailure(JsonPath.Root.index(0), "expected a number"))
    val http                  = FakeHttpPort.always(responseOf(200, """["not a number"]"""))

    val result = pipelineOf(http, FakeTimer(0L), silent, stubErrorBody)
      .callPage[Int](listing, PageParams.First)

    result match
      case Left(CodebergError.DecodingFailed(_, snippet, path, _)) =>
        assertEquals(snippet, """["not a number"]""")
        assertEquals(path, JsonPath.Root.index(0))
      case other                                                   =>
        fail(s"expected a decoding failure, got $other")

  test("the duration on a call context is measured with the timer around the send"):
    given Decode[String] = body => Right(body.text)
    val http             = FakeHttpPort.always(responseOf(404, forgejoErrorBody))

    val result = pipelineOf(http, SteppingTimer(7L), silent, stubErrorBody)
      .call[String](listing, RetryEligibility.Never)

    result match
      case Left(CodebergError.Api(ctx, _, _, _)) => assertEquals(ctx.durationMs, 7L)
      case other                                 => fail(s"expected an Api failure, got $other")

  test("callEnvelopePage reports a body that does not decode as DecodingFailed with call context"):
    given Decode[ListEnvelope[Int]] = _ => Left(DecodeFailure(JsonPath.Root.field("data"), "expected array"))
    val http                        = FakeHttpPort.always(
      responseOf(200, """{"data":"bad"}""", "x-request-id" -> List("req-env-1"))
    )

    val result = pipelineOf(http, SteppingTimer(5L), silent, stubErrorBody)
      .callEnvelopePage[Int](listing, PageParams.First)

    result match
      case Left(CodebergError.DecodingFailed(ctx, snippet, path, _)) =>
        assertEquals(ctx.requestId, Some("req-env-1"))
        assertEquals(ctx.durationMs, 5L)
        assertEquals(snippet, """{"data":"bad"}""")
        assertEquals(path, JsonPath.Root.field("data"))
      case other                                                     =>
        fail(s"expected a decoding failure, got $other")

  test("Telemetry.noOp bypasses attempt and observation hops on both success and failure"):
    given Decode[String] = body => Right(body.text)

    def runWithCountingExec(telemetry: Telemetry[Exec.Result], http: HttpPort[Exec.Result])
        : (Exec.Result[String], Long, Long, Long) =
      val attempts = AtomicLong(0L)
      val maps     = AtomicLong(0L)
      val flatMaps = AtomicLong(0L)
      val counting = new Exec[Exec.Result]:
        override def pure[A](value: A): Exec.Result[A]                        = Exec.eitherExec.pure(value)
        override def raise[A](error: CodebergError): Exec.Result[A]           = Exec.eitherExec.raise(error)
        override def suspend[A](thunk: () => Exec.Result[A]): Exec.Result[A]  = Exec.eitherExec.suspend(thunk)
        override def map[A, B](fa: Exec.Result[A])(f: A => B): Exec.Result[B] =
          maps.incrementAndGet().discard
          Exec.eitherExec.map(fa)(f)
        override def flatMap[A, B](fa: Exec.Result[A])(f: A => Exec.Result[B]): Exec.Result[B] =
          flatMaps.incrementAndGet().discard
          Exec.eitherExec.flatMap(fa)(f)
        override def attempt[A](fa: Exec.Result[A]): Exec.Result[Either[CodebergError, A]]     =
          attempts.incrementAndGet().discard
          Exec.eitherExec.attempt(fa)

      val pipeline = ApiPipeline[Exec.Result](http, config, FakeTimer(0L), telemetry, stubErrorBody)(using counting)(
        using JitterSource.Deterministic
      )
      val result   = pipeline.call[String](listing, RetryEligibility.Never)
      (result, attempts.get(), maps.get(), flatMaps.get())

    val okHttp                  = FakeHttpPort.always(responseOf(200, "ok"))
    val (okNoOp, a1, m1, fm1)   = runWithCountingExec(silent, okHttp)
    val (okActive, a2, m2, fm2) = runWithCountingExec(RecordingTelemetry(failing = false), okHttp)
    assertEquals(okNoOp, Right("ok"))
    assertEquals(okActive, Right("ok"))
    assertEquals(a1, 0L)
    assertEquals(m1, 0L)
    assert(fm1 < fm2, s"expected fewer flatMaps for noOp ($fm1) than active telemetry ($fm2)")
    assert(a2 > 0L && m2 > 0L, "active telemetry should use attempt and map hops")

    val errHttp                  = FakeHttpPort.always(responseOf(404, forgejoErrorBody))
    val (errNoOp, a3, m3, fm3)   = runWithCountingExec(silent, errHttp)
    val (errActive, a4, m4, fm4) = runWithCountingExec(RecordingTelemetry(failing = false), errHttp)
    assert(errNoOp.isLeft && errActive.isLeft)
    assertEquals(a3, 0L)
    assertEquals(m3, 0L)
    assert(fm3 < fm4, s"expected fewer flatMaps for noOp failure ($fm3) than active telemetry ($fm4)")
    assert(a4 > 0L && m4 > 0L, "active telemetry should observe attempt, response, and errors")

  test("snippetOf keeps an excerpt for ordinary responses and redacts sensitive ones"):
    val body = ResponseBody.utf8("x" * (CodebergError.MaxSnippetLength + 10))
    assertEquals(ApiPipeline.snippetOf(body, false), "x" * CodebergError.MaxSnippetLength)
    assertEquals(ApiPipeline.snippetOf(body, true), ApiPipeline.redactedSnippet(body.size))

  test("elapsedMillis clamps negative deltas to 0 and signed Long wraparound to Long.MaxValue"):
    assertEquals(ApiPipeline.elapsedMillis(100L, 100L), 0L)
    assertEquals(ApiPipeline.elapsedMillis(100L, 99L), 0L)
    assertEquals(ApiPipeline.elapsedMillis(100L, 125L), 25L)
    assertEquals(ApiPipeline.elapsedMillis(-10L, Long.MaxValue), Long.MaxValue)
    assertEquals(ApiPipeline.elapsedMillis(Long.MinValue, 0L), Long.MaxValue)

  test("IgnoresRedactedUri receives empty URI with Telemetry.noOp while failures and telemetry still get redacted URI"):
    given Decode[String] = body =>
      if body.text == "bad" then Left(DecodeFailure(JsonPath.Root, "bad")) else Right(body.text)

    val okPort   = SilentUriFakeHttpPort(Vector(Right(responseOf(200, "ok"))))
    val okResult = pipelineOf(okPort, FakeTimer(0L), silent, stubErrorBody)
      .call[String](credentialled, RetryEligibility.IdempotentOnly)
    assertEquals(okResult, Right("ok"))
    assertEquals(okPort.uris, Vector(""))

    val apiErrPort   = SilentUriFakeHttpPort(Vector(Right(responseOf(404, forgejoErrorBody))))
    val apiErrResult = pipelineOf(apiErrPort, FakeTimer(0L), silent, stubErrorBody)
      .call[String](credentialled, RetryEligibility.Never)
    assertEquals(apiErrPort.uris, Vector(""))
    apiErrResult match
      case Left(CodebergError.Api(ctx, 404, _, _)) =>
        assertEquals(ctx.uri, "https://codeberg.org/api/v1/repos/owner/name/issues?page=1&token=***")
      case other                                   => fail(s"expected 404 Api failure, got $other")

    val decodeErrPort   = SilentUriFakeHttpPort(Vector(Right(responseOf(200, "bad"))))
    val decodeErrResult = pipelineOf(decodeErrPort, FakeTimer(0L), silent, stubErrorBody)
      .call[String](credentialled, RetryEligibility.Never)
    assertEquals(decodeErrPort.uris, Vector(""))
    decodeErrResult match
      case Left(CodebergError.DecodingFailed(ctx, _, _, _)) =>
        assertEquals(ctx.uri, "https://codeberg.org/api/v1/repos/owner/name/issues?page=1&token=***")
      case other                                            => fail(s"expected DecodingFailed, got $other")

    val cause              = TransportCause.Timeout("timed out")
    val transportErrPort   = SilentUriFakeHttpPort(Vector(Left(TransportFailure(cause))))
    val transportErrResult = pipelineOf(transportErrPort, FakeTimer(0L), silent, stubErrorBody)
      .call[String](credentialled, RetryEligibility.IdempotentOnly)
    assertEquals(transportErrPort.uris, Vector("", "", ""))
    val expectedRedacted   = CallContext(
      "issues.list",
      HttpMethod.Get,
      "https://codeberg.org/api/v1/repos/owner/name/issues?page=1&token=***",
      None,
      0L,
    )
    assertEquals(
      transportErrResult,
      Left(CodebergError.RetriesExhausted(expectedRedacted, 3, CodebergError.Transport(expectedRedacted, cause))),
    )

    val telemetryPort = SilentUriFakeHttpPort(Vector(Right(responseOf(200, "ok"))))
    val telemetry     = RecordingTelemetry(failing = false)
    val telResult     = pipelineOf(telemetryPort, FakeTimer(0L), telemetry, stubErrorBody)
      .call[String](credentialled, RetryEligibility.Never)
    assertEquals(telResult, Right("ok"))
    assertEquals(telemetryPort.uris, Vector("https://codeberg.org/api/v1/repos/owner/name/issues?page=1&token=***"))
    assertEquals(telemetry.events, Vector("request issues.list", "response 200"))

  test("silent successes skip the post-send Timer.nowMillis read while failures and active telemetry still read it"):
    given Decode[String] = body =>
      if body.text == "bad" then Left(DecodeFailure(JsonPath.Root, "bad")) else Right(body.text)

    val okTimer = CountingTimer()
    val okRes   = pipelineOf(FakeHttpPort.always(responseOf(200, "ok")), okTimer, silent, stubErrorBody)
      .call[String](listing, RetryEligibility.Never)
    assertEquals(okRes, Right("ok"))
    assertEquals(okTimer.reads, 1L)

    val statusTimer = CountingTimer()
    val statusRes   = pipelineOf(FakeHttpPort.always(responseOf(404, "")), statusTimer, silent, stubErrorBody)
      .callStatus(listing, RetryEligibility.Never, true):
        case 404 => false
    assertEquals(statusRes, Right(false))
    assertEquals(statusTimer.reads, 1L)

    val decodeErrTimer = CountingTimer()
    val decodeErrRes   = pipelineOf(FakeHttpPort.always(responseOf(200, "bad")), decodeErrTimer, silent, stubErrorBody)
      .call[String](listing, RetryEligibility.Never)
    assert(decodeErrRes.isLeft)
    assertEquals(decodeErrTimer.reads, 2L)

    val apiErrTimer = CountingTimer()
    val apiErrRes   =
      pipelineOf(FakeHttpPort.always(responseOf(404, forgejoErrorBody)), apiErrTimer, silent, stubErrorBody)
        .call[String](listing, RetryEligibility.Never)
    assert(apiErrRes.isLeft)
    assertEquals(apiErrTimer.reads, 2L)

    val transportErrTimer = CountingTimer()
    val transportErrRes   = pipelineOf(
      FakeHttpPort.broken(TransportFailure(TransportCause.Tls("tls"))),
      transportErrTimer,
      silent,
      stubErrorBody,
    ).call[String](listing, RetryEligibility.Never)
    assert(transportErrRes.isLeft)
    assertEquals(transportErrTimer.reads, 2L)

    val observedTimer = CountingTimer()
    val observedRes   = pipelineOf(
      FakeHttpPort.always(responseOf(200, "ok")),
      observedTimer,
      RecordingTelemetry(failing = false),
      stubErrorBody,
    ).call[String](listing, RetryEligibility.Never)
    assertEquals(observedRes, Right("ok"))
    assertEquals(observedTimer.reads, 2L)

  test("parsedErrorBody propagates boxed InterruptedException and fatal causes thrown by errorBody"):
    given Decode[String] = body => Right(body.text)
    val http             = FakeHttpPort.always(responseOf(422, """{"message":"bad"}"""))

    val boxedInterrupt = IllegalStateException("wrapper", InterruptedException("interrupted"))
    val interruptPipe  = pipelineOf(http, FakeTimer(0L), silent, _ => throw boxedInterrupt)
    val caughtInt      = intercept[IllegalStateException]:
      interruptPipe.call[String](listing, RetryEligibility.Never).discard
    assert(caughtInt.eq(boxedInterrupt))

    val suppressedInterrupt = IllegalStateException("suppressed-wrapper")
    suppressedInterrupt.addSuppressed(InterruptedException("cleanup"))
    val supPipe             = pipelineOf(http, FakeTimer(0L), silent, _ => throw suppressedInterrupt)
    val caughtSup           = intercept[IllegalStateException]:
      supPipe.call[String](listing, RetryEligibility.Never).discard
    assert(caughtSup.eq(suppressedInterrupt))

    val boxedFatal = IllegalStateException("fatal-wrapper", OutOfMemoryError("oom"))
    val fatalPipe  = pipelineOf(http, FakeTimer(0L), silent, _ => throw boxedFatal)
    val caughtFat  = intercept[IllegalStateException]:
      fatalPipe.call[String](listing, RetryEligibility.Never).discard
    assert(caughtFat.eq(boxedFatal))

private final class CountingTimer extends Timer[Exec.Result]:

  private val nowReads = AtomicLong(0L)

  def reads: Long = nowReads.get()

  override def nowMillis: Exec.Result[Long] = Right(nowReads.incrementAndGet())

  override def sleep(duration: FiniteDuration): Exec.Result[Unit] = Right(())

private final class SilentUriFakeHttpPort(outcomes: Vector[Either[TransportFailure, CodebergResponse]])
    extends HttpPort[Exec.Result],
      IgnoresRedactedUri:

  private val delegate = FakeHttpPort(outcomes)

  override def send(
      request: CodebergRequest,
      redactedUri: String,
      maxBodyBytes: Long,
  ): Exec.Result[Either[TransportFailure, CodebergResponse]] =
    delegate.send(request, redactedUri, maxBodyBytes)

  def uris: Vector[String] = delegate.uris

/** A [[Timer]] whose clock advances by a fixed step on every reading.
  *
  * The pipeline measures an attempt by reading the clock on either side of the send, so a timer that ticks between
  * readings is what proves the duration comes from [[Timer.nowMillis]] rather than from a system clock.
  */
private final class SteppingTimer(stepMillis: Long) extends Timer[Exec.Result]:

  private val clock = AtomicLong(0L)

  override def nowMillis: Exec.Result[Long] = Right(clock.getAndAdd(stepMillis))

  override def sleep(duration: FiniteDuration): Exec.Result[Unit] =
    clock.addAndGet(duration.toMillis).discard
    Right(())
