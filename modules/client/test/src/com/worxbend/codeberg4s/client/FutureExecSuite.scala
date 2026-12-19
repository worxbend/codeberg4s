package com.worxbend.codeberg4s.client

import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.CodebergException
import com.worxbend.codeberg4s.ValidationError
import com.worxbend.codeberg4s.core.Exec
import com.worxbend.codeberg4s.syntax.discard

import munit.FunSuite

import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.util.{Failure, Success, Try}

import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.{CancellationException, RejectedExecutionException}

/** The `Future` instance of [[com.worxbend.codeberg4s.core.Exec]].
  *
  * Every test runs on a [[QueuedExecutionContext]], so each one is synchronous and deterministic: no `Await`, no
  * timeout, no flake. That matters most for `suspend`, whose contract is about *when* something runs.
  */
final class FutureExecSuite extends FunSuite:

  private val Failed: CodebergError = ValidationError("owner", "must not be blank")

  private val Defect: Throwable = IllegalStateException("a defect is not a CodebergError")

  test("pure lifts a value into the success channel"):
    val context = QueuedExecutionContext()

    assertEquals(settled(execOn(context).pure(1), context), Success(1))

  test("raise fails the future with a CodebergException carrying the error"):
    val context = QueuedExecutionContext()

    assertEquals(settled(execOn(context).raise[Int](Failed), context), Failure(CodebergException(Failed)))

  test("map rewrites a success"):
    val context = QueuedExecutionContext()
    val exec    = execOn(context)

    assertEquals(settled(exec.map(exec.pure(1))(_ + 1), context), Success(2))

  test("flatMap sequences two effects"):
    val context = QueuedExecutionContext()
    val exec    = execOn(context)

    assertEquals(settled(exec.flatMap(exec.pure(1))(value => exec.pure(value + 1)), context), Success(2))

  test("attempt materialises a raised failure as a Left in a successful future"):
    val context = QueuedExecutionContext()
    val exec    = execOn(context)

    assertEquals(settled(exec.attempt(exec.raise[Int](Failed)), context), Success(Left(Failed)))

  test("attempt keeps a success"):
    val context = QueuedExecutionContext()
    val exec    = execOn(context)

    assertEquals(settled(exec.attempt(exec.pure(1)), context), Success(Right(1)))

  test("attempt leaves a defect failing, because a defect is not a CodebergError"):
    val context = QueuedExecutionContext()
    val exec    = execOn(context)

    assertEquals(settled(exec.attempt(Future.failed[Int](Defect)), context), Failure(Defect))

  test("attempt fast-paths already-completed Success and safe CodebergException without queueing tasks"):
    val context = QueuedExecutionContext()
    val exec    = execOn(context)

    val ok = exec.attempt(Future.successful(42))
    assertEquals(ok.value, Some(Success(Right(42))))
    assertEquals(context.queued, 0, "already-completed Success must not enqueue an EC task")

    val raised = exec.attempt(Future.failed[Int](CodebergException(Failed)))
    assertEquals(raised.value, Some(Success(Left(Failed))))
    assertEquals(context.queued, 0, "already-completed safe CodebergException must not enqueue an EC task")

    val withOrdinaryCause = CodebergException(Failed)
    withOrdinaryCause.initCause(IOException("ordinary cause")).discard
    val wrappedSafe       = exec.attempt(Future.failed[Int](withOrdinaryCause))
    assertEquals(wrappedSafe.value, Some(Success(Left(Failed))))
    assertEquals(context.queued, 0, "safe CodebergException with ordinary cause must not enqueue an EC task")

  test("attempt fast-paths already-failed defects, lifecycle errors, and unsafe wrappers on a rejecting EC"):
    val dispatches  = AtomicInteger(0)
    val rejectingEc = new ExecutionContext:
      override def execute(runnable: Runnable): Unit     =
        dispatches.incrementAndGet().discard
        throw RejectedExecutionException("rejecting EC must not be called for completed futures")
      override def reportFailure(cause: Throwable): Unit = cause.discard
    val exec        = FutureExec(using rejectingEc)

    val lifecycle = CancellationException("timer closed")
    val fatal     = LinkageError("synthetic fatal")
    val interrupt = InterruptedException("synthetic interrupt")

    Vector[Throwable](Defect, lifecycle, fatal, interrupt).foreach: error =>
      val failed   = Future.failed[Int](error)
      val expected = failed.value match
        case Some(Failure(original)) => original
        case other                   => fail(s"expected already-failed Future fixture, got $other")
      val out      = exec.attempt(failed)
      out.value match
        case Some(Failure(delivered)) =>
          assert(delivered.eq(expected), s"exact Throwable identity changed for ${error.getClass.getSimpleName}")
        case other                    =>
          fail(s"expected immediate failure for ${error.getClass.getSimpleName}, got $other")

    Vector[() => Throwable](
      () => LinkageError("synthetic nested fatal"),
      () => InterruptedException("synthetic nested interrupt"),
    ).foreach: mkUnsafe =>
      val reads        = AtomicInteger(0)
      val countingNode = new IOException("counting wrapper", mkUnsafe()):
        override def getCause: Throwable =
          reads.incrementAndGet().discard
          super.getCause
      val primary      = CodebergException(Failed)
      primary.initCause(countingNode).discard

      val out = exec.attempt(Future.failed[Int](primary))
      out.value match
        case Some(Failure(delivered)) =>
          assert(delivered.eq(primary), "unsafe CodebergException did not preserve exact Throwable identity")
        case other                    =>
          fail(s"unsafe CodebergException did not stay failed: $other")
      assertEquals(reads.get(), 1, "unsafe CodebergException cause graph must be traversed only once")

    assertEquals(dispatches.get(), 0, "already-failed futures must trigger zero EC dispatches")

  test("attempt handles pending Promise futures completing asynchronously across all outcomes"):
    val context = QueuedExecutionContext()
    val exec    = execOn(context)

    val okPromise = Promise[Int]()
    val okFuture  = exec.attempt(okPromise.future)
    assertEquals(okFuture.value, None)
    assertEquals(context.queued, 0)
    okPromise.success(99)
    assertEquals(okFuture.value, None)
    assert(context.queued > 0, "pending Promise completion must schedule transform on EC")
    assertEquals(settled(okFuture, context), Success(Right(99)))

    val safePromise = Promise[Int]()
    val safeFuture  = exec.attempt(safePromise.future)
    assertEquals(safeFuture.value, None)
    safePromise.failure(CodebergException(Failed))
    assertEquals(safeFuture.value, None)
    assertEquals(settled(safeFuture, context), Success(Left(Failed)))

    val defectPromise = Promise[Int]()
    val defectFuture  = exec.attempt(defectPromise.future)
    assertEquals(defectFuture.value, None)
    defectPromise.failure(Defect)
    assertEquals(defectFuture.value, None)
    settled(defectFuture, context) match
      case Failure(delivered) => assert(delivered.eq(Defect), "raw defect identity changed across async Promise")
      case other              => fail(s"expected raw defect failure, got $other")

    for
      (label, mkUnsafe) <- List[(String, () => Throwable)](
                             ("fatal", ()     => LinkageError("synthetic async fatal")),
                             ("interrupt", () => InterruptedException("synthetic async interrupt")),
                           )
      suppressed        <- List(false, true)
    do
      val primary = CodebergException(Failed)
      val unsafe  = mkUnsafe()
      if suppressed then primary.addSuppressed(unsafe)
      else primary.initCause(unsafe).discard
      val promise = Promise[Int]()
      val result  = exec.attempt(promise.future)
      assertEquals(result.value, None, s"$label (${if suppressed then "suppressed" else "cause"}) must start pending")
      promise.failure(primary)
      assertEquals(result.value, None, s"$label completion must wait for EC drain")
      settled(result, context) match
        case Failure(delivered) =>
          assert(delivered.eq(primary), s"async poisoned CodebergException ($label) lost Throwable identity")
        case other              =>
          fail(s"async poisoned CodebergException ($label) was not kept failed: $other")

  test("suspend does not evaluate its thunk before the effect it belongs to runs"):
    val context = QueuedExecutionContext()
    val calls   = AtomicInteger(0)

    val effect = execOn(context).suspend(() => counting(calls))

    assertEquals(calls.get(), 0, "suspend evaluated its thunk eagerly; a retry would re-use one running request")
    assertEquals(settled(effect, context), Success(1))

  test("suspend evaluates its thunk once per effect, which is what makes a retry a second request"):
    val context = QueuedExecutionContext()
    val calls   = AtomicInteger(0)
    val exec    = execOn(context)

    val first  = exec.suspend(() => counting(calls))
    val second = exec.suspend(() => counting(calls))

    assertEquals(settled(first, context), Success(1))
    assertEquals(settled(second, context), Success(2))

  test("FutureExec.given resolves Exec[Future] from an ExecutionContext"):
    import FutureExec.given

    val context            = QueuedExecutionContext()
    given ExecutionContext = context
    val exec               = summon[Exec[Future]]
    val calls              = AtomicInteger(0)
    val deferred           = exec.suspend(() => counting(calls))

    assertEquals(calls.get(), 0)
    assertEquals(settled(exec.pure(7), context), Success(7))
    assertEquals(settled(exec.map(exec.pure(7))(_ + 1), context), Success(8))
    assertEquals(settled(exec.flatMap(exec.pure(7))(v => exec.pure(v + 2)), context), Success(9))
    assertEquals(settled(deferred, context), Success(1))
    assertEquals(settled(exec.attempt(exec.raise[Int](Failed)), context), Success(Left(Failed)))

  /** What `attempt` must deliver for `primary` once `attached` hangs off it: the `Left` for an ordinary attachment, the
    * same failed primary for a fatal or interrupt one.
    */
  private enum Expected:
    case Materialised, KeepsFailure

  for
    (label, attached, expected) <- List[(String, () => Throwable, Expected)](
                                     (
                                       "an ordinary",
                                       ()                => java.io.IOException("connection reset"),
                                       Expected.Materialised
                                     ),
                                     (
                                       "a fatal",
                                       ()                =>
                                         LinkageError("synthetic only; fatal state is not an ordinary library failure"),
                                       Expected.KeepsFailure
                                     ),
                                     ("an interrupt", () => InterruptedException("cancelled"), Expected.KeepsFailure)
                                   )
    suppressed                  <- List(false, true)
  do
    test(s"attempt with $label ${if suppressed then "suppressed" else "cause"} on a library exception wrapper"):
      val context = QueuedExecutionContext()
      val primary = CodebergException(Failed)
      val unsafe  = attached()
      if suppressed then primary.addSuppressed(unsafe)
      else
        val linked = primary.initCause(unsafe)
        assert(linked.eq(primary))
      (expected, settled(execOn(context).attempt(Future.failed[Int](primary)), context)) match
        case (Expected.Materialised, outcome)         => assertEquals(outcome, Success(Left(Failed)))
        case (Expected.KeepsFailure, Failure(thrown)) =>
          assert(thrown.eq(primary), "materialization changed or hid the unsafe wrapper")
        case (Expected.KeepsFailure, other)           =>
          fail(s"an unsafe wrapper was converted into an ordinary Left: $other")

  // --- fixtures -------------------------------------------------------------

  private def execOn(context: QueuedExecutionContext): Exec[Future] =
    FutureExec(using context)

  /** A thunk that reports how many times it has been called, as the value it produces. */
  private def counting(calls: AtomicInteger): Future[Int] =
    Future.successful(calls.incrementAndGet())

  /** Drains `context` and reads the outcome the effect settled on. */
  private def settled[A](effect: Future[A], context: QueuedExecutionContext): Try[A] =
    context.runAll()
    effect.value match
      case Some(outcome) => outcome
      case None          => fail("the effect never completed, even after every queued task had run")
