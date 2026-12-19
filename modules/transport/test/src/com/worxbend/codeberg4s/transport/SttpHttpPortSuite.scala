package com.worxbend.codeberg4s.transport

import com.worxbend.codeberg4s.BaseUri
import com.worxbend.codeberg4s.CodebergConfig
import com.worxbend.codeberg4s.HttpMethod
import com.worxbend.codeberg4s.TransportCause
import com.worxbend.codeberg4s.UserAgent
import com.worxbend.codeberg4s.ValidationError
import com.worxbend.codeberg4s.auth.ApiToken
import com.worxbend.codeberg4s.auth.Auth
import com.worxbend.codeberg4s.auth.Password
import com.worxbend.codeberg4s.core.CancelableTimer
import com.worxbend.codeberg4s.core.CodebergRequest
import com.worxbend.codeberg4s.core.CodebergResponse
import com.worxbend.codeberg4s.core.HttpPort
import com.worxbend.codeberg4s.core.IgnoresRedactedUri
import com.worxbend.codeberg4s.core.RequestBody
import com.worxbend.codeberg4s.core.ResponseBody
import com.worxbend.codeberg4s.core.Timer
import com.worxbend.codeberg4s.core.TransportFailure
import com.worxbend.codeberg4s.syntax.discard

import sttp.capabilities.Effect
import sttp.capabilities.StreamMaxLengthExceededException
import sttp.client4.testing.{BackendStub, RecordingBackend, ResponseStub}
import sttp.client4.wrappers.DelegateBackend
import sttp.client4.{Backend, GenericRequest, Response, ResponseException, SttpClientException, basicRequest}
import sttp.model.{Header, Method, ResponseMetadata, StatusCode, Uri}

import munit.FunSuite

import scala.collection.immutable.TreeMap
import scala.collection.mutable
import scala.collection.mutable.ListBuffer
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.{Duration, DurationInt, FiniteDuration}

import java.io.{ByteArrayInputStream, EOFException, IOException, UncheckedIOException, UnsupportedEncodingException}
import java.lang.ref.WeakReference
import java.net.http.HttpTimeoutException
import java.net.{
  ConnectException,
  MalformedURLException,
  SocketException,
  SocketTimeoutException,
  URI,
  URISyntaxException,
  UnknownHostException
}
import java.nio.channels.{ClosedByInterruptException, ClosedChannelException, UnresolvedAddressException}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import java.util.concurrent.{CancellationException, RejectedExecutionException, TimeoutException}
import javax.net.ssl.SSLException

/** Request-shape and failure-classification tests for [[SttpHttpPort]].
  *
  * Everything runs against `BackendStub`, so no test touches the network. Assertions are on what the adapter puts on
  * the wire — the URI, the headers, the method — because that is what silently breaks in a client library.
  */
final class SttpHttpPortSuite extends FunSuite:

  override def beforeEach(context: BeforeEach): Unit = Thread.interrupted().discard

  override def afterEach(context: AfterEach): Unit = Thread.interrupted().discard

  private val Secret: String = "cb-0123456789abcdef-secret"

  /** Runs stub callbacks on the calling thread, so a recorded interaction is visible as soon as the future completes. */
  private given ExecutionContext = ExecutionContext.parasitic

  /** A timer whose deadlines never fire, for every test that is not about the whole-exchange bound. */
  private val Idle: Timer[Future] = ManualTimer()

  /** A [[com.worxbend.codeberg4s.core.Timer]] whose sleeps complete only when the test says so, or fail on demand.
    *
    * The whole-exchange bound is a race between the send and a sleep on the timer, so the test has to hold both ends: a
    * stub backend that never answers, and a deadline it can fire by hand. Nothing here waits a real millisecond.
    */
  private final class ManualTimer extends Timer[Future]:
    private val armed = ListBuffer.empty[(FiniteDuration, Promise[Unit])]

    override def nowMillis: Future[Long] = Future.successful(0L)

    override def sleep(duration: FiniteDuration): Future[Unit] =
      val pending = Promise[Unit]()
      armed.append((duration, pending))
      pending.future

    /** Every duration a sleep was armed for, in order. */
    def requested: List[FiniteDuration] = armed.toList.map((duration, _) => duration)

    /** Elapses every armed deadline. */
    def fire(): Unit = armed.foreach((_, pending) => pending.trySuccess(()))

  /** A [[CancelableTimer]] spy whose sleeps register into a pending set and remove themselves when cancelled. */
  private final class ManualCancelableTimer extends CancelableTimer[Future]:
    private val armed     = ListBuffer.empty[(FiniteDuration, Promise[Unit])]
    private val pending   = mutable.HashSet.empty[Promise[Unit]]
    private val cancelled = AtomicInteger(0)

    override def nowMillis: Future[Long] = Future.successful(0L)

    override def sleep(duration: FiniteDuration): Future[Unit] =
      sleepCancelable(duration).effect

    override private[codeberg4s] def sleepCancelable(duration: FiniteDuration): CancelableTimer.Armed[Future] =
      val promise            = Promise[Unit]()
      armed.append((duration, promise))
      pending.add(promise).discard
      val cancel: () => Unit = () =>
        if pending.remove(promise) then
          cancelled.incrementAndGet().discard
          promise.tryFailure(CancellationException("cancelled")).discard
      CancelableTimer.Armed(promise.future, cancel)

    def pendingCount: Int               = pending.size
    def cancelCount: Int                = cancelled.get()
    def requested: List[FiniteDuration] = armed.toList.map((duration, _) => duration)

    def fire(): Unit =
      armed.foreach((_, promise) => if pending.remove(promise) then promise.trySuccess(()).discard)

  /** A timer that has been closed: every sleep is refused, as `FutureTimer.sleep` refuses one after `close()`. */
  private object ClosedTimer extends Timer[Future]:
    override def nowMillis: Future[Long] = Future.successful(0L)

    override def sleep(duration: FiniteDuration): Future[Unit] =
      Future.failed(RejectedExecutionException("timer closed"))

  test("path segments are percent-encoded, including a slash a validated type would never allow"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)

    send(port, awkwardRequest).map: _ =>
      assertEquals(
        sent(backend).uri.toString,
        "https://forge.example/api/v1/repos/ow%20ner/re%2Fpo/issues?state=open&q=a+b%26c&page=2",
      )

  test("a plus sign in a query value is percent-encoded, so the server does not read it as a space"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)

    send(port, awkwardRequest.copy(query = List("q" -> "c++ a=b"))).map: _ =>
      val uri = sent(backend).uri.toString
      assert(uri.endsWith("?q=c%2B%2B+a%3Db"), uri)

  test("the method is taken from the domain request"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)

    send(port, awkwardRequest.copy(method = HttpMethod.Patch)).map: _ =>
      assertEquals(sent(backend).method, Method.PATCH)

  test("a token is sent as the AuthorizationHeaderToken scheme, not as Bearer"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Token(token(Secret))), Idle)

    send(port, awkwardRequest).map: _ =>
      assertEquals(headerOf(backend, "authorization"), Some(s"token $Secret"))

  test("basic credentials are sent as standard basic auth"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Basic("dependabot", password("hunter2"))), Idle)

    send(port, awkwardRequest).map: _ =>
      assertEquals(headerOf(backend, "authorization"), Some("Basic ZGVwZW5kYWJvdDpodW50ZXIy"))
      assertEquals(port.toString, "SttpHttpPort")

  test("an anonymous client sends no Authorization header at all"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)

    send(port, awkwardRequest).map: _ =>
      assertEquals(headerOf(backend, "authorization"), None)

  test("a caller's Authorization header cannot override the configured credential"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Token(token(Secret))), Idle)
    val request = awkwardRequest.copy(headers = List("Authorization" -> "token someone-elses-token"))

    send(port, request).map: _ =>
      assertEquals(valuesOf(backend, "authorization"), List(s"token $Secret"))

  test("a caller's Authorization header is dropped whatever case it spells the name in"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)
    val request = awkwardRequest.copy(headers = List("authorization" -> "token someone-elses-token"))

    send(port, request).map: _ =>
      assertEquals(valuesOf(backend, "authorization"), Nil)

  test("a caller's Proxy-Authorization header never reaches the wire"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)
    val request = awkwardRequest.copy(headers = List("Proxy-Authorization" -> "Basic c29tZTpvbmU="))

    send(port, request).map: _ =>
      assertEquals(valuesOf(backend, "proxy-authorization"), Nil)

  test("a caller's Host header is dropped whatever case it spells the name in"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)
    val request = awkwardRequest.copy(headers =
      List(
        "Host" -> "spoofed-a.example",
        "host" -> "spoofed-b.example",
        "HoSt" -> "spoofed-c.example",
      )
    )

    send(port, request).map: _ =>
      assertEquals(valuesOf(backend, "host"), Nil)

  test("a caller's Content-Type still overrides the one the body implies"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)
    val request = awkwardRequest.copy(
      method  = HttpMethod.Post,
      headers = List("Content-Type" -> "text/plain; charset=utf-8"),
      body    = Some(RequestBody.Json("# Title")),
    )

    send(port, request).map: _ =>
      assertEquals(valuesOf(backend, "content-type"), List("text/plain; charset=utf-8"))

  test("the configured user agent is sent"):
    val agent  = orFail(UserAgent.from("codeberg4s-test/1.0"))
    val config = configFor(Auth.Anonymous).copy(userAgent = agent)

    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, config, Idle)

    send(port, awkwardRequest).map: _ =>
      assertEquals(headerOf(backend, "user-agent"), Some("codeberg4s-test/1.0"))

  test("the configured user agent wins over one a caller supplied"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)
    val request = awkwardRequest.copy(headers = List("User-Agent" -> "someone-else"))

    send(port, request).map: _ =>
      assertEquals(headerOf(backend, "user-agent"), Some(UserAgent.Default.value))

  test("a caller's own header is sent"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)
    val request = awkwardRequest.copy(headers = List("X-Forgejo-OTP" -> "123456"))

    send(port, request).map: _ =>
      assertEquals(headerOf(backend, "x-forgejo-otp"), Some("123456"))

  test("a JSON body is sent with the JSON content type"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)
    val request = awkwardRequest.copy(method = HttpMethod.Post, body = Some(RequestBody.Json("""{"title":"x"}""")))

    send(port, request).map: _ =>
      assertEquals(headerOf(backend, "content-type"), Some("application/json"))

  test("a 500 is a response, not a transport failure"):
    val backend = recording(responding(500, Nil, "upstream exploded"))
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)

    send(port, awkwardRequest).map: result =>
      assertEquals(result, Right(CodebergResponse(500, Map.empty, ResponseBody.utf8("upstream exploded"))))

  test("response header names are lowercased and repeated values are kept in order"):
    val headers = List(
      Header("X-Total-Count", "1590"),
      Header("Link", "<a>; rel=\"next\""),
      Header("link", "<b>"),
      Header("LINK", "<c>"),
    )
    val backend = recording(responding(200, headers, "[]"))
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)

    send(port, awkwardRequest).map: result =>
      assertEquals(headersOf(result).get("x-total-count"), Some(List("1590")))
      assertEquals(headersOf(result).get("link"), Some(List("<a>; rel=\"next\"", "<b>", "<c>")))

  test("multi-value mixed-case response headers preserve exact wire order"):
    val headers = List(
      Header("Set-Cookie", "first=1"),
      Header("set-cookie", "second=2"),
      Header("SET-COOKIE", "third=3"),
      Header("sEt-CoOkIe", "fourth=4"),
      Header("X-Single", "only"),
    )
    val backend = recording(responding(200, headers, "[]"))
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)

    send(port, awkwardRequest).map: result =>
      assertEquals(
        headersOf(result).get("set-cookie"),
        Some(List("first=1", "second=2", "third=3", "fourth=4")),
      )
      assertEquals(headersOf(result).get("x-single"), Some(List("only")))

  test("response header normalization folds non-ASCII names and preserves wire order across mixed scripts"):
    val headers = List(
      Header("X-CafÉ", "first"),
      Header("x-café", "second"),
      Header("x-already-lower", "plain"),
    )
    val backend = recording(responding(200, headers, "[]"))
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)

    send(port, awkwardRequest).map: result =>
      assertEquals(headersOf(result).get("x-café"), Some(List("first", "second")))
      assertEquals(headersOf(result).get("x-already-lower"), Some(List("plain")))

  test("grouped response headers are backed by a TreeMap for empty and multi-header responses"):
    val emptyPort = SttpHttpPort(recording(responding(200, Nil, "[]")), configFor(Auth.Anonymous), Idle)
    val many      = List(
      Header("X-AaAa", "1"),
      Header("X-AaBB", "2"),
      Header("X-BBAa", "3"),
      Header("X-BBBB", "4"),
      Header("X-Extra", "5"),
    )
    val manyPort  = SttpHttpPort(recording(responding(200, many, "[]")), configFor(Auth.Anonymous), Idle)

    for
      emptyResult <- send(emptyPort, awkwardRequest)
      manyResult  <- send(manyPort, awkwardRequest)
    yield
      assert(headersOf(emptyResult).match
        case _: TreeMap[?, ?] => true
        case _                => false)
      assert(headersOf(manyResult).match
        case _: TreeMap[?, ?] => true
        case _                => false)
      assertEquals(headersOf(manyResult).size, 5)

  test("an unresolvable host is a DNS failure"):
    causeOf(new UnknownHostException("forge.invalid")).map: cause =>
      assertEquals(cause, TransportCause.Dns("forge.invalid"))

  test("a JDK UnresolvedAddressException is a DNS failure"):
    causeOf(new UnresolvedAddressException()).map: cause =>
      assertEquals(cause, TransportCause.Dns("java.nio.channels.UnresolvedAddressException"))

  test("a ConnectException wrapping UnresolvedAddressException is a DNS failure"):
    val wrapped = new ConnectException("cannot connect")
    wrapped.initCause(new UnresolvedAddressException()).discard
    causeOf(wrapped).map: cause =>
      assertEquals(cause, TransportCause.Dns("java.nio.channels.UnresolvedAddressException"))

  test("an SttpClientException.TimeoutException wrapping IOException is a timeout without leaking the URI"):
    val wrapped = SttpClientException.TimeoutException(sttpRequest, new IOException("connect timed out"))
    // Use a raw failing backend: BackendStub.thenThrow rewrites SttpClientException via its cause into ReadException.
    causeOfRaw(wrapped).map: cause =>
      assertEquals(cause, TransportCause.Timeout("connect timed out"))
      assert(!cause.toString.contains("forge.example"), cause.toString)

  test("an SttpClientException.TimeoutException with null cause uses a constant fallback without leaking the URI"):
    val wrapped = SttpClientException.TimeoutException(sttpSecretRequest, Option.empty[Exception].orNull)
    causeOfRaw(wrapped).map: cause =>
      assertEquals(cause, TransportCause.Timeout("request timed out"))
      assertNoUriOrSecret(cause)

  test("an SttpClientException.TooManyRedirectsException reports redirect count without leaking the URI"):
    val wrapped = SttpClientException.TooManyRedirectsException(sttpSecretRequest, 7)
    causeOfRaw(wrapped).map: cause =>
      assertEquals(cause, TransportCause.Unknown("too many redirects (7)"))
      assertNoUriOrSecret(cause)

  test("an SttpClientException.ConnectException with null cause classifies as ConnectionFailed without leaking the URI"):
    val wrapped = SttpClientException.ConnectException(sttpSecretRequest, Option.empty[Exception].orNull)
    causeOfRaw(wrapped).map: cause =>
      assertEquals(cause, TransportCause.ConnectionFailed("connection failed"))
      assertNoUriOrSecret(cause)

  test(
    "an SttpClientException.ConnectException with non-IO cause classifies as ConnectionFailed without leaking the URI"
  ):
    val wrapped = SttpClientException.ConnectException(sttpSecretRequest, IllegalArgumentException("bad endpoint"))
    causeOfRaw(wrapped).map: cause =>
      assertEquals(cause, TransportCause.ConnectionFailed("bad endpoint"))
      assertNoUriOrSecret(cause)

  test("an SttpClientException.ConnectException wrapping UnknownHostException preserves DNS precedence"):
    val wrapped = SttpClientException.ConnectException(sttpSecretRequest, UnknownHostException("forge.invalid"))
    causeOfRaw(wrapped).map: cause =>
      assertEquals(cause, TransportCause.Dns("forge.invalid"))
      assertNoUriOrSecret(cause)

  test("an SttpClientException.ConnectException wrapping TimeoutException preserves Timeout precedence"):
    val inner   = SttpClientException.TimeoutException(sttpSecretRequest, Option.empty[Exception].orNull)
    val wrapped = SttpClientException.ConnectException(sttpSecretRequest, inner)
    causeOfRaw(wrapped).map: cause =>
      assertEquals(cause, TransportCause.Timeout("request timed out"))
      assertNoUriOrSecret(cause)

  test("an SttpClientException.ReadException with null cause uses constant fallback without leaking the URI"):
    val wrapped = SttpClientException.ReadException(sttpSecretRequest, Option.empty[Exception].orNull)
    causeOfRaw(wrapped).map: cause =>
      assertEquals(cause, TransportCause.Unknown("transport request failed"))
      assertNoUriOrSecret(cause)

  test("nested SttpClientException wrappers with null leaf cause use outer fallback without leaking the URI"):
    val inner   = SttpClientException.ReadException(sttpSecretRequest, Option.empty[Exception].orNull)
    val wrapped = SttpClientException.ConnectException(sttpSecretRequest, inner)
    causeOfRaw(wrapped).map: cause =>
      assertEquals(cause, TransportCause.ConnectionFailed("connection failed"))
      assertNoUriOrSecret(cause)

  test("a URISyntaxException reports only its reason without leaking the raw URI or query secret"):
    val error = URISyntaxException("https://forge.example/api/v1?token=query-secret-value", "Illegal character in query")
    causeOfRaw(error).map: cause =>
      assertEquals(cause, TransportCause.Unknown("Illegal character in query"))
      assertNoUriOrSecret(cause)

  test("a URISyntaxException with blank reason uses constant fallback without leaking the raw URI"):
    val error = URISyntaxException("https://forge.example/api/v1?token=query-secret-value", "   ")
    causeOfRaw(error).map: cause =>
      assertEquals(cause, TransportCause.Unknown("invalid request URI"))
      assertNoUriOrSecret(cause)

  test("a URISyntaxException with Unicode whitespace or NBSP/NNBSP reason falls back without leaking the raw URI"):
    val blanks = List("\u00A0", "\u2003", "\u2007", "\u202F", "\u3000", " \u00A0\u202F ")
    val cases  = blanks.flatMap: blank =>
      val uri = URISyntaxException("https://forge.example/api/v1?token=query-secret-value", blank)
      List(
        uri -> TransportCause.Unknown("invalid request URI"),
        SttpClientException.ConnectException(sttpSecretRequest, uri) ->
          TransportCause.ConnectionFailed("invalid request URI"),
        IOException(uri)                              -> TransportCause.ConnectionFailed("invalid request URI"),
        SSLException(uri)                             -> TransportCause.Tls("invalid request URI"),
        IllegalArgumentException(uri.getMessage, uri) -> TransportCause.Unknown("invalid request URI"),
      )
    Future.traverse(cases): (error, expected) =>
      causeOfRaw(error).map: cause =>
        assertEquals(cause, expected)
        assertNoUriOrSecret(cause)

  test("MalformedURLException scrubs raw URLs/query secrets and classifies as non-retryable Unknown"):
    val malformed = MalformedURLException("no protocol: https://forge.example/api/v1?token=query-secret-value")
    val emptyUrl  = MalformedURLException()
    val cases     = List(
      malformed -> TransportCause.Unknown("invalid request URI"),
      emptyUrl  -> TransportCause.Unknown("invalid request URI"),
      SttpClientException.ConnectException(sttpSecretRequest, malformed) ->
        TransportCause.Unknown("invalid request URI"),
      SttpClientException.ReadException(sttpSecretRequest, malformed) -> TransportCause.Unknown("invalid request URI"),
      IOException(malformed)                                          -> TransportCause.Unknown("invalid request URI"),
      IOException("outer I/O", malformed)                             -> TransportCause.Unknown("invalid request URI"),
      IOException(malformed.getMessage, malformed)                    -> TransportCause.Unknown("invalid request URI"),
      UncheckedIOException(malformed)                                 -> TransportCause.Unknown("invalid request URI"),
      IllegalArgumentException(malformed.getMessage, malformed)       -> TransportCause.Unknown("invalid request URI"),
      SSLException(malformed)                                         -> TransportCause.Tls("invalid request URI"),
      SSLException(malformed.getMessage, malformed)                   -> TransportCause.Tls("invalid request URI"),
      SSLException(IOException(malformed))                            -> TransportCause.Tls("invalid request URI"),
    )
    Future.traverse(cases): (error, expected) =>
      causeOfRaw(error).map: cause =>
        assertEquals(cause, expected)
        assertNoUriOrSecret(cause)

  test("a URISyntaxException wrapped in SttpClientException.ConnectException leaks neither URI"):
    val inner   = URISyntaxException("https://forge.example/api/v1?token=query-secret-value", "Malformed escape")
    val wrapped = SttpClientException.ConnectException(sttpSecretRequest, inner)
    causeOfRaw(wrapped).map: cause =>
      assertEquals(cause, TransportCause.ConnectionFailed("Malformed escape"))
      assertNoUriOrSecret(cause)

  test("1-arg IOException/SSLException/UncheckedIOException wrapping URISyntaxException never leaks URI or secret"):
    val uri       = URISyntaxException("https://forge.example/api/v1?token=query-secret-value", "  Illegal escape  ")
    val wrappedIo = IOException(uri)
    val cases     = List(
      wrappedIo                                                -> TransportCause.ConnectionFailed("Illegal escape"),
      SSLException(uri)                                        -> TransportCause.Tls("Illegal escape"),
      UncheckedIOException(IOException(uri))                   -> TransportCause.ConnectionFailed("Illegal escape"),
      RuntimeException(UncheckedIOException(IOException(uri))) -> TransportCause.ConnectionFailed("Illegal escape"),
    )
    Future.traverse(cases): (error, expected) =>
      causeOfRaw(error).map: cause =>
        assertEquals(cause, expected)
        assertNoUriOrSecret(cause)

  test("1-arg IOException/SSLException/UncheckedIOException wrapping SttpClientException never leaks URI or secret"):
    val connect = SttpClientException.ConnectException(sttpSecretRequest, Option.empty[Exception].orNull)
    val timeout = SttpClientException.TimeoutException(sttpSecretRequest, IOException("inner read timeout"))
    val cases   = List(
      IOException(connect)                       -> TransportCause.ConnectionFailed("connection failed"),
      SSLException(connect)                      -> TransportCause.Tls("connection failed"),
      SSLException(timeout)                      -> TransportCause.Tls("inner read timeout"),
      UncheckedIOException(IOException(connect)) -> TransportCause.ConnectionFailed("connection failed"),
    )
    Future.traverse(cases): (error, expected) =>
      causeOfRaw(error).map: cause =>
        assertEquals(cause, expected)
        assertNoUriOrSecret(cause)

  test("SttpClientException.ResponseHandlingException sanitizes response body text and URI"):
    val meta500    = ResponseMetadata(StatusCode.InternalServerError, "Internal Server Error", Nil)
    val meta502    = ResponseMetadata(StatusCode.BadGateway, "Bad Gateway", Nil)
    val unexpected = ResponseException.UnexpectedStatusCode("secret-response-body-leak", meta500)
    val deser      = ResponseException.DeserializationException(
      "secret-response-body-leak",
      RuntimeException("secret-response-body-leak"),
      meta502,
    )
    val nullMeta   = ResponseException.DeserializationException(
      "secret-response-body-leak",
      RuntimeException("secret-response-body-leak"),
      Option.empty[ResponseMetadata].orNull,
    )
    val cases      = List(
      SttpClientException.ResponseHandlingException(sttpSecretRequest, unexpected)              ->
        TransportCause.Unknown("response handling failed (HTTP 500)"),
      SttpClientException.ResponseHandlingException(sttpSecretRequest, deser)                   ->
        TransportCause.Unknown("response handling failed (HTTP 502)"),
      SttpClientException.ResponseHandlingException(sttpSecretRequest, nullMeta)                ->
        TransportCause.Unknown("response handling failed"),
      SttpClientException.ResponseHandlingException(
        sttpSecretRequest,
        Option.empty[ResponseException[String]].orNull
      )                                                                                         ->
        TransportCause.Unknown("response handling failed"),
      IOException(SttpClientException.ResponseHandlingException(sttpSecretRequest, unexpected)) ->
        TransportCause.ConnectionFailed("response handling failed (HTTP 500)"),
      SttpClientException.ResponseHandlingException(
        sttpSecretRequest,
        ResponseException.DeserializationException(
          "secret-response-body-leak",
          IOException("secret-inner-io-leak"),
          meta502,
        ),
      )                                                                                         ->
        TransportCause.Unknown("response handling failed (HTTP 502)"),
      ResponseException.DeserializationException(
        "secret-response-body-leak",
        IOException("secret-inner-io-leak"),
        meta502,
      )                                                                                         ->
        TransportCause.Unknown("response handling failed (HTTP 502)"),
      IOException(
        SttpClientException.ResponseHandlingException(
          sttpSecretRequest,
          ResponseException.DeserializationException(
            "secret-response-body-leak",
            IOException("secret-inner-io-leak"),
            meta502,
          ),
        )
      )                                                                                         ->
        TransportCause.ConnectionFailed("response handling failed (HTTP 502)"),
    )
    Future.traverse(cases): (error, expected) =>
      causeOfRaw(error).map: cause =>
        assertEquals(cause, expected)
        assertNoUriOrSecret(cause)
        assert(!cause.toString.contains("secret-response-body-leak"), cause.toString)
        assert(!cause.toString.contains("secret-inner-io-leak"), cause.toString)

  test("cause-message-copying wrappers (URI.create and 2-arg IOException) scrub URI and body secrets"):
    val uriEx          = URISyntaxException("https://forge.example/api/v1?token=query-secret-value", "Illegal escape")
    val blankReasonUri = URISyntaxException("https://forge.example/api/v1?token=query-secret-value", "   ")
    val jdkUriCreate   =
      try
        URI.create("https://forge.example/api/v1?token=query-secret-value bad").discard
        fail("expected URI.create to throw IllegalArgumentException")
      catch case error: IllegalArgumentException => error
    val readEx         = SttpClientException.ReadException(sttpSecretRequest, Option.empty[Exception].orNull)
    val connectEx      = SttpClientException.ConnectException(sttpSecretRequest, Option.empty[Exception].orNull)
    val meta500        = ResponseMetadata(StatusCode.InternalServerError, "Internal Server Error", Nil)
    val unexpected     = ResponseException.UnexpectedStatusCode("secret-response-body-leak", meta500)
    val respHandling   = SttpClientException.ResponseHandlingException(sttpSecretRequest, unexpected)
    val cases          = List(
      IllegalArgumentException(uriEx.getMessage, uriEx)                   -> TransportCause.Unknown("Illegal escape"),
      IllegalArgumentException(blankReasonUri.getMessage, blankReasonUri) ->
        TransportCause.Unknown("invalid request URI"),
      jdkUriCreate                                                        ->
        TransportCause.Unknown("Illegal character in query"),
      IOException(readEx.getMessage, readEx)                              ->
        TransportCause.ConnectionFailed("transport request failed"),
      IOException(connectEx.getMessage, connectEx)                        ->
        TransportCause.ConnectionFailed("connection failed"),
      IOException(unexpected.getMessage, unexpected)                      ->
        TransportCause.ConnectionFailed("response handling failed (HTTP 500)"),
      IOException(respHandling.getMessage, respHandling)                  ->
        TransportCause.ConnectionFailed("response handling failed (HTTP 500)"),
    )
    Future.traverse(cases): (error, expected) =>
      causeOfRaw(error).map: cause =>
        assertEquals(cause, expected)
        assertNoUriOrSecret(cause)
        assert(!cause.toString.contains("secret-response-body-leak"), cause.toString)

  test("cyclic IOException hitting the safeMessage cycle guard terminates without leaking"):
    val selfCyclicIo = new IOException("https://forge.example/api/v1?token=query-secret-value"):
      override def getCause: Throwable = this

    val holder   = AtomicReference[Throwable]()
    val firstIo  = new IOException("https://forge.example/api/v1?token=query-secret-value"):
      override def getCause: Throwable = holder.get()
    val secondIo = IOException(firstIo.getMessage, firstIo)
    holder.set(secondIo)

    val timeoutWrapped = SttpClientException.TimeoutException(sttpSecretRequest, selfCyclicIo)

    val cases = List(
      selfCyclicIo   -> TransportCause.ConnectionFailed(selfCyclicIo.getClass.getName),
      firstIo        -> TransportCause.ConnectionFailed("java.io.IOException"),
      timeoutWrapped -> TransportCause.Timeout("request timed out"),
    )
    Future.traverse(cases): (error, expected) =>
      causeOfRaw(error).map: cause =>
        assertEquals(cause, expected)
        assertNoUriOrSecret(cause)

  test("UnsupportedEncodingException classifies as non-retryable Unknown directly and when wrapped"):
    val direct = UnsupportedEncodingException("Unsupported encoding: br")
    val readEx = SttpClientException.ReadException(sttpSecretRequest, direct)
    val ioWrap = IOException("outer I/O", direct)
    val cases  = List(direct, readEx, ioWrap)
    Future.traverse(cases): error =>
      causeOfRaw(error).map: cause =>
        assertEquals(cause, TransportCause.Unknown("Unsupported encoding: br"))
        assertNoUriOrSecret(cause)

  test("self-cyclic and 2-node cyclic SttpClientException chains terminate cleanly without leaking URI or secret"):
    val selfCyclic = new SttpClientException.ReadException(sttpSecretRequest, Option.empty[Exception].orNull):
      override def getCause: Throwable = this

    val cycleHolder = AtomicReference[Throwable]()
    val first       = new SttpClientException.ConnectException(sttpSecretRequest, Option.empty[Exception].orNull):
      override def getCause: Throwable = cycleHolder.get()
    val second      = SttpClientException.ReadException(sttpSecretRequest, first)
    cycleHolder.set(second)

    val ioHolder    = AtomicReference[Throwable]()
    val ioCycleSttp = new SttpClientException.ConnectException(sttpSecretRequest, Option.empty[Exception].orNull):
      override def getCause: Throwable = ioHolder.get()
    val ioCycle     = IOException(ioCycleSttp)
    ioHolder.set(ioCycle)

    val cases = List(
      selfCyclic  -> TransportCause.Unknown("transport request failed"),
      first       -> TransportCause.ConnectionFailed("connection failed"),
      ioCycleSttp -> TransportCause.ConnectionFailed("connection failed"),
      ioCycle     -> TransportCause.ConnectionFailed("connection failed"),
    )
    Future.traverse(cases): (error, expected) =>
      causeOfRaw(error).map: cause =>
        assertEquals(cause, expected)
        assertNoUriOrSecret(cause)

  test("a refused connection is a connection failure"):
    causeOf(new ConnectException("connection refused")).map: cause =>
      assertEquals(cause, TransportCause.ConnectionFailed("connection refused"))

  test("a reset socket is a connection failure"):
    causeOf(new SocketException("connection reset")).map: cause =>
      assertEquals(cause, TransportCause.ConnectionFailed("connection reset"))

  test("a socket read timeout is a timeout"):
    causeOf(new SocketTimeoutException("read timed out")).map: cause =>
      assertEquals(cause, TransportCause.Timeout("read timed out"))

  test("an HTTP client timeout is a timeout"):
    causeOf(new HttpTimeoutException("request timed out")).map: cause =>
      assertEquals(cause, TransportCause.Timeout("request timed out"))

  test("a TLS failure is classified as TLS"):
    causeOf(new javax.net.ssl.SSLException("certificate expired")).map: cause =>
      assertEquals(cause, TransportCause.Tls("certificate expired"))

  test("an interrupted call is classified as interrupted"):
    causeOf(new InterruptedException("interrupted")).map: cause =>
      assertEquals(cause, TransportCause.Interrupted("interrupted"))

  test("a backend that throws an interrupt synchronously leaves the caller's interrupt status set"):
    val port    = SttpHttpPort(interruptingSend("sync"), configFor(Auth.Anonymous), Idle)
    val pending = send(port, awkwardRequest)
    // Thread.interrupted() also clears the flag, so later tests on this thread are not interrupted.
    assert(Thread.interrupted(), "the synchronous InterruptedException cleared the interrupt status")
    assertEquals(Await.result(pending, 5.seconds), Left(TransportFailure(TransportCause.Interrupted("sync"))))

  test("a deadline sleep that throws an interrupt synchronously leaves the caller's interrupt status set"):
    val interrupt = InterruptedException("sleep")
    val timer     = new Timer[Future]:
      override def nowMillis: Future[Long]                       = Future.successful(0L)
      override def sleep(duration: FiniteDuration): Future[Unit] = throw interrupt
    val pending   = send(SttpHttpPort(respondingOk, configFor(Auth.Anonymous), timer), awkwardRequest)
    assert(Thread.interrupted(), "the synchronous InterruptedException cleared the interrupt status")
    // Scala's Future boxes an InterruptedException in an ExecutionException.
    pending.failed.map(error => assert(error.getCause.eq(interrupt), s"expected the sleep's interrupt, got $error"))

  test("a plain I/O failure with no case of its own is a connection failure, so it is retried"):
    causeOf(new EOFException("unexpected end of stream")).map: cause =>
      assertEquals(cause, TransportCause.ConnectionFailed("unexpected end of stream"))

  test("a closed channel is an I/O failure, and so a connection failure"):
    causeOf(new ClosedChannelException()).map: cause =>
      assertEquals(cause, TransportCause.ConnectionFailed("java.nio.channels.ClosedChannelException"))

  test("a ClosedByInterruptException is classified as non-retryable Interrupted, directly and wrapped in IOException"):
    val wrapped = IOException("outer io", ClosedByInterruptException())
    for
      direct   <- causeOfRaw(ClosedByInterruptException())
      indirect <- causeOfRaw(wrapped)
    yield
      assertEquals(direct, TransportCause.Interrupted("java.nio.channels.ClosedByInterruptException"))
      assertEquals(indirect, TransportCause.Interrupted("java.nio.channels.ClosedByInterruptException"))

  test("a java.util.concurrent timeout is a timeout"):
    causeOf(new TimeoutException("waited too long")).map: cause =>
      assertEquals(cause, TransportCause.Timeout("waited too long"))

  test("a programming error from a backend is unknown, which the retry engine does not repeat"):
    // An IllegalStateException is what the JDK client throws once it has been
    // shut down, and an UnsupportedOperationException is what a user-supplied
    // backend throws for something it does not implement. Neither is I/O, and
    // neither heals by waiting.
    causeOf(new UnsupportedOperationException("streaming is not supported")).map: cause =>
      assertEquals(cause, TransportCause.Unknown("streaming is not supported"))

  test("a body that passed the configured bound is classified as too large, not as unknown"):
    // ResponseTooLarge is never retried, and neither is Unknown any more, but the
    // two are still different answers: one says the bound worked and the other
    // says something is wrong with the client.
    causeOf(StreamMaxLengthExceededException(1024L)).map: cause =>
      assertEquals(cause, TransportCause.ResponseTooLarge("Stream length limit of 1024 bytes exceeded"))

  test("the same failure is recognised through the sttp exception that wraps it"):
    // This is the shape a real backend produces: sttp maps the internal exception
    // to SttpClientException.ReadException before it reaches the recover block, so
    // matching only the outermost type would classify every oversized body as unknown.
    val wrapped = SttpClientException.ReadException(sttpRequest, StreamMaxLengthExceededException(1024L))

    causeOf(wrapped).map: cause =>
      assertEquals(cause, TransportCause.ResponseTooLarge("Stream length limit of 1024 bytes exceeded"))

  test("the decoded response map accepts the exact bound without a native wire guard"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)

    send(port, awkwardRequest, 2L).map: outcome =>
      assertEquals(outcome.map(_.body.text), Right("{}"))
      assertEquals(sent(backend).options.maxResponseBodyLength, None)

  test("the decoded response map rejects a body over the explicit bound"):
    val backend = recording(responding(200, Nil, "123"))
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)

    send(port, awkwardRequest, 2L).map: outcome =>
      outcome match
        case Left(TransportFailure(_: TransportCause.ResponseTooLarge)) => ()
        case other => fail(s"expected the response map to enforce the decoded-byte limit, got $other")
      assertEquals(sent(backend).options.maxResponseBodyLength, None)

  test("the mapped unsafe response adjusts stub byte arrays without textual conversion"):
    val bytes   = Array[Byte](0, -1, 42)
    val backend = BackendStub.asynchronousFuture.whenAnyRequest.thenRespondAdjust(bytes, StatusCode.InternalServerError)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)
    send(port, awkwardRequest, 3L).map: outcome =>
      assertEquals(outcome.map(_.body.bytes.toList), Right(bytes.toList))
      assertEquals(outcome.map(_.status), Right(500))

  test("the mapped unsafe response closes an injected stub InputStream on decoded refusal"):
    val closed  = AtomicBoolean()
    val stream  = new ByteArrayInputStream(Array[Byte](0, -1, 42)):
      override def close(): Unit =
        super.close()
        closed.set(true)
    val backend = BackendStub.asynchronousFuture.whenAnyRequest.thenRespondAdjust(stream)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)
    send(port, awkwardRequest, 2L).map: outcome =>
      outcome match
        case Left(TransportFailure(_: TransportCause.ResponseTooLarge)) => ()
        case other                                                      => fail(s"expected decoded refusal, got $other")
      assert(closed.get(), "response map did not close the transferred stream")

  test("the explicit per-call decoded bound wins over the configured textual default"):
    val body    = "x".repeat(200)
    val backend = recording(responding(200, Nil, body))
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous).copy(maxResponseBodyBytes = 111L), Idle)

    send(port, awkwardRequest, 222L).map: outcome =>
      assertEquals(outcome.map(_.body.text), Right(body))

  test("an exception this library does not recognise is unknown, never dropped"):
    causeOf(new IllegalStateException("something else entirely")).map: cause =>
      assertEquals(cause, TransportCause.Unknown("something else entirely"))

  test("a very long failure message is truncated"):
    val clipped = s"${"x".repeat(SttpHttpPort.MaxDetailLength - 3)}..."
    assertEquals(clipped.length, SttpHttpPort.MaxDetailLength)
    causeOf(new IllegalStateException("x".repeat(500))).map: cause =>
      assertEquals(cause, TransportCause.Unknown(clipped))

  test("a truncated failure message does not split a UTF-16 surrogate pair at MaxDetailLength - 3"):
    val prefix = "x".repeat(SttpHttpPort.MaxDetailLength - 4)
    causeOf(new IllegalStateException(prefix + "😀tail")).map: cause =>
      assertEquals(cause, TransportCause.Unknown(s"$prefix..."))

  test("the token reaches the Authorization header and nothing else this adapter produces"):
    val backend = recording(failingWith(new IllegalStateException("boom")))
    val port    = SttpHttpPort(backend, configFor(Auth.Token(token(Secret))), Idle)

    send(port, awkwardRequest).map: result =>
      val rendered = List(port.toString, result.toString, sent(backend).uri.toString).mkString(" | ")

      assertEquals(headerOf(backend, "authorization"), Some(s"token $Secret"))
      assert(!rendered.contains(Secret), rendered)

  // --- the whole-exchange bound --------------------------------------------

  test("a response whose body never completes fails as a timeout once the read timeout elapses"):
    // sttp's readTimeout maps onto the JDK's HttpRequest timeout, which fires
    // only until the headers arrive; a server that stalls mid-body would hang
    // the Future forever without this race.
    val timer  = ManualTimer()
    val config = configFor(Auth.Anonymous).copy(readTimeout = 7.seconds)
    val port   = SttpHttpPort(neverAnswering, config, timer)

    val result = send(port, awkwardRequest)

    assert(!result.isCompleted, "the send completed before either the body or the deadline")
    assertEquals(timer.requested, List(7.seconds))

    timer.fire()

    assertEquals(result.value.map(_.toOption), Some(Some(Left(TransportFailure(SttpHttpPort.exchangeTimedOut(config))))))

  test("the timeout detail names the bound that fired and nothing about the request"):
    val config = configFor(Auth.Anonymous).copy(readTimeout = 7.seconds)

    assertEquals(
      SttpHttpPort.exchangeTimedOut(config),
      TransportCause.Timeout("no complete response within the read timeout of 7 seconds"),
    )

  test("a response that arrives in time is unaffected by the deadline that later elapses"):
    val timer = ManualTimer()
    val port  = SttpHttpPort(respondingOk, configFor(Auth.Anonymous), timer)

    send(port, awkwardRequest).map: result =>
      timer.fire()

      assertEquals(result.map(_.status), Right(200))

  test("a completed response is not retained by the deadline sleep that is still armed"):
    // The Timer cannot cancel a sleep, so the armed one outlives the call. Its
    // callback must not keep the finished response, body and all, reachable.
    val timer    = ManualTimer()
    val port     = SttpHttpPort(responding(200, Nil, "x".repeat(4096)), configFor(Auth.Anonymous), timer)
    val response = weaklyHeldResponse(port)

    val cleared = Iterator.range(0, 50).exists: _ =>
      System.gc()
      Option(response.get()).isEmpty

    assert(cleared, "the armed deadline sleep still retains the completed response")
    assertEquals(timer.requested.size, 1)

  test("a refused required deadline fails an answered call rather than silently sending without its bound"):
    val port = SttpHttpPort(respondingOk, configFor(Auth.Anonymous), ClosedTimer)

    send(port, awkwardRequest).failed.map: error =>
      assert(error.isInstanceOf[RejectedExecutionException])
      assertEquals(error.getMessage, "timer closed")

  for timeout <- List(Duration.Zero, (-1).second) do
    test(s"immediate non-positive readTimeout ($timeout) settles as timeout without admitting backend send"):
      val backend     = recording(respondingOk)
      val cancelCalls = AtomicInteger(0)
      val timer       = new CancelableTimer[Future]:
        override def nowMillis: Future[Long]                       = Future.successful(0L)
        override def sleep(duration: FiniteDuration): Future[Unit] =
          if duration <= Duration.Zero then Future.unit else Future.never
        override private[codeberg4s] def sleepCancelable(duration: FiniteDuration): CancelableTimer.Armed[Future] =
          CancelableTimer.Armed(sleep(duration), () => cancelCalls.incrementAndGet().discard)
      val config      = configFor(Auth.Anonymous).copy(readTimeout = timeout)
      val port        = SttpHttpPort(backend, config, timer)

      send(port, awkwardRequest).map: result =>
        assertEquals(result, Left(TransportFailure(SttpHttpPort.exchangeTimedOut(config))))
        assertEquals(backend.allInteractions.size, 0)
        assertEquals(cancelCalls.get(), 1)

  test("late physical response after logical timeout skips response adaptation"):
    val timer    = ManualTimer()
    val adapted  = AtomicInteger(0)
    val physical = Promise[Response[Either[TransportFailure, Array[Byte]]]]()
    val backend  = new DelegateBackend[Future, Any](BackendStub.asynchronousFuture) with Backend[Future]:
      override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] =
        physical.future.asInstanceOf[Future[Response[T]]]
    val config   = configFor(Auth.Anonymous).copy(readTimeout = 5.seconds)
    val port     = SttpHttpPort(backend, config, timer)

    val pending = send(port, awkwardRequest)
    timer.fire()
    val result  = Await.result(pending, 5.seconds)
    assertEquals(result, Left(TransportFailure(SttpHttpPort.exchangeTimedOut(config))))

    val spyHeaders = new IndexedSeq[Header]:
      override def length: Int                = 0
      override def apply(i: Int): Header      = throw IndexOutOfBoundsException(i.toString)
      override def iterator: Iterator[Header] =
        adapted.incrementAndGet().discard
        Iterator.empty
    physical
      .success(Response.ok[Either[TransportFailure, Array[Byte]]](
        Right(Array.emptyByteArray),
        sttpRequest
      ).copy(headers = spyHeaders))
      .discard
    assertEquals(adapted.get(), 0)

  test("response adaptation failure routes NonFatal and InterruptedException through adaptFailure"):
    def throwingHeaders(error: => Throwable): Seq[Header] = new IndexedSeq[Header]:
      override def length: Int                = 0
      override def apply(i: Int): Header      = throw error
      override def iterator: Iterator[Header] = throw error

    def backendWith(error: => Throwable): Backend[Future] =
      new DelegateBackend[Future, Any](BackendStub.asynchronousFuture) with Backend[Future]:
        override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] =
          val response = Response
            .ok[Either[TransportFailure, Array[Byte]]](Right(Array.emptyByteArray), sttpRequest)
            .copy(headers = throwingHeaders(error))
          Future.successful(response.asInstanceOf[Response[T]])

    val nonFatalResult = Await.result(
      send(
        SttpHttpPort(backendWith(IllegalStateException("bad headers")), configFor(Auth.Anonymous), Idle),
        awkwardRequest
      ),
      5.seconds,
    )
    assertEquals(nonFatalResult, Left(TransportFailure(TransportCause.Unknown("bad headers"))))

    val interruptResult = Await.result(
      send(
        SttpHttpPort(backendWith(InterruptedException("header interrupt")), configFor(Auth.Anonymous), Idle),
        awkwardRequest
      ),
      5.seconds,
    )
    assert(Thread.interrupted(), "InterruptedException during response adaptation did not restore interrupt status")
    assertEquals(interruptResult, Left(TransportFailure(TransportCause.Interrupted("header interrupt"))))

  test("raw fatal throw during async response adaptation completes outcome Future and cancels timer"):
    val primary  = LinkageError("fatal response adaptation")
    val timer    = ManualCancelableTimer()
    val physical = Promise[Response[Either[TransportFailure, Array[Byte]]]]()
    val backend  = new DelegateBackend[Future, Any](BackendStub.asynchronousFuture) with Backend[Future]:
      override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] =
        physical.future.asInstanceOf[Future[Response[T]]]
    val port     = SttpHttpPort(backend, configFor(Auth.Anonymous), timer)
    val observed = AtomicReference[(Int, Int)]()
    val pending  = send(port, awkwardRequest)
    pending.onComplete(_ => observed.set((timer.pendingCount, timer.cancelCount)))(using ExecutionContext.parasitic)

    val badHeaders = new IndexedSeq[Header]:
      override def length: Int                = 0
      override def apply(i: Int): Header      = throw primary
      override def iterator: Iterator[Header] = throw primary

    val caught =
      try
        physical
          .success(Response.ok[Either[TransportFailure, Array[Byte]]](
            Right(Array.emptyByteArray),
            sttpRequest
          ).copy(headers = badHeaders))
          .discard
        None
      catch case error: LinkageError => Some(error)

    assert(caught.exists(_.eq(primary)), s"expected primary LinkageError, got $caught")
    assert(pending.isCompleted, "outcome Future hung after raw fatal throw during response adaptation")
    assertEquals(observed.get(), (0, 1))
    val completed = Await.ready(pending, 5.seconds).value
    completed match
      case Some(scala.util.Failure(error)) =>
        // Scala's Promise boxes a fatal Throwable in an ExecutionException.
        assert(
          error.eq(primary) || Option(error.getCause).exists(_.eq(primary)),
          s"expected primary LinkageError, got $error"
        )
      case other                           => fail(s"expected failed outcome Future, got $other")
    assertEquals(timer.pendingCount, 0)
    assertEquals(timer.cancelCount, 1)

  test("a completed response cancels an armed CancelableTimer sleep and removes its pending entry"):
    val timer = ManualCancelableTimer()
    val port  = SttpHttpPort(respondingOk, configFor(Auth.Anonymous), timer)

    send(port, awkwardRequest).map: result =>
      assertEquals(result.map(_.status), Right(200))
      assertEquals(timer.requested, List(configFor(Auth.Anonymous).readTimeout))
      assertEquals(timer.pendingCount, 0)
      assertEquals(timer.cancelCount, 1)
      timer.fire()
      assertEquals(timer.pendingCount, 0)

  test("a failed send cancels an armed CancelableTimer sleep and removes its pending entry"):
    val timer = ManualCancelableTimer()
    val port  = SttpHttpPort(failingWith(IOException("boom")), configFor(Auth.Anonymous), timer)

    send(port, awkwardRequest).map: result =>
      assert(result.isLeft)
      assertEquals(timer.pendingCount, 0)
      assertEquals(timer.cancelCount, 1)

  test("CancelableTimer is cancelled before parasitic continuations on port.send run"):
    for succeed <- List(true, false) do
      val timer    = ManualCancelableTimer()
      val physical = Promise[Response[Either[TransportFailure, Array[Byte]]]]()
      val backend  = new DelegateBackend[Future, Any](BackendStub.asynchronousFuture) with Backend[Future]:
        override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] =
          physical.future.asInstanceOf[Future[Response[T]]]
      val port     = SttpHttpPort(backend, configFor(Auth.Anonymous), timer)
      val observed = AtomicReference[(Int, Int)]()
      val pending  = send(port, awkwardRequest).map { result =>
        observed.set((timer.pendingCount, timer.cancelCount))
        result
      }(using ExecutionContext.parasitic)

      assertEquals(timer.pendingCount, 1)
      assertEquals(timer.cancelCount, 0)
      if succeed then
        physical.success(Response.ok[Either[TransportFailure, Array[Byte]]](Right(Array.emptyByteArray), sttpRequest))
          .discard
      else physical.failure(IOException("async boom")).discard

      val result = Await.result(pending, 5.seconds)
      assertEquals(result.isRight, succeed)
      assertEquals(observed.get(), (0, 1))

  test("raw fatal throw from CancelableTimer.cancel during async settlement fails outcome and propagates"):
    val primary     = LinkageError("fatal cancel")
    val cancelCalls = AtomicInteger(0)
    val timer       = throwingCancelTimer(cancelCalls, () => throw primary, Future.never)
    val physical    = Promise[Response[Either[TransportFailure, Array[Byte]]]]()
    val backend     = new DelegateBackend[Future, Any](BackendStub.asynchronousFuture) with Backend[Future]:
      override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] =
        physical.future.asInstanceOf[Future[Response[T]]]
    val port        = SttpHttpPort(backend, configFor(Auth.Anonymous), timer)
    val pending     = send(port, awkwardRequest)

    val caught =
      try
        physical.success(Response.ok[Either[TransportFailure, Array[Byte]]](Right(Array.emptyByteArray), sttpRequest))
          .discard
        None
      catch case error: LinkageError => Some(error)

    assert(caught.exists(_.eq(primary)), s"expected primary LinkageError, got $caught")
    assert(pending.isCompleted, "outcome Future hung after raw fatal throw from CancelableTimer.cancel")
    Await.ready(pending, 5.seconds).value match
      case Some(scala.util.Failure(error)) =>
        assert(
          error.eq(primary) || Option(error.getCause).exists(_.eq(primary)),
          s"expected primary LinkageError, got $error",
        )
      case other                           => fail(s"expected failed outcome Future, got $other")
    assertEquals(cancelCalls.get(), 1)

  test("a CancelableTimer sleep refusal with InterruptedException prevents backend admission and sets interrupt"):
    val backend   = recording(respondingOk)
    val interrupt = InterruptedException("cancelable sleep")
    val timer     = new CancelableTimer[Future]:
      override def nowMillis: Future[Long]                       = Future.successful(0L)
      override def sleep(duration: FiniteDuration): Future[Unit] = throw interrupt
      override private[codeberg4s] def sleepCancelable(duration: FiniteDuration): CancelableTimer.Armed[Future] =
        throw interrupt
    val pending   = send(SttpHttpPort(backend, configFor(Auth.Anonymous), timer), awkwardRequest)
    assert(Thread.interrupted(), "the synchronous InterruptedException cleared the interrupt status")
    assertEquals(backend.allInteractions.size, 0)
    pending.failed.map(error => assert(error.getCause.eq(interrupt), s"expected the sleep's interrupt, got $error"))

  test("the JDK's own header timeout is still armed on the request, alongside the whole-exchange bound"):
    val backend = recording(respondingOk)
    val config  = configFor(Auth.Anonymous).copy(readTimeout = 7.seconds)
    val port    = SttpHttpPort(backend, config, Idle)

    send(port, awkwardRequest).map(_ => assertEquals(sent(backend).options.readTimeout, 7.seconds))

  test("a base URI sttp cannot parse fails the call instead of throwing"):
    val backend = recording(respondingOk)
    val config  = configFor(Auth.Anonymous).copy(baseUri = orFail(BaseUri.from("https://forge.example:nope/api/v1")))
    val port    = SttpHttpPort(backend, config, Idle)

    send(port, awkwardRequest).map: result =>
      assertEquals(result, Left(TransportFailure(TransportCause.Unknown(SttpHttpPort.UnparseableBaseUri))))

  test("a negative body bound is refused before the request reaches the backend"):
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)

    send(port, awkwardRequest, -1L).map: result =>
      assertEquals(result, Left(TransportFailure(TransportCause.Unknown(BoundedResponseBody.NegativeLimit))))
      assertEquals(backend.allInteractions.size, 0)

  test("mustPropagateCleanupFailure forwards FailureCauses.mustPropagate"):
    assertEquals(SttpHttpPort.mustPropagateCleanupFailure(IOException("ordinary")), false)
    assertEquals(SttpHttpPort.mustPropagateCleanupFailure(InterruptedException("cancelled")), true)

  test("SttpHttpPort carries the IgnoresRedactedUri marker for silent-pipeline URI deferral"):
    val port: HttpPort[Future] = SttpHttpPort(recording(respondingOk), configFor(Auth.Anonymous), Idle)
    val marked                 = port match
      case _: IgnoresRedactedUri => true
      case _                     => false
    assert(marked)

  for
    (label, header) <- List(
                         "empty header name"                      -> (""                    -> "value"),
                         "blank header name"                      -> ("   "                 -> "value"),
                         "colon in header name"                   -> ("X:Injected"          -> "value"),
                         "space in header name"                   -> ("X Test"              -> "value"),
                         "tab in header name"                     -> ("X\tTest"             -> "value"),
                         "CR in header name"                      -> ("X\rTest"             -> "value"),
                         "LF in header name"                      -> ("X\nTest"             -> "value"),
                         "NUL control char in header name"        -> ("X\u0000Test"         -> "value"),
                         "DEL control char in header name"        -> ("X\u007fTest"         -> "value"),
                         "CR in header value"                     -> ("X-Custom"            -> "a\rb"),
                         "LF in header value"                     -> ("X-Custom"            -> "a\nb"),
                         "CRLF injection in header value"         -> ("X-Custom"            -> "a\r\nX-Evil: 1"),
                         "NUL control char in header value"       -> ("X-Custom"            -> "a\u0000b"),
                         "tab control char in header value"       -> ("X-Custom"            -> "a\tb"),
                         "PortOwned Authorization with CRLF"      -> ("Authorization"       -> "token x\r\nEvil: 1"),
                         "PortOwned lowercase auth with NUL"      -> ("authorization"       -> "token x\u0000"),
                         "PortOwned Proxy-Authorization with LF"  -> ("Proxy-Authorization" -> "Basic x\ny"),
                         "PortOwned User-Agent with control char" -> ("User-Agent"          -> "ua\u001f"),
                         "PortOwned Host with CRLF"           -> ("Host"           -> "evil.example\r\nX-Injected: 1"),
                         "PortOwned Authorization with colon" -> ("Authorization:" -> "token x"),
                         "slash in header name"               -> ("X/Bad"          -> "value"),
                         "equals in header name"              -> ("X=Bad"          -> "value"),
                         "paren in header name"               -> ("X(Bad)"         -> "value"),
                         "at-sign in header name"             -> ("X@Bad"          -> "value"),
                         "non-ASCII in header name"           -> ("X-CafÉ"         -> "value"),
                         "char > 0xFF in header value"        -> ("X-Custom"       -> "a\u0100b"),
                         "Cookie header with > 0xFF value"    -> ("Cookie"         -> "session=secret-\u0100"),
                         "Sudo header with > 0xFF value"      -> ("Sudo"           -> "admin-\u2603"),
                       )
  do
    test(s"unsafe request header ($label) is refused before reaching backend or arming timers"):
      val backend = recording(respondingOk)
      val timer   = ManualCancelableTimer()
      val port    = SttpHttpPort(backend, configFor(Auth.Token(token(Secret))), timer)
      val request = awkwardRequest.copy(headers = List("Accept" -> "application/json", header))

      send(port, request).map: result =>
        assertEquals(result, Left(TransportFailure(TransportCause.Unknown(SttpHttpPort.UnsafeHeader))))
        assert(!result.toString.contains("secret-"), result.toString)
        assert(!result.toString.contains("admin-"), result.toString)
        assertEquals(backend.allInteractions.size, 0)
        assertEquals(timer.requested, Nil)
        assertEquals(timer.pendingCount, 0)
        assertEquals(timer.cancelCount, 0)

  test("valid RFC 9110 tchar header names and <= 0xFF non-control values pass preflight"):
    val name    = "X-!#$%&'*+-.^_`|~09AZaz"
    val value   = "plain \u00A0\u00FF"
    val backend = recording(respondingOk)
    val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)
    val request = awkwardRequest.copy(headers = List(name -> value))

    send(port, request).map: result =>
      assertEquals(result.map(_.status), Right(200))
      assertEquals(headerOf(backend, name), Some(value))

  for
    (label, path) <- List(
                       "empty single segment"             -> List(""),
                       "empty leading segment"            -> List("", "repos"),
                       "empty middle segment"             -> List("repos", "", "issues"),
                       "empty trailing segment"           -> List("repos", ""),
                       "single dot segment"               -> List("repos", "."),
                       "double dot segment"               -> List("repos", "..", "admin"),
                       "embedded dot segment"             -> List("repos", "a/./b"),
                       "embedded double-dot segment"      -> List("repos", "a/../b"),
                       "leading dot-slash segment"        -> List("repos", "./secret-path"),
                       "trailing slash-dot-dot segment"   -> List("repos", "secret-path/.."),
                       "CR control character in segment"  -> List("repos", "secret-\rpath"),
                       "LF control character in segment"  -> List("repos", "secret-\npath"),
                       "CRLF in segment"                  -> List("repos", "secret-\r\npath"),
                       "NUL control character in segment" -> List("repos", "secret-\u0000path"),
                       "tab control character in segment" -> List("repos", "secret-\tpath"),
                       "DEL control character in segment" -> List("repos", "secret-\u007fpath"),
                       "C1 control character in segment"  -> List("repos", "secret-\u0085path"),
                     )
  do
    test(s"unsafe request path segment ($label) is refused before reaching backend or arming timers"):
      val backend = recording(respondingOk)
      val timer   = ManualCancelableTimer()
      val port    = SttpHttpPort(backend, configFor(Auth.Token(token(Secret))), timer)
      val request = awkwardRequest.copy(path = path)

      send(port, request).map: result =>
        assertEquals(result, Left(TransportFailure(TransportCause.Unknown(SttpHttpPort.UnsafePathSegment))))
        assert(!result.toString.contains("secret-"), result.toString)
        assertEquals(backend.allInteractions.size, 0)
        assertEquals(timer.requested, Nil)
        assertEquals(timer.pendingCount, 0)
        assertEquals(timer.cancelCount, 0)

  test("valid path segments including slashes, spaces, trailing slashes, and non-traversal dots pass preflight"):
    val validPaths = List(
      Nil,
      List("repos", "ow ner", "re/po", "issues"),
      List("gitignore", "templates", "Global/"),
      List("repos", "...", "a..b", "..a", "a.."),
    )
    Future.traverse(validPaths): path =>
      val backend = recording(respondingOk)
      val port    = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)
      send(port, awkwardRequest.copy(path = path)).map: result =>
        assertEquals(result.map(_.status), Right(200))
        assertEquals(backend.allInteractions.size, 1)

  test("NBSP and NNBSP media types and multipart names are refused at preflight without arming timers"):
    val payload = Array[Byte](1, 2, 3)
    val cases   = List("\u00A0", "\u2007", "\u202F", "\u2003", " \u00A0\u202F ").flatMap: blank =>
      List(
        RequestBody.Text("hi", blank)                                    -> SttpHttpPort.UnsafeMediaType,
        RequestBody.Binary(payload, blank)                               -> SttpHttpPort.UnsafeMediaType,
        RequestBody.Multipart("file", "notes.txt", payload, blank)       -> SttpHttpPort.UnsafeMultipartMediaType,
        RequestBody.Multipart(blank, "notes.txt", payload, "text/plain") -> SttpHttpPort.UnsafeMultipartName,
        RequestBody.Multipart("file", blank, payload, "text/plain")      -> SttpHttpPort.UnsafeMultipartName,
      )
    Future.traverse(cases): (body, expectedDetail) =>
      val backend = recording(respondingOk)
      val timer   = ManualCancelableTimer()
      val port    = SttpHttpPort(backend, configFor(Auth.Token(token(Secret))), timer)
      val request = awkwardRequest.copy(method = HttpMethod.Post, body = Some(body))
      send(port, request).map: result =>
        assertEquals(result, Left(TransportFailure(TransportCause.Unknown(expectedDetail))))
        assertEquals(backend.allInteractions.size, 0)
        assertEquals(timer.requested, Nil)
        assertEquals(timer.pendingCount, 0)
        assertEquals(timer.cancelCount, 0)

  test("a synchronous fatal throw from backend.send cancels armed CancelableTimer and propagates"):
    val primary  = LinkageError("sync fatal send")
    val timer    = ManualCancelableTimer()
    val delegate = BackendStub.asynchronousFuture
    val backend  = new DelegateBackend[Future, Any](delegate) with Backend[Future]:
      override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] =
        throw primary
    val port     = SttpHttpPort(backend, configFor(Auth.Anonymous), timer)
    val caught   =
      try
        send(port, awkwardRequest).discard
        None
      catch
        case error: LinkageError => Some(error)

    assert(caught.exists(_.eq(primary)), s"expected primary fatal error, got $caught")
    assertEquals(timer.requested, List(configFor(Auth.Anonymous).readTimeout))
    assertEquals(timer.pendingCount, 0)
    assertEquals(timer.cancelCount, 1)

  for (label, cancelError, expectsInterrupt) <- List(
                                                  (
                                                    "RuntimeException",
                                                    () => IllegalStateException("cancel failed"),
                                                    false
                                                  ),
                                                  (
                                                    "InterruptedException",
                                                    () => InterruptedException("cancel interrupted"),
                                                    true
                                                  ),
                                                  ("secondary LinkageError", () => LinkageError("cancel fatal"), false),
                                                )
  do
    test(s"throwing $label from CancelableTimer.cancel does not mask a synchronous fatal throw from backend.send"):
      val primary     = LinkageError("sync fatal send")
      val cancelCalls = AtomicInteger(0)
      val timer       = throwingCancelTimer(cancelCalls, () => throw cancelError(), Future.never)
      val backend     = new DelegateBackend[Future, Any](BackendStub.asynchronousFuture) with Backend[Future]:
        override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] =
          throw primary
      val port        = SttpHttpPort(backend, configFor(Auth.Anonymous), timer)
      val caught      =
        try
          send(port, awkwardRequest).discard
          None
        catch
          case error: Throwable => Some(error)

      assert(caught.exists(_.eq(primary)), s"expected primary fatal error, got $caught")
      assertEquals(cancelCalls.get(), 1)
      assertEquals(Thread.interrupted(), expectsInterrupt)

  for (label, cancelError, expectsInterrupt) <-
      List(
        ("RuntimeException", ()     => IllegalStateException("cancel failed"), false),
        ("InterruptedException", () => InterruptedException("cancel interrupted"), true),
      )
  do
    test(s"throwing $label from CancelableTimer.cancel after settlement does not escape"):
      val cancelCalls = AtomicInteger(0)
      val timer       = throwingCancelTimer(cancelCalls, () => throw cancelError(), Future.never)
      val port        = SttpHttpPort(respondingOk, configFor(Auth.Anonymous), timer)

      val result = Await.result(send(port, awkwardRequest), 5.seconds)
      assertEquals(result.map(_.status), Right(200))
      assertEquals(cancelCalls.get(), 1)
      assertEquals(Thread.interrupted(), expectsInterrupt)

  test("throwing RuntimeException from CancelableTimer.cancel on already-refused deadline does not escape"):
    val refused     = RejectedExecutionException("timer closed")
    val cancelCalls = AtomicInteger(0)
    val timer       =
      throwingCancelTimer(cancelCalls, () => throw IllegalStateException("cancel failed"), Future.failed(refused))
    val backend     = recording(respondingOk)
    val port        = SttpHttpPort(backend, configFor(Auth.Anonymous), timer)

    send(port, awkwardRequest).failed.map: error =>
      assert(error.eq(refused), s"expected deadline refusal, got $error")
      assertEquals(backend.allInteractions.size, 0)
      assertEquals(cancelCalls.get(), 1)

  private def throwingCancelTimer(
      cancelCalls: AtomicInteger,
      onCancel: () => Unit,
      effect: Future[Unit],
  ): CancelableTimer[Future] =
    new CancelableTimer[Future]:
      override def nowMillis: Future[Long]                       = Future.successful(0L)
      override def sleep(duration: FiniteDuration): Future[Unit] = effect

      override private[codeberg4s] def sleepCancelable(duration: FiniteDuration): CancelableTimer.Armed[Future] =
        CancelableTimer.Armed(
          effect,
          () =>
            cancelCalls.incrementAndGet().discard
            onCancel()
          ,
        )

  // --- fixtures -------------------------------------------------------------

  private def awkwardRequest: CodebergRequest =
    CodebergRequest(
      operation = "issues.list",
      method    = HttpMethod.Get,
      path      = List("repos", "ow ner", "re/po", "issues"),
      query     = List("state" -> "open", "q" -> "a b&c", "page" -> "2"),
      headers   = Nil,
      body      = None,
    )

  private def configFor(auth: Auth): CodebergConfig =
    CodebergConfig(auth).copy(baseUri = orFail(BaseUri.from("https://forge.example/api/v1")))

  private def send(
      port: SttpHttpPort,
      request: CodebergRequest,
      maxBodyBytes: Long = CodebergConfig.DefaultMaxResponseBodyBytes,
  ): Future[Either[TransportFailure, CodebergResponse]] =
    port.send(request, "https://forge.example/api/v1/repos/ow%20ner", maxBodyBytes)

  /** Sends once, waits for the response and keeps only a weak reference to it, so no local in a caller pins it. */
  private def weaklyHeldResponse(port: SttpHttpPort): WeakReference[CodebergResponse] =
    Await.result(send(port, awkwardRequest), 5.seconds) match
      case Right(response) => WeakReference(response)
      case Left(failure)   => fail(s"expected a response, got $failure")

  private def causeOf(error: Throwable): Future[TransportCause] =
    causeOfBackend(failingWith(error))

  private def causeOfRaw(error: Throwable): Future[TransportCause] =
    causeOfBackend(failingRawWith(error))

  private def causeOfBackend(backend: Backend[Future]): Future[TransportCause] =
    val port = SttpHttpPort(backend, configFor(Auth.Anonymous), Idle)

    send(port, awkwardRequest).map:
      case Left(failure) => failure.cause
      case Right(other)  => fail(s"expected a transport failure, got $other")

  private def headersOf(result: Either[TransportFailure, CodebergResponse]): Map[String, List[String]] =
    result match
      case Right(response) => response.headers
      case Left(failure)   => fail(s"expected a response, got $failure")

  // --- stub backends --------------------------------------------------------

  private def respondingOk: BackendStub[Future] =
    responding(200, Nil, "{}")

  private def responding(status: Int, headers: List[Header], body: String): BackendStub[Future] =
    BackendStub.asynchronousFuture.whenAnyRequest.thenRespond(ResponseStub.adjust(body, StatusCode(status), headers))

  /** A minimal sttp request, only so an `SttpClientException` can be built the way a real backend builds one. */
  private def sttpRequest: GenericRequest[?, ?] =
    basicRequest.get(Uri.unsafeParse("https://forge.example/api/v1"))

  /** An sttp request carrying a query secret, to assert no URI-embedding exception leaks host or query parameters. */
  private def sttpSecretRequest: GenericRequest[?, ?] =
    basicRequest.get(Uri.unsafeParse("https://forge.example/api/v1/repos?token=query-secret-value"))

  private def assertNoUriOrSecret(cause: TransportCause): Unit =
    val rendered = cause.toString
    assert(!rendered.contains("forge.example"), rendered)
    assert(!rendered.contains("query-secret-value"), rendered)

  private def failingWith(error: Throwable): BackendStub[Future] =
    BackendStub.asynchronousFuture.whenAnyRequest.thenThrow(error)

  /** Fails the returned Future with `error` verbatim, without `BackendStub`'s exception rewriting. */
  private def failingRawWith(error: Throwable): Backend[Future] =
    new DelegateBackend[Future, Any](BackendStub.asynchronousFuture) with Backend[Future]:
      override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] =
        Future.failed(error)

  /** A backend whose `send` throws an interrupt before returning a Future, as a blocking client does. */
  private def interruptingSend(message: String): Backend[Future] =
    new DelegateBackend[Future, Any](BackendStub.asynchronousFuture) with Backend[Future]:
      override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] =
        throw InterruptedException(message)

  /** A backend whose response never completes — a server that sent its headers and then stalled mid-body. */
  private def neverAnswering: BackendStub[Future] =
    BackendStub.asynchronousFuture.whenAnyRequest.thenRespondF(Future.never)

  private def recording(delegate: BackendStub[Future]): Backend[Future] & RecordingBackend =
    RecordingBackend(delegate)

  private def sent(backend: RecordingBackend): GenericRequest[?, ?] =
    backend.allInteractions.headOption match
      case Some((request, _)) => request
      case None               => fail("no request reached the backend")

  private def headerOf(backend: RecordingBackend, name: String): Option[String] =
    sent(backend).headers.find(_.is(name)).map(_.value)

  /** Every value sent under `name`, in order.
    *
    * [[headerOf]] reports the first match and so cannot tell "sent once" from "sent twice with different values", which
    * is exactly the difference the credential tests are about. `Header.is` compares the name case-insensitively, the
    * way HTTP does.
    */
  private def valuesOf(backend: RecordingBackend, name: String): List[String] =
    sent(backend).headers.filter(_.is(name)).map(_.value).toList

  // --- validated fixtures ---------------------------------------------------

  private def token(value: String): ApiToken =
    orFail(ApiToken.from(value))

  private def password(value: String): Password =
    orFail(Password.from(value))

  private def orFail[A](result: Either[ValidationError, A]): A =
    result match
      case Right(value) => value
      case Left(error)  => fail(s"invalid fixture: ${error.field} ${error.message}")
