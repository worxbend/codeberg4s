package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.ApiErrorBody
import com.worxbend.codeberg4s.CallContext
import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.HttpMethod
import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.TransportCause
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.retry.Jitter
import com.worxbend.codeberg4s.retry.RetryPolicy
import com.worxbend.codeberg4s.syntax.discard

import munit.FunSuite

import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.concurrent.duration.FiniteDuration

final class RetryEngineSuite extends FunSuite:

  private val context: CallContext =
    CallContext("issues.list", HttpMethod.Get, "https://codeberg.org/api/v1/repos/owner/name/issues", None, 12L)

  test("AttemptOutcome is covariant in its success type"):
    val specific: AttemptOutcome[String]      = AttemptOutcome.succeeded("ok")
    val widened: AttemptOutcome[CharSequence] = specific
    assertEquals(widened.result, Right("ok"))

  test("CancelableTimer.NoOpCancel is an idempotent no-op callback"):
    val armed = CancelableTimer.Armed[Exec.Result](Right(()), CancelableTimer.NoOpCancel)
    assertEquals(armed.effect, Right(()))
    assertEquals(armed.cancel(), ())
    assertEquals(CancelableTimer.NoOpCancel(), ())

  test("a call that succeeds first time is attempted once and never sleeps"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic).run("issues.list"): number =>
      attempts.append(number).discard
      Right(Right("ok"))

    assertEquals(result, Right("ok"))
    assertEquals(attempts.toList, List(1))
    assertEquals(timer.sleeps, Vector.empty[FiniteDuration])

  test("a retryable failure is attempted again and the later value is returned"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic).run("issues.list"): number =>
      attempts.append(number).discard
      if number < 2 then Right(Left(apiFailure(503))) else Right(Right("ok"))

    assertEquals(result, Right("ok"))
    assertEquals(attempts.toList, List(1, 2))
    assertEquals(timer.sleeps, Vector(250.millis))

  test("running out of attempts reports RetriesExhausted carrying the last failure"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val last     = apiFailure(503)

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .run("issues.list")(failing(attempts, last))

    assertEquals(result, Left(CodebergError.RetriesExhausted(context, 3, last)))
    assertEquals(attempts.toList, List(1, 2, 3))

  test("a terminal failure after a retryable one is reported unwrapped"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val terminal = apiFailure(404)

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic).run("issues.list"): number =>
      attempts.append(number).discard
      if number < 2 then Right(Left(apiFailure(503))) else Right(Left(terminal))

    assertEquals(result, Left(terminal))
    assertEquals(attempts.toList, List(1, 2))
    assertEquals(timer.sleeps, Vector(250.millis))

  test("the backoff doubles after every failed attempt"):
    val timer = FakeTimer(0L)

    engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .run("issues.list")(failing(ListBuffer.empty[Int], apiFailure(503)))
      .discard

    assertEquals(timer.sleeps, Vector(250.millis, 500.millis))

  test("the backoff never exceeds the policy's ceiling"):
    val timer  = FakeTimer(0L)
    val policy = RetryPolicy(
      maxAttempts       = 5,
      baseDelay         = 1.second,
      maxDelay          = 2.seconds,
      jitter            = Jitter.None,
      respectRetryAfter = false,
    )

    engine(policy, timer, JitterSource.Deterministic)
      .run("issues.list")(failing(ListBuffer.empty[Int], apiFailure(503)))
      .discard

    assertEquals(timer.sleeps, Vector(1.second, 2.seconds, 2.seconds, 2.seconds))

  test("full jitter draws the delay from the injected source"):
    val timer   = FakeTimer(0L)
    val halving = new JitterSource:
      override def upTo(boundInclusive: Long): Long = boundInclusive / 2

    engine(RetryPolicy.Default, timer, halving)
      .run("issues.list")(failing(ListBuffer.empty[Int], apiFailure(503)))
      .discard

    assertEquals(timer.sleeps, Vector(125.millis, 250.millis))

  test("without jitter the computed delay is used exactly"):
    val timer  = FakeTimer(0L)
    val policy = RetryPolicy.Default.copy(jitter = Jitter.None)

    engine(policy, timer, JitterSource.Deterministic)
      .run("issues.list")(failing(ListBuffer.empty[Int], apiFailure(503)))
      .discard

    assertEquals(timer.sleeps, Vector(250.millis, 500.millis))

  test("a failure that repeating cannot fix ends the call at the first attempt"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val last     = apiFailure(404)

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .run("issues.list")(failing(attempts, last))

    assertEquals(result, Left(last))
    assertEquals(attempts.toList, List(1))
    assert(timer.sleeps.isEmpty)

  test("a timeout is worth attempting again"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val last     = CodebergError.Transport(context, TransportCause.Timeout("read timed out"))

    engine(RetryPolicy.Default, timer, JitterSource.Deterministic).run("issues.list")(failing(attempts, last)).discard

    assertEquals(attempts.toList, List(1, 2, 3))

  test("an unclassified transport failure is not attempted again, because it is a programming error"):
    // The adapter classifies every IOException as ConnectionFailed, Timeout or
    // Dns, so what reaches here as Unknown is an IllegalStateException from a
    // shut-down client or an IllegalArgumentException for a request the backend
    // refused: the same request reproduces it, and three backed-off repeats
    // would only delay the report.
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val last     = CodebergError.Transport(context, TransportCause.Unknown("client has been shut down"))

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .run("issues.list")(failing(attempts, last))

    assertEquals(result, Left(last))
    assertEquals(attempts.toList, List(1))
    assert(timer.sleeps.isEmpty)

  test("a lost connection is worth attempting again"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val last     = CodebergError.Transport(context, TransportCause.ConnectionFailed("connection reset"))

    engine(RetryPolicy.Default, timer, JitterSource.Deterministic).run("issues.list")(failing(attempts, last)).discard

    assertEquals(attempts.toList, List(1, 2, 3))

  test("an interrupted call is not attempted again"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val last     = CodebergError.Transport(context, TransportCause.Interrupted("cancelled"))

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .run("issues.list")(failing(attempts, last))

    assertEquals(result, Left(last))
    assertEquals(attempts.toList, List(1))

  test("an oversized response body is not downloaded a second time"):
    // The point of this one is arithmetic, not taxonomy. If ResponseTooLarge were
    // retryable — which it would be if it had been folded into TransportCause.Unknown
    // — the default policy would fetch the oversized body once per attempt, so a
    // bound meant to cap a call at N bytes would let through maxAttempts * N.
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val last     =
      CodebergError.Transport(context, TransportCause.ResponseTooLarge("Stream length limit of 16777216 bytes exceeded"))

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .run("issues.list")(failing(attempts, last))

    assertEquals(result, Left(last))
    assertEquals(attempts.toList, List(1))
    assert(timer.sleeps.isEmpty)

  test("a policy of one attempt reports the failure unwrapped"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val last     = apiFailure(503)

    val result = engine(RetryPolicy.Off, timer, JitterSource.Deterministic).run("issues.list")(failing(attempts, last))

    assertEquals(result, Left(last))
    assertEquals(attempts.toList, List(1))
    assert(timer.sleeps.isEmpty)

  test("eligibility Never stops after the first attempt whatever the failure"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val last     = apiFailure(503)

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .runWith("issues.create", HttpMethod.Post, RetryEligibility.Never)(outcomes(attempts, last))

    assertEquals(result, Left(last))
    assertEquals(attempts.toList, List(1))

  test("eligibility IdempotentOnly never repeats a mutating method"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val last     = apiFailure(503)

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .runWith("issues.create", HttpMethod.Post, RetryEligibility.IdempotentOnly)(outcomes(attempts, last))

    assertEquals(result, Left(last))
    assertEquals(attempts.toList, List(1))

  test("eligibility AlwaysRetry repeats a mutating method the caller vouched for"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val last     = apiFailure(503)

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .runWith("issues.create", HttpMethod.Post, RetryEligibility.AlwaysRetry)(outcomes(attempts, last))

    assertEquals(result, Left(CodebergError.RetriesExhausted(context, 3, last)))
    assertEquals(attempts.toList, List(1, 2, 3))

  test("Retry-After replaces the computed backoff when the policy honours it"):
    val timer     = FakeTimer(0L)
    val attempts  = ListBuffer.empty[Int]
    val throttled = AttemptOutcome[String](Left(apiFailure(429)), Some(2.seconds))

    val attempt: Int => Exec.Result[AttemptOutcome[String]] = number =>
      attempts.append(number).discard
      if number < 2 then Right(throttled) else Right(AttemptOutcome.succeeded("ok"))

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .runWith("issues.list", HttpMethod.Get, RetryEligibility.IdempotentOnly)(attempt)

    assertEquals(result, Right("ok"))
    assertEquals(timer.sleeps, Vector(2.seconds))

  test("a Retry-After beyond the policy's ceiling ends the call at once with the failure unwrapped"):
    // Clamping the hint and retrying early — what this engine once did — burns
    // an attempt and a unit of quota on a repeat the server said it would not
    // accept yet. The failure carries the hint, so the caller can schedule it.
    val timer     = FakeTimer(0L)
    val attempts  = ListBuffer.empty[Int]
    val error     = CodebergError.Api(context, 429, ApiErrorBody.Empty, Some(30.seconds))
    val throttled = AttemptOutcome[String](Left(error), Some(30.seconds))

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .runWith("issues.list", HttpMethod.Get, RetryEligibility.IdempotentOnly): number =>
        attempts.append(number).discard
        Right(throttled)

    assertEquals(result, Left(error))
    assertEquals(attempts.toList, List(1))
    assertEquals(timer.sleeps, Vector.empty[FiniteDuration])

  test("a saturated Retry-After of Int.MaxValue seconds ends the call at once with the failure unwrapped"):
    // What an overflowing delta-seconds header parses to; it must end the call,
    // not fall back to the engine's own short backoff.
    val timer     = FakeTimer(0L)
    val attempts  = ListBuffer.empty[Int]
    val hint      = Int.MaxValue.seconds
    val error     = CodebergError.Api(context, 503, ApiErrorBody.Empty, Some(hint))
    val throttled = AttemptOutcome[String](Left(error), Some(hint))

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .runWith("issues.list", HttpMethod.Get, RetryEligibility.IdempotentOnly): number =>
        attempts.append(number).discard
        Right(throttled)

    assertEquals(result, Left(error))
    assertEquals(attempts.toList, List(1))
    assertEquals(timer.sleeps, Vector.empty[FiniteDuration])

  test("a Retry-After beyond the ceiling on a later attempt is still reported unwrapped, not as exhaustion"):
    // The budget did not run out; the server's hint ended the loop. Wrapping it
    // in RetriesExhausted would claim otherwise.
    val timer     = FakeTimer(0L)
    val attempts  = ListBuffer.empty[Int]
    val error     = CodebergError.Api(context, 429, ApiErrorBody.Empty, Some(1.hour))
    val throttled = AttemptOutcome[String](Left(error), Some(1.hour))

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .runWith("issues.list", HttpMethod.Get, RetryEligibility.IdempotentOnly): number =>
        attempts.append(number).discard
        if number < 2 then Right(AttemptOutcome.failed(apiFailure(503))) else Right(throttled)

    assertEquals(result, Left(error))
    assertEquals(attempts.toList, List(1, 2))
    assertEquals(timer.sleeps, Vector(250.millis))

  test("a Retry-After exactly at the policy's ceiling is waited for in full"):
    val timer     = FakeTimer(0L)
    val throttled = AttemptOutcome[String](Left(apiFailure(429)), Some(RetryPolicy.Default.maxDelay))

    engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .runWith("issues.list", HttpMethod.Get, RetryEligibility.IdempotentOnly)(_ => Right(throttled))
      .discard

    assertEquals(timer.sleeps, Vector(RetryPolicy.Default.maxDelay, RetryPolicy.Default.maxDelay))

  test("a Retry-After beyond the ceiling is ignored, like any hint, when the policy does not honour it"):
    val timer     = FakeTimer(0L)
    val policy    = RetryPolicy.Default.copy(jitter = Jitter.None, respectRetryAfter = false)
    val throttled = AttemptOutcome[String](Left(apiFailure(429)), Some(1.hour))

    engine(policy, timer, JitterSource.Deterministic)
      .runWith("issues.list", HttpMethod.Get, RetryEligibility.IdempotentOnly)(_ => Right(throttled))
      .discard

    assertEquals(timer.sleeps, Vector(250.millis, 500.millis))

  test("Retry-After is ignored when the policy does not honour it"):
    val timer     = FakeTimer(0L)
    val policy    = RetryPolicy.Default.copy(jitter = Jitter.None, respectRetryAfter = false)
    val throttled = AttemptOutcome[String](Left(apiFailure(429)), Some(2.seconds))

    engine(policy, timer, JitterSource.Deterministic)
      .runWith("issues.list", HttpMethod.Get, RetryEligibility.IdempotentOnly)(_ => Right(throttled))
      .discard

    assertEquals(timer.sleeps, Vector(250.millis, 500.millis))

  test("negative baseDelay or maxDelay clamps to zero without overflowing into Long.MinValue"):
    val baseTimer  = FakeTimer(0L)
    val basePolicy = RetryPolicy.Default.copy(maxAttempts = 100, baseDelay = (-1).millis, jitter = Jitter.None)

    engine(basePolicy, baseTimer, JitterSource.Deterministic)
      .runWith("issues.list", HttpMethod.Get, RetryEligibility.IdempotentOnly)(_ =>
        Right(AttemptOutcome[String](Left(apiFailure(503)), None))
      )
      .discard

    assertEquals(baseTimer.sleeps, Vector.fill(99)(0.millis))

    val maxTimer  = FakeTimer(0L)
    val maxPolicy = RetryPolicy.Default.copy(maxAttempts = 100, maxDelay = (-1).millis, jitter = Jitter.None)

    engine(maxPolicy, maxTimer, JitterSource.Deterministic)
      .runWith("issues.list", HttpMethod.Get, RetryEligibility.IdempotentOnly)(_ =>
        Right(AttemptOutcome[String](Left(apiFailure(503)), None))
      )
      .discard

    assertEquals(maxTimer.sleeps, Vector.fill(99)(0.millis))

  test("negative Retry-After clamps to zero"):
    val timer  = FakeTimer(0L)
    val policy = RetryPolicy.Default.copy(maxAttempts = 2, jitter = Jitter.None)

    engine(policy, timer, JitterSource.Deterministic)
      .runWith("issues.list", HttpMethod.Get, RetryEligibility.IdempotentOnly)(_ =>
        Right(AttemptOutcome[String](Left(apiFailure(429)), Some((-5).seconds)))
      )
      .discard

    assertEquals(timer.sleeps, Vector(0.millis))

  test("out-of-range custom JitterSource values are clamped to [0, bound]"):
    val bounds = Vector(100.millis, 750.micros)
    val draws  = Vector(Long.MinValue, -1L, Long.MaxValue)

    bounds.foreach: bound =>
      draws.foreach: rawDraw =>
        val timer    = FakeTimer(0L)
        val policy   = RetryPolicy.Default.copy(maxAttempts = 2, baseDelay = bound, jitter = Jitter.Full)
        val custom   = new JitterSource:
          override def upTo(boundInclusive: Long): Long = rawDraw
        val expected = if rawDraw < 0L then Duration.Zero else bound

        engine(policy, timer, custom)
          .runWith("issues.list", HttpMethod.Get, RetryEligibility.IdempotentOnly)(_ =>
            Right(AttemptOutcome[String](Left(apiFailure(503)), None))
          )
          .discard

        assertEquals(timer.sleeps, Vector(expected), s"bound=$bound rawDraw=$rawDraw")
        assert(timer.sleeps.forall(sleep => sleep >= Duration.Zero && sleep <= bound))

  test("a DNS failure is worth attempting again"):
    val timer    = FakeTimer(0L)
    val attempts = ListBuffer.empty[Int]
    val last     = CodebergError.Transport(context, TransportCause.Dns("host not found"))

    val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .run("issues.list")(failing(attempts, last))

    assertEquals(result, Left(CodebergError.RetriesExhausted(context, 3, last)))
    assertEquals(attempts.toList, List(1, 2, 3))

  test("a TLS, decoding, validation, exhausted, or truncated failure is never attempted again"):
    val nonRetryable = Vector(
      CodebergError.Transport(context, TransportCause.Tls("certificate verify failed")),
      CodebergError.DecodingFailed(context, "{}", JsonPath.Root, "missing field"),
      CodebergError.Validation("owner", "must not be blank"),
      CodebergError.RetriesExhausted(context, 3, apiFailure(503)),
      CodebergError.WalkTruncated(10, PageParams.First),
    )

    nonRetryable.foreach: error =>
      val timer    = FakeTimer(0L)
      val attempts = ListBuffer.empty[Int]

      val result = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
        .run("issues.list")(failing(attempts, error))

      assertEquals(result, Left(error))
      assertEquals(attempts.toList, List(1))
      assert(timer.sleeps.isEmpty)

  test("contextOf preserves contextual errors and synthesizes UnknownUri for context-free errors"):
    val fallback = CallContext("issues.create", HttpMethod.Post, RetryEngine.UnknownUri, None, 0L)

    assertEquals(
      RetryEngine.contextOf("issues.create", HttpMethod.Post, CodebergError.Transport(context, TransportCause.Dns("x"))),
      context,
    )
    assertEquals(RetryEngine.contextOf("issues.create", HttpMethod.Post, apiFailure(503)), context)
    assertEquals(
      RetryEngine.contextOf(
        "issues.create",
        HttpMethod.Post,
        CodebergError.DecodingFailed(context, "{}", JsonPath.Root, "bad"),
      ),
      context,
    )
    assertEquals(
      RetryEngine.contextOf(
        "issues.create",
        HttpMethod.Post,
        CodebergError.RetriesExhausted(context, 2, apiFailure(503)),
      ),
      context,
    )
    assertEquals(
      RetryEngine.contextOf("issues.create", HttpMethod.Post, CodebergError.Validation("title", "blank")),
      fallback,
    )
    assertEquals(
      RetryEngine.contextOf("issues.create", HttpMethod.Post, CodebergError.WalkTruncated(5, PageParams.First)),
      fallback,
    )

  test("runWithOperation evaluates operation thunk only when building RetriesExhausted for context-free errors"):
    val timer        = FakeTimer(0L)
    val count        = java.util.concurrent.atomic.AtomicInteger(0)
    def op(): String =
      count.incrementAndGet().discard
      "issues.list"

    val ok = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .runWithOperation(op, HttpMethod.Get, RetryEligibility.IdempotentOnly)(_ =>
        Right(AttemptOutcome.succeeded("ok"))
      )
    assertEquals(ok, Right("ok"))
    assertEquals(count.get(), 0)

    val singleFail = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .runWithOperation(op, HttpMethod.Get, RetryEligibility.IdempotentOnly)(_ =>
        Right(AttemptOutcome.failed(CodebergError.Validation("owner", "blank")))
      )
    assert(singleFail.isLeft)
    assertEquals(count.get(), 0)

    val exhausted = engine(RetryPolicy.Default, timer, JitterSource.Deterministic)
      .runWithOperation(op, HttpMethod.Get, RetryEligibility.IdempotentOnly)(_ =>
        Right(AttemptOutcome.failed(apiFailure(503)))
      )
    assert(exhausted.isLeft)
    assertEquals(count.get(), 1)

  private def engine(policy: RetryPolicy, timer: FakeTimer, jitter: JitterSource): RetryEngine[Exec.Result] =
    new RetryEngine[Exec.Result](policy, timer)(using Exec.eitherExec)(using jitter)

  /** An attempt that always fails, in the shape [[RetryEngine.run]] wants: the failure travels as a `Left` inside a
    * successful effect.
    */
  private def failing(
      attempts: ListBuffer[Int],
      error: CodebergError,
  ): Int => Exec.Result[Exec.Result[String]] =
    number =>
      attempts.append(number).discard
      Right(Left(error))

  private def outcomes(
      attempts: ListBuffer[Int],
      error: CodebergError,
  ): Int => Exec.Result[AttemptOutcome[String]] =
    number =>
      attempts.append(number).discard
      Right(AttemptOutcome.failed(error))

  private def apiFailure(status: Int): CodebergError =
    CodebergError.Api(context, status, ApiErrorBody.Empty, None)
