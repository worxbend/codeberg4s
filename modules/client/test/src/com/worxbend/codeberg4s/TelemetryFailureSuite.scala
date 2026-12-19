package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.auth.Auth
import com.worxbend.codeberg4s.client.GuardedTelemetry
import com.worxbend.codeberg4s.core.Telemetry
import com.worxbend.codeberg4s.syntax.discard

import sttp.client4.Backend
import sttp.client4.testing.BackendStub
import sttp.client4.testing.ResponseStub
import sttp.model.StatusCode

import munit.FunSuite

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise

/** The promise on [[CodebergClient.apply]]: a telemetry sink that breaks must not break the call it was watching.
  *
  * A sink is application code the library agreed to run on its own request path, and there are two ways for that code
  * to go wrong — it throws where it stands, or it hands back a `Future` that later fails. Neither is a
  * [[CodebergError]], so neither is something the caller of `repos.get` can act on; both used to reach that caller
  * anyway. Every test below asserts the same thing from a different angle: the call's own outcome still arrives.
  */
final class TelemetryFailureSuite extends FunSuite:

  private given ExecutionContext = munitExecutionContext

  private val Instance: BaseUri = BaseUri.from("https://forge.example/api/v1") match
    case Right(value) => value
    case Left(error)  => fail(s"invalid fixture: ${error.field} ${error.message}")

  test("a sink that throws inside onRequest does not fail the call"):
    onClient(TelemetryFailureSuite.throwing): client =>
      client.version.get().map(version => assertEquals(version.raw, TelemetryFailureSuite.Version))

  test("a sink that throws inside onRequest does not fail the typed rail either"):
    onClient(TelemetryFailureSuite.throwing): client =>
      client.version.attempt
        .get()
        .map(result => assertEquals(result.map(_.raw), Right(TelemetryFailureSuite.Version)))

  test("a sink whose onRequest returns a failed Future does not fail the call"):
    onClient(TelemetryFailureSuite.failing): client =>
      client.version.get().map(version => assertEquals(version.raw, TelemetryFailureSuite.Version))

  test("a sink whose onRequest returns a failed Future does not fail the typed rail either"):
    onClient(TelemetryFailureSuite.failing): client =>
      client.version.attempt
        .get()
        .map(result => assertEquals(result.map(_.raw), Right(TelemetryFailureSuite.Version)))

  for (form, sink) <- List(
                        "throws inside onError"                 -> TelemetryFailureSuite.throwingOnError,
                        "whose onError returns a failed Future" -> TelemetryFailureSuite.failingOnError
                      )
  do
    test(s"a sink that $form does not replace the call's own failure"):
      onClient(sink, missing): client =>
        client.version.get().failed.map:
          case CodebergException(error) => assertNotFound(error)
          case other                    => fail(s"expected the call's CodebergException, got $other")

    test(s"a sink that $form does not replace the call's own Left on the typed rail"):
      onClient(sink, missing): client =>
        client.version.attempt.get().map:
          case Left(error) => assertNotFound(error)
          case other       => fail(s"expected the call's Left, got $other")

  test("a fatal error from a sink is not swallowed"):
    val guarded = GuardedTelemetry(TelemetryFailureSuite.fatal)

    guarded.onRequest(TelemetryFailureSuite.SomeCall).failed.map: thrown =>
      assertEquals(rootCause(thrown).getClass, classOf[OutOfMemoryError])

  test("an interrupt from a sink is not swallowed"):
    val guarded = GuardedTelemetry(TelemetryFailureSuite.interrupted)

    guarded.onRequest(TelemetryFailureSuite.SomeCall).failed.map: thrown =>
      assertEquals(rootCause(thrown).getClass, classOf[InterruptedException])

  test("a pending sink Promise that later fails does not break the call on either rail"):
    val reqPromise1 = Promise[Unit]()
    val reqFuture1  = onClient(TelemetryFailureSuite.pendingRequest(reqPromise1)): client =>
      val out = client.version.get().map(version => assertEquals(version.raw, TelemetryFailureSuite.Version))
      reqPromise1.failure(TelemetryFailureSuite.boom).discard
      out

    val reqPromise2 = Promise[Unit]()
    val reqFuture2  = onClient(TelemetryFailureSuite.pendingRequest(reqPromise2)): client =>
      val out = client.version.attempt
        .get()
        .map(result => assertEquals(result.map(_.raw), Right(TelemetryFailureSuite.Version)))
      reqPromise2.failure(TelemetryFailureSuite.boom).discard
      out

    for
      _ <- reqFuture1
      _ <- reqFuture2
    yield ()

  test("a pending sink Promise failing with a fatal error or interrupt is not swallowed"):
    val fatalPromise     = Promise[Unit]()
    val interruptPromise = Promise[Unit]()
    val fatalOut         = GuardedTelemetry(TelemetryFailureSuite.pendingRequest(fatalPromise))
      .onRequest(TelemetryFailureSuite.SomeCall)
    val interruptOut     = GuardedTelemetry(TelemetryFailureSuite.pendingRequest(interruptPromise))
      .onRequest(TelemetryFailureSuite.SomeCall)

    assertEquals(fatalOut.value, None)
    assertEquals(interruptOut.value, None)

    val fatalErr     = OutOfMemoryError("pending heap gone")
    val interruptErr = InterruptedException("pending cancelled")
    fatalPromise.failure(fatalErr).discard
    interruptPromise.failure(interruptErr).discard

    for
      thrownFatal     <- fatalOut.failed
      thrownInterrupt <- interruptOut.failed
    yield
      assert(rootCause(thrownFatal).eq(fatalErr), s"fatal identity lost: $thrownFatal")
      assert(rootCause(thrownInterrupt).eq(interruptErr), s"interrupt identity lost: $thrownInterrupt")

  test("a direct synchronous raw InterruptedException from a sink is not swallowed on either rail"):
    val raw    = InterruptedException("raw synchronous cancelled")
    val direct =
      try
        GuardedTelemetry(TelemetryFailureSuite.throwingInterrupt(raw))
          .onRequest(TelemetryFailureSuite.SomeCall)
          .discard
        None
      catch case caught: InterruptedException => Some(caught)
    assert(direct.exists(_.eq(raw)), "direct raw InterruptedException was swallowed")

    for
      raised <- onClient(TelemetryFailureSuite.throwingInterrupt(raw))(_.version.get()).failed
      typed  <- onClient(TelemetryFailureSuite.throwingInterrupt(raw))(_.version.attempt.get()).failed
    yield
      assert(rootCause(raised).eq(raw), s"exception rail hid raw InterruptedException: $raised")
      assert(rootCause(typed).eq(raw), s"typed rail hid raw InterruptedException: $typed")

  // --- assertions -----------------------------------------------------------

  /** The throwable underneath however many `ExecutionException`s `Future` wrapped it in on the way here.
    *
    * Completing a promise with a fatal throwable boxes it, so the failure a test observes is the wrapper and the
    * identity worth asserting on is the thing inside.
    */
  private def rootCause(thrown: Throwable): Throwable =
    Option(thrown.getCause) match
      case Some(cause) => rootCause(cause)
      case None        => thrown

  /** The failure the `404` backend produces: an [[CodebergError.Api]] with that status, whatever the sink did. */
  private def assertNotFound(error: CodebergError): Unit =
    error match
      case CodebergError.Api(_, status, _, _) => assertEquals(status, 404)
      case other                              => fail(s"expected an Api 404, got $other")

  // --- fixtures -------------------------------------------------------------

  /** Runs `use` against a client that answers through `backend` (by default `200` with a version payload) and reports
    * to `telemetry`.
    */
  private def onClient[A](telemetry: Telemetry[Future], backend: Backend[Future] = responding)(
      use: CodebergClient => Future[A]
  ): Future[A] =
    val config = CodebergConfig(Auth.Anonymous).copy(baseUri = Instance)
    val client = CodebergClient.usingBackend(config, backend, telemetry)

    use(client).transform: outcome =>
      client.close()
      outcome

  private def responding: Backend[Future] =
    BackendStub.asynchronousFuture.whenAnyRequest
      .thenRespond(ResponseStub.adjust(s"""{"version": "${TelemetryFailureSuite.Version}"}""", StatusCode(200)))

  private def missing: Backend[Future] =
    BackendStub.asynchronousFuture.whenAnyRequest
      .thenRespond(ResponseStub.adjust("""{"message": "not found"}""", StatusCode(404)))

object TelemetryFailureSuite:

  private val Version: String = "12.0.1+gitea-1.22.0"

  /** What an ordinarily broken sink reports. Not a [[CodebergError]], so nothing downstream can turn it into one. */
  private def boom: RuntimeException = IllegalStateException("the telemetry sink is broken")

  /** A sink that does `request` when a call is announced, `failure` when a call fails, and nothing else.
    *
    * The sinks below differ only in which callback they break and how, so they are one definition with different
    * arguments rather than near-identical anonymous classes. Both parameters are by-name because some sinks throw
    * rather than return.
    */
  private def brokenSink(request: => Future[Unit] = Future.unit, failure: => Future[Unit] = Future.unit)
      : Telemetry[Future] = new Telemetry[Future]:

    override def onRequest(ctx: CallContext): Future[Unit] = request

    override def onResponse(ctx: CallContext, status: Int): Future[Unit] = Future.unit

    override def onError(ctx: CallContext, error: CodebergError): Future[Unit] = failure

  /** Throws where it stands, before any `Future` exists to carry the failure. */
  private def throwing: Telemetry[Future] = brokenSink(throw boom)

  /** Returns normally and fails afterwards. */
  private def failing: Telemetry[Future] = brokenSink(Future.failed(boom))

  /** Throws from onError, while the call is already failing. */
  private def throwingOnError: Telemetry[Future] = brokenSink(failure = throw boom)

  /** Fails afterwards from onError, while the call is already failing. */
  private def failingOnError: Telemetry[Future] = brokenSink(failure = Future.failed(boom))

  /** Reports that the process is no longer sound. The guard must let this through untouched. */
  private def fatal: Telemetry[Future] = brokenSink(Future.failed(OutOfMemoryError("the heap is gone")))

  /** Reports that someone asked for cancellation. Swallowing that would turn a cancellation into a hang. */
  private def interrupted: Telemetry[Future] = brokenSink(Future.failed(InterruptedException("cancelled")))

  /** Returns an incomplete Promise future from onRequest so tests exercise the async transform path. */
  private def pendingRequest(promise: Promise[Unit]): Telemetry[Future] = brokenSink(request = promise.future)

  /** Throws a raw InterruptedException synchronously from onRequest without pre-boxing it in a Future. */
  private def throwingInterrupt(error: InterruptedException): Telemetry[Future] = brokenSink(request = throw error)

  /** A context to hand a callback that is being tested on its own, away from a request. */
  private val SomeCall: CallContext = CallContext("version.get", HttpMethod.Get, "https://forge.example", None, 0L)
