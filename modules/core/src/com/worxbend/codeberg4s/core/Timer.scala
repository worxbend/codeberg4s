package com.worxbend.codeberg4s.core

import scala.concurrent.duration.FiniteDuration

/** Wall clock and delayed continuation, as ports.
  *
  * Time is a dependency, not an ambient capability: a retry engine that called `Thread.sleep` or `System.nanoTime`
  * directly could only be tested by actually sleeping. Every core component that needs either takes a `Timer`, and unit
  * tests substitute a fake that records the requested delays and advances a simulated clock instead of blocking.
  *
  * Implementations must not block the calling thread when `F` is asynchronous.
  *
  * @tparam F
  *   the effect the client runs in
  */
trait Timer[F[_]]:

  /** The current wall-clock time in milliseconds since the epoch.
    *
    * Used to measure the duration recorded in [[com.worxbend.codeberg4s.CallContext]]. It is a wall clock, so it can
    * jump; never derive a monotonic measurement from two readings without allowing for that.
    */
  def nowMillis: F[Long]

  /** Completes after at least `duration` has elapsed. A non-positive duration completes immediately. */
  def sleep(duration: FiniteDuration): F[Unit]

/** Internal extension of [[Timer]] for implementations that can cancel an armed sleep when a race settles early.
  *
  * Kept package-private so the published [[Timer]] trait stays binary-compatible with `0.1.1`.
  */
private[codeberg4s] trait CancelableTimer[F[_]] extends Timer[F]:

  /** Arms a sleep for `duration`, returning both the sleep effect and an idempotent cancellation callback. */
  private[codeberg4s] def sleepCancelable(duration: FiniteDuration): CancelableTimer.Armed[F]

private[codeberg4s] object CancelableTimer:

  /** A scheduled sleep effect paired with an idempotent callback that cancels the underlying timer entry. */
  final case class Armed[F[_]](effect: F[Unit], cancel: () => Unit)

  val NoOpCancel: () => Unit = () => ()
