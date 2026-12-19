package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.auth.ApiToken
import com.worxbend.codeberg4s.auth.Auth
import com.worxbend.codeberg4s.client.FutureTimer
import com.worxbend.codeberg4s.core.Telemetry
import com.worxbend.codeberg4s.paging.PageNumber
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.paging.PageSize
import com.worxbend.codeberg4s.repositories.RepositoryApi
import com.worxbend.codeberg4s.retry.RetryPolicy
import com.worxbend.codeberg4s.syntax.discard
import com.worxbend.codeberg4s.transport.SttpHttpPort

import sttp.capabilities.Effect
import sttp.client4.Backend
import sttp.client4.GenericRequest
import sttp.client4.Response
import sttp.client4.testing.RecordingBackend
import sttp.monad.MonadError

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import munit.FunSuite

import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.jdk.DurationConverters.ScalaDurationOps
import scala.util.Failure
import scala.util.Success
import scala.util.Try
import scala.util.Using

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** The published façade, end to end, mostly over a `BackendStub`.
  *
  * Two lifecycle tests use a real JDK HTTP client instead: one watches `close()` shut down the selector thread without
  * opening a socket, and one sends real requests through `CodebergClient(config, telemetry)` to a loopback `HttpServer`
  * to verify telemetry callbacks and clean `close()`/`released`.
  *
  * The subject here is the wiring, not the codecs — `modules/codec` already asserts decoding against the golden
  * captures. The payloads below are therefore small hand-written bodies chosen to exercise the seams: what a caller
  * gets back, what each rail does with a failure, whether a retry really re-sends, and what `close` owns.
  */
final class CodebergClientSuite extends FunSuite with ClientSuiteHarness:

  private val Handle: Owner = orFail(Owner.from("forgejo"))

  private val Name: RepoName = orFail(RepoName.from("forgejo"))

  test("version maps the instance's payload to a domain value"):
    onClient(responding(200, CodebergClientSuite.VersionBody)): client =>
      client.version.get().map(version => assertEquals(version, CodebergClientSuite.ExpectedVersion))

  test("the typed rail returns the same version as a Right"):
    onClient(responding(200, CodebergClientSuite.VersionBody)): client =>
      client.version.attempt.get().map(result => assertEquals(result, Right(CodebergClientSuite.ExpectedVersion)))

  test("repos.get maps the instance's payload to a domain repository"):
    onClient(responding(200, CodebergClientSuite.RepositoryBody)): client =>
      client.repos.get(Handle, Name).map: repository =>
        assertEquals(repository.id.value, 12345L)
        assertEquals(repository.slug.value, "forgejo/forgejo")
        assertEquals(repository.owner.login.value, "forgejo")
        assertEquals(repository.starsCount, 1234L)
        assertEquals(repository.topics.map(_.value), Vector("git", "forge"))

  test("repos.get targets /repos/{owner}/{repo} on the configured instance"):
    val backend = RecordingBackend(responding(200, CodebergClientSuite.RepositoryBody))

    onClientWith(backend, configFor(Auth.Anonymous)): client =>
      client.repos
        .get(Handle, Name)
        .map(_ => assertEquals(dialled(backend), "https://forge.example/api/v1/repos/forgejo/forgejo"))

  test("a 404 fails the convenience rail with a CodebergException carrying the Api failure"):
    onClient(responding(404, CodebergClientSuite.NotFoundBody)): client =>
      client.repos.get(Handle, Name).failed.map:
        case CodebergException(error) => assertEquals(summary(error), CodebergClientSuite.ExpectedNotFound)
        case other                    => fail(s"expected a CodebergException, got $other")

  test("a 404 reaches the typed rail as a Left reporting the very same failure"):
    onClient(responding(404, CodebergClientSuite.NotFoundBody)): client =>
      for
        raised <- client.repos.get(Handle, Name).failed
        typed  <- client.repos.attempt.get(Handle, Name)
      yield assertRailsAgree(raised, typed)

  test("a 503 is retried and the retry's payload is what the caller receives"):
    val backend = RecordingBackend(
      flakyThen(200, CodebergClientSuite.RepositoryBody)
    )

    onClientWith(backend, configFor(Auth.Anonymous)): client =>
      client.repos.get(Handle, Name).map: repository =>
        assertEquals(repository.slug.value, "forgejo/forgejo")
        assertEquals(backend.allInteractions.size, 2, "the 503 was not retried")

  test("a 200 whose payload does not fit the model becomes DecodingFailed, never an escaping codec exception"):
    onClient(responding(200, CodebergClientSuite.UnexpectedBody)): client =>
      client.repos.attempt.get(Handle, Name).map:
        case Left(CodebergError.DecodingFailed(_, snippet, path, _)) =>
          assertEquals(path.render, "$.id")
          assertEquals(snippet, CodebergClientSuite.UnexpectedBody)
        case other                                                   =>
          fail(s"expected a decoding failure, got $other")

  test("close releases a backend the client owns, however often it is called"):
    val backend = CountingBackend(responding(200, CodebergClientSuite.VersionBody))
    val client  = CodebergClient.owning(configFor(Auth.Anonymous), backend)

    client.close()
    client.close()

    assertEquals(backend.closes, 1)

  test("Using.resource closes an AutoCloseable client on normal exit and on failure"):
    val normalBackend = CountingBackend(responding(200, CodebergClientSuite.VersionBody))
    val normalClient  = Using.resource(CodebergClient.owning(configFor(Auth.Anonymous), normalBackend)): client =>
      val resource: AutoCloseable = client
      assert(!client.released.isCompleted, "client must remain open inside Using.resource")
      assertEquals(normalBackend.closes, 0)
      assert(resource eq client)
      client

    assertEquals(normalBackend.closes, 1)
    assertEquals(normalClient.released.value, Some(Success(())))

    val boom           = IllegalStateException("caller failed inside Using.resource")
    val failingBackend = CountingBackend(responding(200, CodebergClientSuite.VersionBody))
    val failingClient  = CodebergClient.owning(configFor(Auth.Anonymous), failingBackend)
    val outcome        = Try:
      Using.resource(failingClient): _ =>
        throw boom

    assertEquals(outcome, Failure(boom))
    assertEquals(failingBackend.closes, 1)
    assertEquals(failingClient.released.value, Some(Success(())))

  /** The stub above proves `close` was called; this proves the call reaches something.
    *
    * `CountingBackend` cannot tell a `close()` that released a connection pool from one that returned an
    * already-completed `Future` and did nothing, which is exactly what sttp's own backend used to do here. So this test
    * runs against a real JDK HTTP client and asks the client itself. No request is sent — the JDK starts the client's
    * selector thread when the client is built — so nothing here opens a socket.
    *
    * The execution context is this test's own rather than the suite's, because the assertion blocks the calling thread
    * and the client's callbacks must have a thread of their own to run on.
    */
  test("close terminates the JDK HTTP client behind a backend the client owns"):
    // munit continues on whichever thread completed the previous test's Future,
    // and the retry tests above are completed by the client's own scheduler
    // thread — which `CodebergClient.close` then interrupts, by design, to
    // abandon a retry that was waiting. So this body can start on a thread
    // whose interrupt flag is already set, and the blocking wait below would
    // throw InterruptedException before it waited at all. Clearing the flag
    // makes the test independent of which thread it was handed; nothing in this
    // suite is waiting to be interrupted.
    Thread.interrupted().discard

    val executor = ExecutionContext.fromExecutorService(Executors.newSingleThreadExecutor())

    try
      val http   = SttpHttpPort.defaultHttpClient(CodebergClientSuite.ConnectTimeout, executor)
      val client = CodebergClient.owning(configFor(Auth.Anonymous), SttpHttpPort.owning(http, executor))(using executor)

      assert(!http.isTerminated, "a client that was never closed already reports itself terminated")

      client.close()

      assert(
        http.awaitTermination(CodebergClientSuite.TerminationLimit.toJava),
        "close() left the JDK HTTP client running",
      )
    finally executor.shutdown()

  test("a call made after close on an owned backend fails with the scheduler's rejection, as close documents"):
    // The required deadline is refused before any backend admission, so this
    // lifecycle failure remains a failed Future instead of entering retry.
    // See the sibling test's note about the interrupt flag.
    Thread.interrupted().discard

    val executor = ExecutionContext.fromExecutorService(Executors.newSingleThreadExecutor())

    try
      val http   = SttpHttpPort.defaultHttpClient(CodebergClientSuite.ConnectTimeout, executor)
      val client = CodebergClient.owning(configFor(Auth.Anonymous), SttpHttpPort.owning(http, executor))(using executor)

      client.close()

      val outcome = Await.ready(client.version.get(), CodebergClientSuite.TerminationLimit).value

      outcome match
        case Some(Failure(_: RejectedExecutionException)) => ()
        case other                                        => fail(s"expected the scheduler's rejection, got $other")
    finally executor.shutdown()

  test("CodebergClient(config, telemetry) observes loopback HTTP requests and releases cleanly on close"):
    Thread.interrupted().discard

    val caller    = ExecutionContext.fromExecutorService(Executors.newSingleThreadExecutor())
    val peer      = Executors.newSingleThreadExecutor()
    val requests  = ConcurrentLinkedQueue[CallContext]()
    val responses = ConcurrentLinkedQueue[(CallContext, Int)]()
    val errors    = ConcurrentLinkedQueue[(CallContext, CodebergError)]()
    val server    = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    try
      server.setExecutor(peer)
      server
        .createContext(
          "/api/v1/version",
          exchange => CodebergClientSuite.respondLoopback(exchange, 200, CodebergClientSuite.VersionBody),
        )
        .discard
      server
        .createContext(
          "/api/v1/repos/forgejo/forgejo",
          exchange => CodebergClientSuite.respondLoopback(exchange, 404, CodebergClientSuite.NotFoundBody),
        )
        .discard
      server.start()

      val base   = orFail(BaseUri.from(s"http://127.0.0.1:${server.getAddress.getPort}/api/v1"))
      val config = CodebergConfig(Auth.Anonymous).copy(baseUri = base, retry = RetryPolicy.Off)
      val sink   = new Telemetry[Future]:
        override def onRequest(ctx: CallContext): Future[Unit]                     =
          requests.add(ctx).discard
          Future.unit
        override def onResponse(ctx: CallContext, status: Int): Future[Unit]       =
          responses.add((ctx, status)).discard
          Future.unit
        override def onError(ctx: CallContext, error: CodebergError): Future[Unit] =
          errors.add((ctx, error)).discard
          Future.unit

      val client = CodebergClient(config, sink)(using caller)
      try
        val version = Await.result(client.version.get(), CodebergClientSuite.TerminationLimit)
        assertEquals(version, CodebergClientSuite.ExpectedVersion)

        val missing = Await.result(client.repos.attempt.get(Handle, Name), CodebergClientSuite.TerminationLimit)
        missing match
          case Left(error: CodebergError.Api) =>
            assertEquals(summary(error), CodebergClientSuite.ExpectedNotFound)
          case other                          => fail(s"expected a 404 Api failure, got $other")

        assert(!client.released.isCompleted, "client must remain open until close()")
      finally
        client.close()
        client.close()
        Await.result(client.released, CodebergClientSuite.TerminationLimit)

      assertEquals(client.released.value, Some(Success(())))
      assert(!caller.isShutdown, "client must not shut down its caller executor")

      val seenRequests  = requests.asScala.toList
      val seenResponses = responses.asScala.toList
      val seenErrors    = errors.asScala.toList

      assertEquals(
        seenRequests.map(ctx => (ctx.operation, ctx.method, ctx.uri)),
        List(
          (VersionApi.Operation, HttpMethod.Get, s"${base.value}/version"),
          (RepositoryApi.GetOperation, HttpMethod.Get, s"${base.value}/repos/forgejo/forgejo"),
        ),
      )
      assertEquals(
        seenResponses.map((ctx, status) => (ctx.operation, status)),
        List(
          (VersionApi.Operation, 200),
          (RepositoryApi.GetOperation, 404),
        ),
      )
      assertEquals(
        seenErrors.map((ctx, err) => (ctx.operation, summary(err))),
        List(
          (RepositoryApi.GetOperation, CodebergClientSuite.ExpectedNotFound),
          (RepositoryApi.GetOperation, CodebergClientSuite.ExpectedNotFound),
        ),
      )
    finally
      server.stop(0)
      peer.shutdownNow().discard
      caller.shutdownNow().discard
      val peerTerminated   = peer.awaitTermination(5L, TimeUnit.SECONDS)
      val callerTerminated = caller.awaitTermination(5L, TimeUnit.SECONDS)
      assert(peerTerminated, "loopback server executor did not terminate")
      assert(callerTerminated, "caller executor did not terminate")

  test("released completes once an owned backend has closed"):
    val backend = CountingBackend(responding(200, CodebergClientSuite.VersionBody))
    val client  = CodebergClient.owning(configFor(Auth.Anonymous), backend)

    assert(!client.released.isCompleted, "nothing has been released before close")

    client.close()

    assertEquals(client.released.value, Some(Success(())))

  test("released surfaces a backend whose close failed, which close itself does not report"):
    val boom = IllegalStateException("the pool would not drain")
    val backend = CodebergClientSuite.FailingClose(responding(200, CodebergClientSuite.VersionBody), Future.failed(boom))
    val client = CodebergClient.owning(configFor(Auth.Anonymous), backend)

    client.close()

    assertEquals(client.released.value, Some(Failure(boom)))

  test("a backend whose close throws fails released rather than close"):
    val boom    = IllegalStateException("close is not supported")
    val backend = CodebergClientSuite.FailingClose(responding(200, CodebergClientSuite.VersionBody), throw boom)
    val client  = CodebergClient.owning(configFor(Auth.Anonymous), backend)

    client.close()

    assertEquals(client.released.value, Some(Failure(boom)))

  test(
    "a backend whose close throws InterruptedException restores interrupt status and fails released rather than close"
  ):
    Thread.interrupted().discard
    try
      val boom    = InterruptedException("close interrupted")
      val closes  = AtomicInteger(0)
      val backend = CodebergClientSuite.FailingClose(
        responding(200, CodebergClientSuite.VersionBody), {
          closes.incrementAndGet().discard
          throw boom
        },
      )
      val client  = CodebergClient.owning(configFor(Auth.Anonymous), backend)

      client.close()
      val interruptedAfterClose = Thread.interrupted()
      client.close()

      assert(interruptedAfterClose, "interrupt status was not restored")
      assertEquals(closes.get(), 1)
      client.released.value match
        case Some(Failure(error)) =>
          val matches = error.eq(boom) || Option(error.getCause).exists(_.eq(boom))
          assert(matches, s"expected InterruptedException, got $error")
        case other                => fail(s"expected failed released, got $other")
    finally Thread.interrupted().discard

  test("a backend whose close throws a fatal Error settles released before propagating"):
    val boom    = LinkageError("close fatal")
    val closes  = AtomicInteger(0)
    val backend = CodebergClientSuite.FailingClose(
      responding(200, CodebergClientSuite.VersionBody), {
        closes.incrementAndGet().discard
        throw boom
      },
    )
    val client  = CodebergClient.owning(configFor(Auth.Anonymous), backend)

    val thrown =
      try Right(client.close())
      catch case error: LinkageError => Left(error)

    thrown match
      case Left(error) => assert(error.eq(boom), s"expected fatal error, got $error")
      case other       => fail(s"expected fatal error to propagate, got $other")

    assertEquals(closes.get(), 1)
    assert(client.released.isCompleted, "released was left incomplete after fatal close failure")
    assert(client.released.value.exists(_.isFailure), s"expected failed released, got ${client.released.value}")

    client.close()
    assertEquals(closes.get(), 1)

  test("explicit Telemetry.noOp passed to usingBackend preserves ApiPipeline's zero-overhead bypass"):
    val backend     = responding(200, CodebergClientSuite.VersionBody)
    val config      = configFor(Auth.Anonymous)
    val passiveSink = new Telemetry[Future]:
      override def onRequest(ctx: CallContext): Future[Unit]                     = Future.unit
      override def onResponse(ctx: CallContext, status: Int): Future[Unit]       = Future.unit
      override def onError(ctx: CallContext, error: CodebergError): Future[Unit] = Future.unit

    def measureTasks(buildClient: ExecutionContext => CodebergClient): (ServerVersion, Int) =
      val scheduled = AtomicInteger(0)
      val counting  = new ExecutionContext:
        override def execute(runnable: Runnable): Unit     =
          scheduled.incrementAndGet().discard
          ExecutionContext.parasitic.execute(runnable)
        override def reportFailure(cause: Throwable): Unit = ExecutionContext.parasitic.reportFailure(cause)
      val client    = buildClient(counting)
      try
        val version = Await.result(client.version.get(), CodebergClientSuite.TerminationLimit)
        (version, scheduled.get())
      finally client.close()

    val (omittedVersion, omittedTasks)   = measureTasks(ec => CodebergClient.usingBackend(config, backend)(using ec))
    val (explicitVersion, explicitTasks) =
      measureTasks(ec => CodebergClient.usingBackend(config, backend, Telemetry.noOp[Future])(using ec))
    val (activeVersion, activeTasks)     =
      measureTasks(ec => CodebergClient.usingBackend(config, backend, passiveSink)(using ec))

    assertEquals(omittedVersion, CodebergClientSuite.ExpectedVersion)
    assertEquals(explicitVersion, CodebergClientSuite.ExpectedVersion)
    assertEquals(activeVersion, CodebergClientSuite.ExpectedVersion)
    assertEquals(
      explicitTasks,
      omittedTasks,
      "explicit Telemetry.noOp should match omitted telemetry without invoking GuardedTelemetry",
    )
    assert(
      activeTasks > omittedTasks,
      s"expected active telemetry ($activeTasks tasks) to schedule more work than the no-op bypass ($omittedTasks tasks)",
    )

  test("buildWith closes an owned backend when timer creation fails"):
    val boom    = IllegalStateException("timer creation failed")
    val backend = CountingBackend(responding(200, CodebergClientSuite.VersionBody))

    val outcome = Try:
      CodebergClient.buildWith(
        configFor(Auth.Anonymous),
        backend,
        Some(backend),
        None,
        () => throw boom,
        identity,
      )

    assertEquals(outcome, Failure(boom))
    assertEquals(backend.closes, 1)

  test("buildWith closes both timer and owned backend when telemetry setup fails"):
    val boom     = IllegalStateException("telemetry guard failed")
    val backend  = CountingBackend(responding(200, CodebergClientSuite.VersionBody))
    val timerRef = AtomicReference[Option[FutureTimer]](None)

    val outcome = Try:
      CodebergClient.buildWith(
        configFor(Auth.Anonymous),
        backend,
        Some(backend),
        Some(Telemetry.noOp[Future]),
        () =>
          val timer = FutureTimer()
          timerRef.set(Some(timer))
          timer
        ,
        _  => throw boom,
      )

    assertEquals(outcome, Failure(boom))
    assertEquals(backend.closes, 1)

    val timer = timerRef.get().getOrElse(fail("timer was not created before telemetry setup failed"))
    Await.ready(timer.sleep(1.second), CodebergClientSuite.TerminationLimit).value match
      case Some(Failure(_: RejectedExecutionException)) => ()
      case other                                        => fail(s"expected closed timer rejection, got $other")

  test("buildWith suppresses NonFatal close errors from an owned backend without masking the primary failure"):
    val primary = IllegalStateException("primary build failure")
    val closes  = AtomicInteger(0)
    val backend = CodebergClientSuite.FailingClose(
      responding(200, CodebergClientSuite.VersionBody), {
        closes.incrementAndGet().discard
        throw IllegalStateException("secondary close failure")
      },
    )

    val outcome = Try:
      CodebergClient.buildWith(
        configFor(Auth.Anonymous),
        backend,
        Some(backend),
        Some(Telemetry.noOp[Future]),
        () => FutureTimer(),
        _  => throw primary,
      )

    outcome match
      case Failure(error) => assert(error.eq(primary), s"expected primary failure, got $error")
      case other          => fail(s"expected primary failure, got $other")
    assertEquals(closes.get(), 1)

  test("buildWith suppresses InterruptedException from an owned backend close and restores interrupt status"):
    Thread.interrupted().discard
    try
      val primary = IllegalStateException("primary build failure")
      val closes  = AtomicInteger(0)
      val backend = CodebergClientSuite.FailingClose(
        responding(200, CodebergClientSuite.VersionBody), {
          closes.incrementAndGet().discard
          throw InterruptedException("secondary close interrupt")
        },
      )

      val outcome               = Try:
        CodebergClient.buildWith(
          configFor(Auth.Anonymous),
          backend,
          Some(backend),
          Some(Telemetry.noOp[Future]),
          () => FutureTimer(),
          _  => throw primary,
        )
      val interruptedAfterBuild = Thread.interrupted()

      assert(interruptedAfterBuild, "interrupt status was not restored")
      outcome match
        case Failure(error) => assert(error.eq(primary), s"expected primary failure, got $error")
        case other          => fail(s"expected primary failure, got $other")
      assertEquals(closes.get(), 1)
    finally Thread.interrupted().discard

  test("buildWith leaves a caller-owned backend open when setup fails"):
    val boom    = IllegalStateException("timer creation failed")
    val backend = CountingBackend(responding(200, CodebergClientSuite.VersionBody))

    val outcome = Try:
      CodebergClient.buildWith(
        configFor(Auth.Anonymous),
        backend,
        None,
        None,
        () => throw boom,
        identity,
      )

    assertEquals(outcome, Failure(boom))
    assertEquals(backend.closes, 0)

  test("released completes at once for a backend the caller supplied, since there is nothing to release"):
    val client = CodebergClient.usingBackend(configFor(Auth.Anonymous), responding(200, CodebergClientSuite.VersionBody))

    client.close()

    assertEquals(client.released.value, Some(Success(())))

  test("close leaves a backend the caller supplied open, because the caller owns it"):
    val backend = CountingBackend(responding(200, CodebergClientSuite.VersionBody))
    val client  = CodebergClient.usingBackend(configFor(Auth.Anonymous), backend)

    client.close()
    client.close()

    assertEquals(backend.closes, 0)

  test("firstPage is page one at the configured default page size"):
    val size   = orFail(PageSize.from(7))
    val config = configFor(Auth.Anonymous).copy(defaultPageSize = size)
    val client = CodebergClient.usingBackend(config, responding(200, CodebergClientSuite.VersionBody))

    try assertEquals(client.firstPage, PageParams(PageNumber.First, size))
    finally client.close()

  test("a configured token appears in nothing the caller can see about a failure"):
    val config = configFor(Auth.Token(orFail(ApiToken.from(CodebergClientSuite.Secret))))

    onClientWith(responding(404, CodebergClientSuite.NotFoundBody), config): client =>
      client.repos.get(Handle, Name).failed.map: thrown =>
        val rendered = List(thrown.getMessage, thrown.toString, thrown.getStackTrace.mkString(" ")).mkString(" | ")

        assert(!rendered.contains(CodebergClientSuite.Secret), rendered)

  test("close settles an outstanding convenience call without closing an injected backend"):
    assertOutstandingSettles(client => client.version.get())

  test("close preserves lifecycle failure on the typed rail instead of leaving it pending"):
    assertOutstandingSettles(client => client.version.attempt.get())

  private def assertOutstandingSettles[A](call: CodebergClient => Future[A]): Unit =
    val pending = Promise[Nothing]()
    val closes  = AtomicInteger()
    val backend = new Backend[Future]:
      override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] = pending.future
      override def close(): Future[Unit]                                                          =
        closes.incrementAndGet().discard
        Future.unit
      override def monad: MonadError[Future] = responding(200, CodebergClientSuite.VersionBody).monad
    val client  = CodebergClient.usingBackend(configFor(Auth.Anonymous), backend)(using ExecutionContext.parasitic)
    try
      val outcome = call(client)
      assert(!outcome.isCompleted, "the backend has not answered")
      client.close()
      outcome.value match
        case Some(Failure(_: CancellationException)) => ()
        case other => fail(s"close must settle the outstanding call with lifecycle failure, got $other")
    finally
      client.close()
      pending.tryFailure(CancellationException("test teardown")).discard
    assertEquals(closes.get(), 0, "the client closed an injected backend")

  // --- fixtures -------------------------------------------------------------

  private def configFor(auth: Auth): CodebergConfig =
    CodebergConfig(auth).copy(baseUri = Instance, retry = ClientSuiteHarness.PromptRetry)

  /** Runs `use` against an anonymous client on `backend`, closing the client whatever the outcome. */
  private def onClient[A](backend: Backend[Future])(use: CodebergClient => Future[A]): Future[A] =
    onClientWith(backend, configFor(Auth.Anonymous))(use)

  private def onClientWith[A](backend: Backend[Future], config: CodebergConfig)(
      use: CodebergClient => Future[A]
  ): Future[A] =
    val client = CodebergClient.usingBackend(config, backend)

    Try(use(client)).fold(Future.failed, identity).transform: outcome =>
      client.close()
      outcome

/** The response bodies this suite stubs, kept out of the test bodies so each test reads as one behaviour. */
object CodebergClientSuite:

  /** A backend that answers requests from `delegate` and whose `close()` does whatever `closing` does — fails, or
    * throws — so the suite can watch where that outcome surfaces.
    */
  private final class FailingClose(delegate: Backend[Future], closing: => Future[Unit]) extends Backend[Future]:

    override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] =
      delegate.send(request)

    override def close(): Future[Unit] = closing

    override def monad: MonadError[Future] = delegate.monad

  private def respondLoopback(exchange: HttpExchange, status: Int, body: String): Unit =
    val bytes = body.getBytes(StandardCharsets.UTF_8)
    try
      exchange.sendResponseHeaders(status, bytes.length.toLong)
      exchange.getResponseBody.write(bytes)
    finally exchange.close()

  /** A token that must not turn up in any rendering of a failure. */
  private val Secret: String = "cb-0123456789abcdef-secret"

  private val ConnectTimeout: FiniteDuration = 3.seconds

  /** Generous on purpose: an idle JDK HTTP client terminates in single-digit milliseconds, so this is a hang detector
    * rather than a race the test is trying to win.
    */
  private val TerminationLimit: FiniteDuration = 10.seconds

  private val ExpectedVersion: ServerVersion = ServerVersion("16.0.0-dev-668-1bdb1938+gitea-1.22.0")

  private val VersionBody: String = s"""{"version": "${ExpectedVersion.raw}"}"""

  /** The shape `golden/repository/repo-single.json` has, reduced to the keys these tests assert on. */
  private val RepositoryBody: String =
    """{
      |  "id": 12345,
      |  "owner": {"id": 42, "login": "forgejo", "full_name": "Forgejo"},
      |  "name": "forgejo",
      |  "full_name": "forgejo/forgejo",
      |  "description": "Beyond coding. We forge.",
      |  "private": false,
      |  "fork": false,
      |  "parent": null,
      |  "stars_count": 1234,
      |  "topics": ["git", "forge"],
      |  "default_branch": "forgejo"
      |}""".stripMargin

  /** `golden/error/404-repo-not-found.json`, in one line. */
  private val NotFoundBody: String =
    """{"message": "The target couldn't be found.", "url": "https://codeberg.org/api/swagger", "errors": []}"""

  /** Well-formed JSON carrying none of the keys a repository cannot do without. */
  private val UnexpectedBody: String = """{"unexpected": true}"""

  private val ExpectedNotFound: (String, Int, Option[String]) =
    (RepositoryApi.GetOperation, 404, Some("The target couldn't be found."))
