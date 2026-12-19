package com.worxbend.codeberg4s.client

import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.CodebergException
import com.worxbend.codeberg4s.ValidationError
import com.worxbend.codeberg4s.core.Exec
import com.worxbend.codeberg4s.syntax.discard

import munit.FunSuite

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Failure
import scala.util.Success
import scala.util.Try

import java.util.concurrent.atomic.AtomicInteger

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
    withOrdinaryCause.initCause(java.io.IOException("ordinary cause")).discard
    val wrappedSafe       = exec.attempt(Future.failed[Int](withOrdinaryCause))
    assertEquals(wrappedSafe.value, Some(Success(Left(Failed))))
    assertEquals(context.queued, 0, "safe CodebergException with ordinary cause must not enqueue an EC task")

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
