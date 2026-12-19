package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.client.{FutureExec, FutureTimer, GuardedTelemetry}
import com.worxbend.codeberg4s.codec.ApiErrorBodyCodec
import com.worxbend.codeberg4s.core.{ApiPipeline, Exec, Telemetry}
import com.worxbend.codeberg4s.issues.IssueApi
import com.worxbend.codeberg4s.miscellaneous.MiscellaneousApi
import com.worxbend.codeberg4s.notifications.NotificationApi
import com.worxbend.codeberg4s.organizations.OrganizationApi
import com.worxbend.codeberg4s.paging.{PageNumber, PageParams}
import com.worxbend.codeberg4s.pulls.PullRequestApi
import com.worxbend.codeberg4s.repositories.RepositoryApi
import com.worxbend.codeberg4s.syntax.discard
import com.worxbend.codeberg4s.transport.SttpHttpPort
import com.worxbend.codeberg4s.users.UserApi

import sttp.client4.Backend

import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.util.control.NonFatal

import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/** The published entry point: one configured connection to one Forgejo or Codeberg instance.
  *
  * {{{
  * given ExecutionContext = ExecutionContext.global
  *
  * val client = CodebergClient(CodebergConfig(Auth.Token(token)))
  * client.repos.get(owner, name).map(_.starsCount).transform: outcome =>
  *   client.close()
  *   outcome
  * }}}
  *
  * '''Two rails, one implementation.''' Every operation appears twice — once on the resource group, failing the
  * `Future` with [[CodebergException]], and once under `.attempt`, returning `Either[CodebergError, A]` for library
  * failures. Defects, lifecycle failures and fatal effects remain failed Futures on both rails. The second is the first
  * with its library failure channel materialised by [[com.worxbend.codeberg4s.core.Exec.attempt]], so choosing a rail
  * is a choice of error style and never a choice of behaviour (ADR-0005).
  *
  * {{{
  * client.repos.get(owner, name)         // Future[Repository]
  * client.repos.attempt.get(owner, name) // Future[Either[CodebergError, Repository]]
  * }}}
  *
  * '''Thread safety.''' A client is immutable apart from its closed flag and is meant to be shared: build one per
  * instance you talk to, for the lifetime of the application, and hand it around. Building one per request would create
  * a scheduler thread and, on [[CodebergClient.apply]], an HTTP connection pool per request.
  *
  * '''Lifecycle.''' Implements `AutoCloseable` (so `scala.util.Using.resource` works directly): [[close]] releases what
  * this client owns. What that includes depends on how it was built — see [[CodebergClient.apply]] and
  * [[CodebergClient.usingBackend]].
  */
final class CodebergClient private (
    config: CodebergConfig,
    pipeline: ApiPipeline[Future],
    timer: FutureTimer,
    ownedBackend: Option[Backend[Future]],
)(using Exec[Future])
    extends AutoCloseable:

  /** The first page at this client's [[CodebergConfig.defaultPageSize]] — where a listing or a
    * [[com.worxbend.codeberg4s.paging.PageWalk]] against this client starts.
    *
    * This is how `defaultPageSize` reaches the listings: every listing takes explicit
    * [[com.worxbend.codeberg4s.paging.PageParams]], and this value is those params pre-filled from the configuration.
    * [[com.worxbend.codeberg4s.paging.PageParams.First]] is the config-free constant with the library-wide default
    * size; prefer `client.firstPage` when the client is in hand so a configured size is honoured.
    */
  val firstPage: PageParams = PageParams(PageNumber.First, config.defaultPageSize)

  /** `GET /version` — what software the instance is running. */
  val version: VersionApi = VersionApi(pipeline)

  /** Repository endpoints, such as `GET /repos/{owner}/{repo}`. */
  val repos: RepositoryApi = RepositoryApi(pipeline)

  /** User endpoints, such as `GET /user` and `GET /users/{username}`. */
  val users: UserApi = UserApi(pipeline, config.auth)

  /** Issue endpoints, including comments, labels and milestones. */
  val issues: IssueApi = IssueApi(pipeline)

  /** Pull-request endpoints, including merge, reviews and changed files. */
  val pulls: PullRequestApi = PullRequestApi(pipeline)

  /** Organisation and team endpoints. */
  val organizations: OrganizationApi = OrganizationApi(pipeline)

  /** Notification endpoints. All of them require authentication. */
  val notifications: NotificationApi = NotificationApi(pipeline)

  /** Instance-level endpoints: server settings, the signing key and markdown rendering. */
  val misc: MiscellaneousApi = MiscellaneousApi(pipeline)

  private val closing: AtomicBoolean = AtomicBoolean(false)

  private val release: Promise[Unit] = Promise[Unit]()

  /** Releases the resources this client owns.
    *
    * Always releases the scheduler thread behind the retry backoff and the read-timeout deadlines. Closes the HTTP
    * backend '''only''' when this client created it, that is when it was built by [[CodebergClient.apply]]; a backend
    * passed to [[CodebergClient.usingBackend]] belongs to the caller, who may well be sharing it with the rest of their
    * application, and closing it here would break them.
    *
    * Closing an owned backend ends the JDK `java.net.http.HttpClient` under it: this library calls that client's
    * `shutdown()`, which refuses new requests, lets the ones already sent run to completion, and returns without
    * waiting for them. The JDK also offers a `close()` that waits, and this method deliberately does not use it — see
    * "Idempotent" below. The `ExecutionContext` the client was built with is untouched, because that one belongs to the
    * caller.
    *
    * Idempotent and safe to call from any thread: later calls do nothing. This initiates shutdown without waiting for
    * physical HTTP drainage. The owned backend observes admitted physical send settlement to retain its I/O lane for
    * late acquisition and cleanup; that lane shuts down only after the last physical send settles.
    *
    * '''Logical lifecycle failures.''' A send reaching the closed timer fails with
    * [[java.util.concurrent.RejectedExecutionException]] before backend admission, whether the backend is owned or
    * injected. A pending exchange deadline or retry wait claimed by close fails with
    * [[java.util.concurrent.CancellationException]]. These remain failed Futures on both rails, not retryable
    * [[CodebergError]] values. A close/admission race can already have admitted a physical exchange; ending its logical
    * wrapper does not cancel the underlying Future or undo a remote mutation.
    *
    * '''Limits.''' Close settles timer-owned waits and logical exchange wrappers, not arbitrary public work stalled in
    * a telemetry callback or an undeliverable caller continuation. Keep the caller executor alive for delivery. The
    * outcome of an owned backend's close acknowledgement or failure is available as [[released]]; acknowledgement is
    * not proof that sockets, selector threads or all outstanding exchanges have terminated.
    */
  override def close(): Unit =
    if closing.compareAndSet(false, true) then
      val settled = AtomicBoolean(false)
      try
        try timer.close()
        finally
          release.completeWith(closeOwnedBackend()).discard
          settled.set(true)
      finally
        if !settled.get() then
          release.tryFailure(RejectedExecutionException("CodebergClient close aborted")).discard

  /** The outcome of releasing the backend this client owns — where a failed backend close is surfaced.
    *
    * Completes once [[close]] has been called '''and''' the owned backend's own `close()` has completed; fails with the
    * backend's failure when that `close()` returned a failed `Future` or threw a non-fatal error or
    * `InterruptedException`. If `backend.close()` throws a fatal error instead, that fatal error propagates out of
    * [[close]] while this `Future` settles with `RejectedExecutionException("CodebergClient close aborted")`. For a
    * client built by [[CodebergClient.usingBackend]] there is nothing to release, so it completes as soon as [[close]]
    * is called. It never completes on a client that is never closed.
    *
    * This reports close acknowledgement, not physical drainage. Admitted requests may still hold native connections or
    * the owned body-I/O lane until they settle; caller-owned requests are never canceled or drained here. Observe this
    * Future to report close failures, not to infer that every backend worker or socket has terminated.
    */
  def released: Future[Unit] = release.future

  /** `close()` on the owned backend as a `Future`, whether it completed, failed, threw or does not exist. A backend
    * that throws a non-fatal error or `InterruptedException` from `close()` — a user-supplied one, say — becomes a
    * failed `Future` rather than an exception out of [[close]] (restoring the thread interrupt flag on
    * `InterruptedException`), so a `finally` block that closes this client can never itself blow up on non-fatal or
    * interrupt errors, while fatal errors propagate after [[close]] settles [[released]].
    */
  private def closeOwnedBackend(): Future[Unit] =
    ownedBackend.fold(Future.unit): backend =>
      try backend.close()
      catch
        case error: InterruptedException =>
          Thread.currentThread().interrupt()
          Future.failed(error)
        case NonFatal(error)             =>
          Future.failed(error)

/** Ways to build a [[CodebergClient]], differing only in who owns the HTTP backend. */
object CodebergClient:

  /** Builds a client that creates and owns its own HTTP backend.
    *
    * The backend is a JDK-HTTP-client sttp backend configured with [[CodebergConfig.connectTimeout]], and
    * [[CodebergClient.close]] initiates orderly shutdown; physical termination follows outstanding request settlement.
    * This is the right constructor unless the application already has an sttp backend it wants reused.
    *
    * @param config
    *   the instance to talk to, the credentials, the retry policy and the timeouts
    */
  def apply(config: CodebergConfig)(using executionContext: ExecutionContext): CodebergClient =
    owning(config, SttpHttpPort.defaultBackend(config.connectTimeout, executionContext))

  /** Builds a client that reports what it does to `telemetry`.
    *
    * This library has no logging dependency and writes nothing anywhere, so this is the only way to see requests. A
    * [[com.worxbend.codeberg4s.core.Telemetry]] failure never fails the call it was observing — instrumentation that
    * breaks must not break the application it instruments. That covers both ways a callback can go wrong: throwing
    * where it stands, and returning a `Future` that fails afterwards. Either way the observation is lost and the
    * request's own outcome is what the caller receives. A fatal error — an `OutOfMemoryError`, say — is not swallowed,
    * because it says the process is no longer sound.
    *
    * Callbacks receive the same configured-credential-sanitized diagnostics as callers. Sensitive-operation failure
    * fields are withheld. Unrelated or transformed server secrets still require application logging policy.
    *
    * @param config
    *   the instance to talk to, the credentials, the retry policy and the timeouts
    * @param telemetry
    *   the observer; use [[com.worxbend.codeberg4s.core.Telemetry.noOp]] to disable
    */
  def apply(config: CodebergConfig, telemetry: Telemetry[Future])(using
      executionContext: ExecutionContext): CodebergClient =
    owning(config, SttpHttpPort.defaultBackend(config.connectTimeout, executionContext), Some(telemetry))

  /** Builds a client on a backend the caller owns.
    *
    * [[CodebergClient.close]] will '''not''' close `backend`; the caller closes it, after closing every client built on
    * it. Use this to share one connection pool across several clients, or to substitute a
    * `sttp.client4.testing.BackendStub` in a test.
    *
    * Note that sttp models the connect timeout as a property of the backend rather than of a request, so
    * [[CodebergConfig.connectTimeout]] is ignored here — configure it on `backend`. [[CodebergConfig.readTimeout]]
    * bounds the whole exchange of each request, headers and body, and is honoured either way; see
    * [[com.worxbend.codeberg4s.transport.SttpHttpPort]].
    *
    * @param config
    *   the instance to talk to, the credentials, the retry policy and the read timeout
    * @param backend
    *   the sttp backend to send on, owned and closed by the caller
    */
  def usingBackend(config: CodebergConfig, backend: Backend[Future])(using ExecutionContext): CodebergClient =
    build(config, backend, None, None)

  /** [[usingBackend]] with an observer. Ownership is unchanged: the caller closes `backend`. */
  def usingBackend(config: CodebergConfig, backend: Backend[Future], telemetry: Telemetry[Future])(using
      ExecutionContext): CodebergClient =
    build(config, backend, None, Some(telemetry))

  /** Builds a client that takes ownership of `backend` and closes it in [[CodebergClient.close]].
    *
    * Internal: both [[apply]] overloads delegate here once they have created a backend, and it is what lets the
    * ownership rule be tested without opening a real connection pool. Callers outside the library choose between
    * [[apply]] and [[usingBackend]], which is the whole decision.
    */
  private[codeberg4s] def owning(config: CodebergConfig, backend: Backend[Future])(using
      ExecutionContext): CodebergClient =
    owning(config, backend, None)

  /** [[owning]] with an optional observer; the single place that hands the client ownership of `backend`. */
  private def owning(config: CodebergConfig, backend: Backend[Future], telemetry: Option[Telemetry[Future]])(using
      ExecutionContext): CodebergClient =
    build(config, backend, Some(backend), telemetry)

  private def build(
      config: CodebergConfig,
      backend: Backend[Future],
      owned: Option[Backend[Future]],
      telemetry: Option[Telemetry[Future]],
  )(using ExecutionContext): CodebergClient =
    buildWith(
      config,
      backend,
      owned,
      telemetry,
      ()   => FutureTimer(),
      sink => if Telemetry.isNoOp(sink) then sink else GuardedTelemetry(sink),
    )

  /** Internal construction seam allowing tests to exercise cleanup when setup steps fail. */
  private[codeberg4s] def buildWith(
      config: CodebergConfig,
      backend: Backend[Future],
      owned: Option[Backend[Future]],
      telemetry: Option[Telemetry[Future]],
      createTimer: () => FutureTimer,
      guardTelemetry: Telemetry[Future] => Telemetry[Future],
  )(using ExecutionContext): CodebergClient =
    val transferred = AtomicBoolean(false)
    try
      given Exec[Future] = FutureExec()

      val timer = createTimer()
      try
        // Resolved here rather than at the call site because Telemetry.noOp needs
        // the Exec[Future] that only exists once this method has built it.
        //
        // A caller's sink is wrapped so that a callback which throws, or which
        // returns a failed Future, cannot fail the request it was watching; see
        // GuardedTelemetry for why the guard belongs here and not in Exec.attempt.
        // Telemetry.noOp is this library's own code and cannot fail, so both the
        // omitted default and an explicit Telemetry.noOp passed to build are left
        // unwrapped, preserving ApiPipeline's zero-overhead bypass.
        val observer = telemetry.fold(Telemetry.noOp[Future])(guardTelemetry)

        // The port shares the retry scheduler: every send races the whole exchange
        // against a readTimeout deadline on it, so the deadline costs no thread and
        // is released with the client. See SttpHttpPort's "Timeouts" note.
        val port = SttpHttpPort(backend, config, timer)

        val pipeline = ApiPipeline[Future](
          port,
          config,
          timer,
          observer,
          ApiErrorBodyCodec.parse,
        )

        val client = new CodebergClient(config, pipeline, timer, owned)
        transferred.set(true)
        client
      finally if !transferred.get() then closeQuietly(timer.close())
    finally if !transferred.get() then owned.foreach(closeOwnedQuietly)

  private def closeOwnedQuietly(backend: Backend[Future]): Unit =
    closeQuietly(backend.close().discard)

  private def closeQuietly(action: => Unit): Unit =
    try action
    catch
      case _: InterruptedException => Thread.currentThread().interrupt()
      case NonFatal(_)             => ()
