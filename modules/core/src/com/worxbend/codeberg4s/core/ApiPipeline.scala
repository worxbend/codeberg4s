package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.core.Exec.{flatMap, map}
import com.worxbend.codeberg4s.paging.{Page, PageParams}
import com.worxbend.codeberg4s.syntax.discard
import com.worxbend.codeberg4s.{ApiErrorBody, CallContext, CodebergConfig, CodebergError, JsonPath}

import scala.annotation.tailrec
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

import java.lang.StringBuilder as JStringBuilder

/** The single path every API call takes: send, retry, classify, decode, observe.
  *
  * Endpoints describe *what* to call by building a [[CodebergRequest]]; this class owns *how* a call is made. Keeping
  * it in one place is what makes the cross-cutting guarantees checkable rather than aspirational — every failure
  * carries a [[com.worxbend.codeberg4s.CallContext]] with a redacted URI, every attempt is observed, and no endpoint
  * gets to decide for itself what a `503` means.
  *
  * '''Order of events for one attempt.''' [[Telemetry.onRequest]], the send, then [[Telemetry.onResponse]] if a
  * response arrived, then [[Telemetry.onError]] if the attempt failed. The retry engine repeats that whole sequence, so
  * a retried call produces one triple per attempt, and [[Telemetry.onError]] is called once more with the failure the
  * caller finally receives — which is [[com.worxbend.codeberg4s.CodebergError.RetriesExhausted]] when the retry policy
  * ran out of attempts on a failure it was repeating, and the last failure unwrapped otherwise. A telemetry callback
  * that fails in `F`'s error channel is swallowed here: observation must not decide whether a request succeeded. A
  * callback that fails some other way — a raw throw, or an `F` whose failure channel is wider than
  * [[com.worxbend.codeberg4s.CodebergError]] — is out of this class's reach, because [[Exec.attempt]] deliberately
  * catches nothing else; whoever hands a caller's sink to this pipeline is responsible for wrapping it.
  *
  * '''Failure contract.''' `Left`/raised values are always a [[com.worxbend.codeberg4s.CodebergError]]:
  *   - no response at all becomes [[com.worxbend.codeberg4s.CodebergError.Transport]];
  *   - a non-2xx status becomes [[com.worxbend.codeberg4s.CodebergError.Api]] carrying the parsed error payload, or
  *     [[com.worxbend.codeberg4s.ApiErrorBody.Empty]] when the payload could not be read. An unreadable error body
  *     never masks the status;
  *   - a 2xx payload that does not decode becomes [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] with the
  *     failing JSON path and an excerpt of the body bounded at
  *     [[com.worxbend.codeberg4s.CodebergError.MaxSnippetLength]] — or, when the [[Decode]] instance declared itself
  *     [[Decode.sensitive]] because the endpoint can carry a credential, [[ApiPipeline.redactedSnippet]] in place of
  *     the excerpt, the root path and a fixed reason. Sensitive calls also withhold server error fields, response ids
  *     and transport details, since those can echo credentials unknown to this client;
  *   - a failure the retry engine gave up on becomes [[com.worxbend.codeberg4s.CodebergError.RetriesExhausted]],
  *     preserving the last underlying failure.
  *
  * Duration uses [[Timer.nowMillis]] around the send and is reproducible with a fake timer. The production clock is
  * wall-clock milliseconds, can jump, and includes continuation scheduling/observation delays; it is not monotonic wire
  * latency or a total-call elapsed-time budget.
  *
  * @param http
  *   the transport port; the only thing here that touches the network
  * @param config
  *   the deployment being talked to — the base URI the redacted URI is built from, and the retry policy
  * @param timer
  *   measures attempt duration and performs the retry backoff
  * @param telemetry
  *   observation hooks; failures from these are discarded
  * @param errorBody
  *   parses a non-2xx payload. Core cannot read JSON, so the `codec` module injects the real parser and a test injects
  *   a stub. It may fail however it likes — an exception from it yields [[com.worxbend.codeberg4s.ApiErrorBody.Empty]]
  * @tparam F
  *   the effect the client runs in
  */
final class ApiPipeline[F[_]](
    http: HttpPort[F],
    config: CodebergConfig,
    timer: Timer[F],
    telemetry: Telemetry[F],
    errorBody: String => ApiErrorBody,
)(using exec: Exec[F])(using JitterSource):

  private val engine: RetryEngine[F]      = RetryEngine[F](config.retry, timer)
  private val hasTelemetry: Boolean       = !Telemetry.isNoOp(telemetry)
  private val ignoresRedactedUri: Boolean =
    http match
      case _: IgnoresRedactedUri => true
      case _                     => false
  private val diagnostics                 = DiagnosticRedaction(config.auth)
  private val sanitizedBaseUri: String    =
    val base    = if diagnostics.hasSecrets then diagnostics.text(config.baseUri.value) else config.baseUri.value
    val builder = JStringBuilder(base.length)
    Redaction.appendSafeBase(builder, base)
    if diagnostics.hasSecrets then diagnostics.text(builder.toString) else builder.toString

  /** Sends `request` under the retry policy and decodes a successful body into `A`.
    *
    * @param request
    *   the call to make
    * @param eligibility
    *   whether repeating this call is acceptable at all; a mutating endpoint passes
    *   [[RetryEligibility.IdempotentOnly]], [[RetryEligibility.Never]], or [[RetryEligibility.AlwaysRetry]] when
    *   repeating it is harmless (as the label and notification endpoints do)
    * @return
    *   the decoded value, or a [[com.worxbend.codeberg4s.CodebergError]] in `F`'s error channel
    */
  def call[A](request: CodebergRequest, eligibility: RetryEligibility)(using decode: Decode[A]): F[A] =
    perform(request, eligibility, config.maxResponseBodyBytes, ApiPipeline.Disclosure.of(decode), ApiPipeline.Unanswered)(
      response => decoded[A](response.body)
    )

  /** As [[call]], withholding payload-derived diagnostics when the request carries a secret. */
  private[codeberg4s] def callSensitive[A](request: CodebergRequest, eligibility: RetryEligibility)(using
      decode: Decode[A]): F[A] =
    call[A](request, eligibility)(using Decode.sensitive(decode))

  /** As [[call]], but for an endpoint that answers `204` or whose body is deliberately ignored.
    *
    * The body is never looked at, so an instance that decorates a `204` with an unexpected payload cannot fail the
    * call. Non-2xx statuses are classified exactly as in [[call]].
    */
  def callUnit(request: CodebergRequest, eligibility: RetryEligibility): F[Unit] =
    unit(request, eligibility, ApiPipeline.Disclosure.Ordinary)

  /** As [[callUnit]], withholding response and transport diagnostics for a secret-bearing request. */
  private[codeberg4s] def callUnitSensitive(request: CodebergRequest, eligibility: RetryEligibility): F[Unit] =
    unit(request, eligibility, ApiPipeline.Disclosure.Withheld)

  /** As [[callUnit]], for an endpoint whose status is the whole answer: a yes/no probe.
    *
    * A 2xx status gives `onSuccess`, and the body is ignored as in [[callUnit]]. A status `answer` is defined at is a
    * successful attempt carrying that value: it gets [[Telemetry.onRequest]] and [[Telemetry.onResponse]], never
    * [[Telemetry.onError]] (per attempt or final), and it is not retried. `answer` is consulted before the 2xx check,
    * so it should cover only non-2xx statuses. Any other status is classified exactly as in [[callUnit]].
    *
    * @param request
    *   the call to make
    * @param eligibility
    *   whether repeating this call is acceptable at all
    * @param onSuccess
    *   the value a 2xx status answers
    * @param answer
    *   the non-2xx statuses that are answers rather than failures, and the value each answers
    */
  private[codeberg4s] def callStatus[A](request: CodebergRequest, eligibility: RetryEligibility, onSuccess: A)(
      answer: PartialFunction[Int, A]
  ): F[A] =
    perform(request, eligibility, config.maxResponseBodyBytes, ApiPipeline.Disclosure.Ordinary, answer.lift)(_ =>
      Right(onSuccess)
    )

  /** As [[call]], but assembles a [[com.worxbend.codeberg4s.paging.Page]] from the response's paging headers.
    *
    * Listing endpoints are `GET`s, so the call is retried under [[RetryEligibility.IdempotentOnly]]. Paging metadata
    * comes from [[Pages.from]]: a readable paging relation when the response carried one, the `x-total-count`
    * arithmetic when it did not, and never a comparison of the number of items returned with the number requested.
    * [[Pages]] states the rule in full.
    *
    * @param request
    *   the listing call, with `page` and `limit` already in its query
    * @param params
    *   the window that was requested; it is kept on the returned page
    */
  def callPage[A](request: CodebergRequest, params: PageParams)(using decode: Decode[Vector[A]]): F[Page[A]] =
    callPaged(request, decode)((response, items) => Pages.from(response, params, items))

  /** As [[callPage]], withholding diagnostics for a secret-bearing request independently of the decoder. */
  private[codeberg4s] def callPageSensitive[A](request: CodebergRequest, params: PageParams)(using
      decode: Decode[Vector[A]]): F[Page[A]] =
    callPage[A](request, params)(using Decode.sensitive(decode))

  /** As [[callPage]], for a listing whose body is an envelope object carrying its own total.
    *
    * The decoder answers a [[ListEnvelope]] rather than a bare `Vector`, and [[Pages.fromEnvelope]] reads the total
    * from `x-total-count` where the instance sent it and from the envelope where it did not. Everything else — retry,
    * telemetry, status mapping, the `CallContext` — is exactly [[callPage]].
    *
    * @param request
    *   the listing call, with its paging parameters already in its query
    * @param params
    *   the window that was requested; it is kept on the returned page
    */
  def callEnvelopePage[A](request: CodebergRequest, params: PageParams)(using
      decode: Decode[ListEnvelope[A]]): F[Page[A]] =
    callPaged(request, decode)((response, envelope) => Pages.fromEnvelope(response, params, envelope))

  /** As [[callEnvelopePage]], withholding diagnostics for a secret-bearing request. */
  private[codeberg4s] def callEnvelopePageSensitive[A](request: CodebergRequest, params: PageParams)(using
      decode: Decode[ListEnvelope[A]]): F[Page[A]] =
    callEnvelopePage[A](request, params)(using Decode.sensitive(decode))

  /** Sends `request` under the archive bound and hands back the whole response, body included, undecoded.
    *
    * This is the call for any endpoint whose successful body is returned raw — archives, Actions artifacts and run
    * logs, raw and media file bytes. Nothing is decoded, so the caller reads [[CodebergResponse.body]] and gets the
    * bytes exactly as they arrived, along with the headers, which is where `content-disposition` carries the server's
    * own file name.
    *
    * The body bound is [[com.worxbend.codeberg4s.CodebergConfig.maxDownloadBodyBytes]] rather than the smaller
    * [[com.worxbend.codeberg4s.CodebergConfig.maxResponseBodyBytes]] every other call reads under, because a CI
    * artifact is legitimately far larger than any JSON document Forgejo will produce. The bound is what this method
    * changes about reading the body; the other differences from [[call]] are that a successful body is returned
    * undecoded and the eligibility is always [[RetryEligibility.IdempotentOnly]].
    *
    * Retry, telemetry, status mapping and `CallContext` behave exactly as they do everywhere else. An error body is
    * still JSON text even on an endpoint whose success body is an archive, so a non-2xx response is parsed the usual
    * way; a successful body is never decoded, which is the whole point.
    *
    * Always [[RetryEligibility.IdempotentOnly]] — every endpoint that answers an archive in this API is a `GET`.
    */
  def callDownload(request: CodebergRequest): F[CodebergResponse] =
    download(request, ApiPipeline.Disclosure.Ordinary)

  /** As [[callDownload]], withholding diagnostics without changing the successful bytes or headers. */
  private[codeberg4s] def callDownloadSensitive(request: CodebergRequest): F[CodebergResponse] =
    download(request, ApiPipeline.Disclosure.Withheld)

  private def callPaged[R, A](request: CodebergRequest, decode: Decode[R])(
      assemble: (CodebergResponse, R) => Page[A]
  ): F[Page[A]] =
    perform(
      request,
      RetryEligibility.IdempotentOnly,
      config.maxResponseBodyBytes,
      ApiPipeline.Disclosure.of(decode),
      ApiPipeline.Unanswered,
    )(response => decoded[R](response.body)(using decode).map(result => assemble(response, result)))

  private def unit(request: CodebergRequest, eligibility: RetryEligibility, disclosure: ApiPipeline.Disclosure)
      : F[Unit] =
    perform(request, eligibility, config.maxResponseBodyBytes, disclosure, ApiPipeline.Unanswered)(_ => Right(()))

  private def download(request: CodebergRequest, disclosure: ApiPipeline.Disclosure): F[CodebergResponse] =
    perform(request, RetryEligibility.IdempotentOnly, config.maxDownloadBodyBytes, disclosure, ApiPipeline.Unanswered)(
      response => Right(response)
    )

  /** Runs one call to completion: retry the attempts, then report and raise whatever the engine gave up with.
    *
    * Every call the library makes comes through here, a download included, which is what stops retry, telemetry, status
    * mapping and `CallContext` from drifting between one kind of call and another. `onSuccess` is the only thing that
    * differs between them: it turns a 2xx response into whatever the caller asked for — a decoded model, a page,
    * `Unit`, or the response itself when the body is an archive nobody should decode. `maxBodyBytes` is the bound this
    * call reads its body under; see [[callDownload]] for why that is a per-call decision. `answered` names the non-2xx
    * statuses that settle the call successfully instead of failing it; see [[callStatus]].
    */
  private def perform[A](
      request: CodebergRequest,
      eligibility: RetryEligibility,
      maxBodyBytes: Long,
      disclosure: ApiPipeline.Disclosure,
      answered: Int => Option[A],
  )(
      onSuccess: CodebergResponse => Either[CallContext => CodebergError, A]
  ): F[A] =
    val plan     = new ApiPipeline.Plan(
      request,
      maxBodyBytes,
      disclosure,
      answered,
      onSuccess,
      this,
    )
    val attempts = engine.runWithOperation(() => plan.operation, request.method, eligibility)(_ => attemptOnce(plan))
    if hasTelemetry then
      exec.attempt(attempts).flatMap:
        case Right(value) => exec.pure(value)
        case Left(error)  => reportFinal(plan, error).flatMap(_ => exec.raise(error))
    else attempts

  private def scrubbedOperation(operation: String): String =
    if diagnostics.hasSecrets then diagnostics.text(operation) else operation

  /** Renders the URI every attempt of this call reports.
    *
    * A retried call re-sends an identical request, so the redacted URI it reports is identical too. Building it here,
    * once per call rather than once per attempt, keeps the string every attempt shares — and therefore every
    * `CallContext` and every telemetry event — exactly what it was, while a five-attempt call encodes its path and
    * query once instead of five times.
    */
  private def redactedUri(request: CodebergRequest): String =
    val builder = JStringBuilder(sanitizedBaseUri.length + 32)
    builder.append(sanitizedBaseUri).discard
    if !diagnostics.hasSecrets then
      Redaction.appendPath(builder, request.path)
      Redaction.appendQuery(builder, request.query)
      builder.toString
    else
      appendScrubbedPath(builder, request.path)
      appendScrubbedQuery(builder, request.query)
      diagnostics.text(builder.toString)

  @tailrec
  private def appendScrubbedPath(builder: JStringBuilder, remaining: List[String]): Unit =
    remaining match
      case Nil             => ()
      case segment :: rest =>
        builder.append('/').discard
        Redaction.appendPercentEncoded(builder, diagnostics.text(segment))
        appendScrubbedPath(builder, rest)

  private def appendScrubbedQuery(builder: JStringBuilder, query: List[(String, String)]): Unit =
    @tailrec def loop(remaining: List[(String, String)], separator: Char): Unit =
      remaining match
        case Nil                   => ()
        case (name, value) :: rest =>
          builder.append(separator).discard
          Redaction.appendPercentEncoded(builder, diagnostics.text(name))
          builder.append('=').discard
          if Redaction.isSensitiveParameter(name) then builder.append(Redaction.Mask).discard
          else Redaction.appendPercentEncoded(builder, diagnostics.text(value))
          loop(rest, '&')

    loop(query, '?')

  private def attemptOnce[A](plan: ApiPipeline.Plan[A]): F[AttemptOutcome[A]] =
    timer.nowMillis.flatMap: started =>
      if hasTelemetry then
        observe(telemetry.onRequest(contextOf(plan, None, 0L))).flatMap(_ => sendAndSettle(plan, started))
      else sendAndSettle(plan, started)

  private def sendAndSettle[A](plan: ApiPipeline.Plan[A], started: Long): F[AttemptOutcome[A]] =
    val uri = if !hasTelemetry && ignoresRedactedUri then "" else plan.uri
    http.send(plan.request, uri, plan.maxBodyBytes).flatMap: sent =>
      if hasTelemetry then
        timer.nowMillis.flatMap: finished =>
          settleObserved(plan, ApiPipeline.elapsedMillis(started, finished), sent)
      else settleSilent(plan, started, sent)

  private def settleObserved[A](
      plan: ApiPipeline.Plan[A],
      elapsedMs: Long,
      sent: Either[TransportFailure, CodebergResponse],
  ): F[AttemptOutcome[A]] =
    sent match
      case Left(failure)   => settleTransportFailure(plan, elapsedMs, failure)
      case Right(response) =>
        val ctx = contextOf(plan, response.rawRequestId, elapsedMs)
        observe(telemetry.onResponse(ctx, response.status)).flatMap: _ =>
          settleObservedResponse(plan, response, ctx)

  private def settleObservedResponse[A](
      plan: ApiPipeline.Plan[A],
      response: CodebergResponse,
      ctx: CallContext,
  ): F[AttemptOutcome[A]] =
    val status = response.status
    plan.answered(status) match
      case Some(value)                             => exec.pure(AttemptOutcome.succeeded(value))
      case None if StatusMapping.isSuccess(status) =>
        plan.onSuccess(response) match
          case Right(value)   => exec.pure(AttemptOutcome.succeeded(value))
          case Left(buildErr) => failedWith(ctx, buildErr(ctx), None)
      case None                                    => settleApiFailure(plan, response, ctx)

  private def settleSilent[A](
      plan: ApiPipeline.Plan[A],
      started: Long,
      sent: Either[TransportFailure, CodebergResponse],
  ): F[AttemptOutcome[A]] =
    sent match
      case Left(failure)   =>
        timer.nowMillis.flatMap: finished =>
          settleTransportFailure(plan, ApiPipeline.elapsedMillis(started, finished), failure)
      case Right(response) =>
        val status = response.status
        plan.answered(status) match
          case Some(value)                             => exec.pure(AttemptOutcome.succeeded(value))
          case None if StatusMapping.isSuccess(status) =>
            plan.onSuccess(response) match
              case Right(value)   => exec.pure(AttemptOutcome.succeeded(value))
              case Left(buildErr) =>
                timer.nowMillis.flatMap: finished =>
                  val ctx = contextOf(plan, response.rawRequestId, ApiPipeline.elapsedMillis(started, finished))
                  failedWith(ctx, buildErr(ctx), None)
          case None                                    =>
            timer.nowMillis.flatMap: finished =>
              val ctx = contextOf(plan, response.rawRequestId, ApiPipeline.elapsedMillis(started, finished))
              settleApiFailure(plan, response, ctx)

  private def settleTransportFailure[A](
      plan: ApiPipeline.Plan[A],
      elapsedMs: Long,
      failure: TransportFailure,
  ): F[AttemptOutcome[A]] =
    val ctx   = contextOf(plan, None, elapsedMs)
    val cause = plan.disclosure match
      case ApiPipeline.Disclosure.Ordinary => diagnostics.cause(failure.cause)
      case ApiPipeline.Disclosure.Withheld => diagnostics.withheldCause(failure.cause)
    failedWith(ctx, CodebergError.Transport(ctx, cause), None)

  private def settleApiFailure[A](
      plan: ApiPipeline.Plan[A],
      response: CodebergResponse,
      ctx: CallContext,
  ): F[AttemptOutcome[A]] =
    val retryAfter = response.retryAfter
    val body       = plan.disclosure match
      case ApiPipeline.Disclosure.Ordinary => parsedErrorBody(response.body)
      case ApiPipeline.Disclosure.Withheld => ApiErrorBody.Empty
    val error      = StatusMapping.toError(ctx, response.status, body, retryAfter)
    failedWith(ctx, error, retryAfter)

  private def failedWith[A](
      ctx: CallContext,
      error: CodebergError,
      retryAfter: Option[FiniteDuration],
  ): F[AttemptOutcome[A]] =
    val outcome = AttemptOutcome(Left(error), retryAfter)
    if hasTelemetry then observe(telemetry.onError(ctx, error)).map(_ => outcome)
    else exec.pure(outcome)

  private def reportFinal(plan: ApiPipeline.Plan[?], error: CodebergError): F[Unit] =
    observe(telemetry.onError(RetryEngine.contextOf(plan.operation, plan.request.method, error), error))

  /** Runs an observation hook, discarding whatever it reports. See the class-level note on telemetry failures. */
  private def observe(effect: F[Unit]): F[Unit] =
    exec.attempt(effect).map(_.discard)

  private def contextOf(plan: ApiPipeline.Plan[?], requestId: Option[String], elapsedMs: Long): CallContext =
    val safeId = plan.disclosure match
      case ApiPipeline.Disclosure.Ordinary =>
        requestId.flatMap(value => diagnostics.prefixHeader(value, CodebergError.MaxSnippetLength))
      case ApiPipeline.Disclosure.Withheld => None
    CallContext(plan.operation, plan.request.method, plan.uri, safeId, elapsedMs)

  // The sensitive decision is made here, inside the pipeline, so Telemetry.onError sees the withheld snippet too.
  private def decoded[A](body: ResponseBody)(using decode: Decode[A]): Either[CallContext => CodebergError, A] =
    decode(body).left.map: failure =>
      if decode.sensitive then
        val snippet = diagnostics.text(ApiPipeline.redactedSnippet(body.size))
        val cause   = diagnostics.text("sensitive response could not be decoded")
        ctx => CodebergError.DecodingFailed(ctx, snippet, JsonPath.Root, cause)
      else
        val renderedPath = failure.path.render
        val safePath     =
          if renderedPath.length <= CodebergError.MaxSnippetLength &&
            diagnostics.text(renderedPath).contentEquals(renderedPath)
          then failure.path
          else JsonPath.Root
        val snippet      = diagnostics.excerpt(body, CodebergError.MaxSnippetLength)
        val cause        = diagnostics.prefix(failure.message, CodebergError.MaxSnippetLength)
        ctx => CodebergError.DecodingFailed(ctx, snippet, safePath, cause)

  /** Reads a non-2xx payload, tolerating both an empty body and an injected parser that fails outright.
    *
    * This is one of the few places that genuinely wants text: the injected parser takes a `String`, an error payload is
    * a few hundred bytes, and it is only ever read on the failure path. Decoding it here rather than at the transport
    * is what keeps the successful path — every listing, every read — free of the copy.
    *
    * Bodies beyond [[ApiPipeline.MaxErrorBodyBytes]] are withheld without decoding or parsing. Handing a clipped body
    * to an injected tolerant parser could disclose a credential prefix at the bound, before exact-value scrubbing can
    * recognise it. The failure carries [[com.worxbend.codeberg4s.ApiErrorBody.Empty]]; the status is never masked.
    */
  private def parsedErrorBody(body: ResponseBody): ApiErrorBody =
    if body.size > ApiPipeline.MaxErrorBodyBytes || body.isBlank then ApiErrorBody.Empty
    else
      val parsed =
        try errorBody(body.text)
        catch case NonFatal(error) if !FailureCauses.mustPropagate(error) => ApiErrorBody.Empty
      ApiErrorBody(
        parsed.message.map(value => diagnostics.prefix(value, CodebergError.MaxSnippetLength)),
        parsed.url.map(value     => diagnostics.prefix(value, CodebergError.MaxSnippetLength)),
        parsed.errors.map(value  => diagnostics.prefix(value, CodebergError.MaxSnippetLength)),
      )

object ApiPipeline:

  /** Elapsed milliseconds between two `Timer.nowMillis` readings, clamped to `[0, Long.MaxValue]` against wall-clock
    * jumps and signed subtraction wraparound.
    */
  private[core] def elapsedMillis(started: Long, finished: Long): Long =
    if finished <= started then 0L
    else
      val diff = finished - started
      if diff < 0L then Long.MaxValue else diff

  /** The largest non-2xx body decoded and handed whole to the error-body parser: 64 KiB.
    *
    * Generous by two orders of magnitude for a Forgejo error object, and small enough that a failed attempt against a
    * misbehaving proxy costs a bounded amount of work however large the payload it answered with. A body beyond the
    * bound parses as [[com.worxbend.codeberg4s.ApiErrorBody.Empty]]; see the pipeline's error-body handling.
    */
  val MaxErrorBodyBytes: Int = 64 * 1024

  /** What a body is reported as when its [[Decode]] declared itself [[Decode.sensitive]].
    *
    * A fixed string, so nothing about the payload survives into it, but not an empty one: a reader still has to be able
    * to tell "the instance answered with a body this library refuses to quote" from "the instance answered with
    * nothing". The size is what remains — enough to distinguish a truncated response from a complete one that did not
    * match the model, and not enough to reconstruct a byte of it.
    *
    * @param bytes
    *   how many bytes the withheld body held, [[ResponseBody.size]] of the response
    */
  def redactedSnippet(bytes: Int): String =
    s"${Redaction.Mask} ($bytes bytes withheld)"

  /** Binary-compatibility forwarder retained for 0.1.1 callers: renders an unredacted excerpt or [[redactedSnippet]]. */
  private[core] def snippetOf(body: ResponseBody, sensitive: Boolean): String =
    if sensitive then redactedSnippet(body.size)
    else body.excerpt(CodebergError.MaxSnippetLength)

  /** The `answered` function of every call that reads no status as an answer; shared so those calls allocate none. */
  private val Unanswered: Int => Option[Nothing] = _ => None

  /** Everything one call's attempts share, built once per call by `perform`.
    *
    * `operation` and `uri` are lazily rendered through diagnostic redaction on first demand, so every attempt,
    * `CallContext` and final telemetry event report the same strings without paying URI or operation rendering on
    * silent successes whose port ignores `redactedUri`.
    */
  private final class Plan[A](
      val request: CodebergRequest,
      val maxBodyBytes: Long,
      val disclosure: Disclosure,
      val answered: Int => Option[A],
      val onSuccess: CodebergResponse => Either[CallContext => CodebergError, A],
      pipeline: ApiPipeline[?],
  ):
    lazy val operation: String = pipeline.scrubbedOperation(request.operation)
    lazy val uri: String       = pipeline.redactedUri(request)

  /** Whether a call's payload-derived diagnostics may be reported or must be withheld. */
  private[core] enum Disclosure:
    case Ordinary
    case Withheld

  private[core] object Disclosure:
    def of(decode: Decode[?]): Disclosure = if decode.sensitive then Withheld else Ordinary
