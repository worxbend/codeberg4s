package com.worxbend.codeberg4s.examples

import com.worxbend.codeberg4s.auth.Auth
import com.worxbend.codeberg4s.core.Telemetry
import com.worxbend.codeberg4s.{CallContext, CodebergClient, CodebergConfig, CodebergError, Owner, RepoName}

import scala.concurrent.duration.{DurationInt, FiniteDuration}
import scala.concurrent.{Await, ExecutionContext, Future}

/** Seeing what the client does, by implementing the one observation port it offers.
  *
  * ==Running it==
  *
  * {{{
  * ./mill modules.examples.runMain com.worxbend.codeberg4s.examples.ObservingRequests
  * }}}
  *
  * ==Environment==
  *
  * None. It makes two anonymous calls against codeberg.org, one of which fails with a `404` so that the error callback
  * fires as well.
  *
  * ==Why a port and not a logger==
  *
  * The library has no logging dependency and writes nothing anywhere. A published artifact that drags SLF4J, Logback
  * and a configuration file behind it is a nuisance to embed, so the client reports what it does to a
  * [[com.worxbend.codeberg4s.core.Telemetry]] the application supplies and stays silent otherwise. Wire it to whatever
  * you already use; [[com.worxbend.codeberg4s.core.Telemetry.noOp]] is the default and allocates nothing per call.
  *
  * ==The contract an implementation must respect==
  *
  *   - '''Callbacks run on the client's execution path.''' One that blocks slows every request down. Hand work to the
  *     application's own executor rather than doing it inline; this example prints, which is cheap and is the point.
  *   - '''A non-fatal telemetry failure never fails the call it observed.''' Non-fatal sink errors are isolated so
  *     broken instrumentation does not break the application it instruments; fatal and interrupt causes still
  *     propagate.
  *   - '''`onRequest` fires once per attempt.''' A retried call produces several, which is exactly how a retry storm
  *     becomes visible.
  *   - '''`onError` fires once per failed attempt, and once more for the failure the caller finally receives.''' A line
  *     appearing twice is the contract, not a bug.
  *
  * ==Diagnostic redaction boundary==
  *
  * Before a [[com.worxbend.codeberg4s.CallContext]] or [[com.worxbend.codeberg4s.CodebergError]] reaches telemetry or
  * callers, the client redacts the URI, scrubs configured credentials from diagnostic fields before clipping, and
  * withholds payload-derived failure material on sensitive operations. Ordinary server text remains untrusted and is
  * not scanned for arbitrary unrelated or transformed secrets, so a production sink should keep its normal log policy
  * and escaping rules.
  */
object ObservingRequests:

  private val AwaitLimit: FiniteDuration = 2.minutes

  /** A real owner and a repository name that will not resolve, so the second call below is a `404`.
    *
    * Both are string literals, so the compiler checks them and there is no `Either` to unwrap. Being a valid name and
    * naming something that exists are different questions: only the first is decided here.
    */
  private val owner: Owner = Owner("forgejo")

  private val name: RepoName = RepoName("codeberg4s-no-such-repository")

  def main(args: Array[String]): Unit =
    given ExecutionContext = ExecutionContext.global

    // The observing constructor. Everything else about the client is unchanged;
    // there is no separate "instrumented client" type.
    val client: CodebergClient = CodebergClient(CodebergConfig(Auth.Anonymous), PrintingTelemetry)

    try
      ExampleConsole.heading("a call that succeeds")
      ExampleConsole.line(s"  version ${Await.result(client.version.get(), AwaitLimit).raw}")

      ExampleConsole.heading("a call that fails, so onError fires too")
      // The typed rail, so the 404 does not end the program before the
      // telemetry lines have been printed.
      val outcome = Await.result(client.repos.attempt.get(owner, name), AwaitLimit)
      ExampleConsole.line(s"  the caller received a Left: ${outcome.isLeft}")
    finally client.close()

  /** A telemetry that writes one line per event to standard output.
    *
    * `Telemetry` is parameterised by the effect the client runs in, which for the published client is always `Future`.
    * Each callback returns `F[Unit]`; `Future.successful` is the right answer for work that is already done by the time
    * the method returns.
    *
    * Every field of [[com.worxbend.codeberg4s.CallContext]] appears below, because between them they are what a bug
    * report needs: a stable operation id that is safe to alert on, the method, the redacted URI, the instance's
    * `x-request-id` when it sent one, and how long the attempt took.
    */
  private object PrintingTelemetry extends Telemetry[Future]:

    override def onRequest(ctx: CallContext): Future[Unit] =
      Future.successful(ExampleConsole.line(s"  -> ${render(ctx)}"))

    override def onResponse(ctx: CallContext, status: Int): Future[Unit] =
      Future.successful(ExampleConsole.line(s"  <- $status ${render(ctx)}"))

    override def onError(ctx: CallContext, error: CodebergError): Future[Unit] =
      // The client sanitizes configured credentials before this callback.
      // A production sink should additionally escape untrusted server text.
      Future.successful(ExampleConsole.line(s"  !! ${ctx.operation}: ${error.describe}"))

    private def render(ctx: CallContext): String =
      val requestId = ctx.requestId.getOrElse("none")
      s"${ctx.operation} ${ctx.method.wireName} ${ctx.uri} [request-id $requestId] ${ctx.durationMs}ms"
