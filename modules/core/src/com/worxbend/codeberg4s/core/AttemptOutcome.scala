package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.CodebergError

import scala.concurrent.duration.FiniteDuration

/** What one attempt produced, together with anything the server said about when to come back.
  *
  * The backoff hint travels beside the result rather than inside [[com.worxbend.codeberg4s.CodebergError]] because the
  * retry engine needs it uniformly for every attempt outcome, including failures that are not
  * [[com.worxbend.codeberg4s.CodebergError.Api]] and attempts from `RetryEngine.run`, which passes `None`. The same
  * value is also copied onto `CodebergError.Api.retryAfter`, so a caller still sees it after the engine gives up.
  *
  * @param result
  *   the value the attempt produced, or why it failed
  * @param retryAfter
  *   the server's `Retry-After`, when it sent one; see [[CodebergResponse.retryAfter]]
  */
final case class AttemptOutcome[+A](result: Either[CodebergError, A], retryAfter: Option[FiniteDuration])

object AttemptOutcome:

  /** An attempt that produced `value` and no backoff hint. */
  def succeeded[A](value: A): AttemptOutcome[A] = AttemptOutcome(Right(value), None)

  /** An attempt that failed with no backoff hint. */
  def failed[A](error: CodebergError): AttemptOutcome[A] = AttemptOutcome(Left(error), None)
