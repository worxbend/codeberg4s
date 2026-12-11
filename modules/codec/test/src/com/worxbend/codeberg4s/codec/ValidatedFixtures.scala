package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.ValidationError

import munit.Assertions

/** Builds test inputs through the domain's validating constructors.
  *
  * A suite mixes this in rather than declaring its own copy, so every codec suite reports an invalid fixture the same
  * way.
  */
trait ValidatedFixtures:
  self: Assertions =>

  /** Unwraps a validated test input, failing the test with the offending field and reason when the input is invalid. */
  def orFail[A](result: Either[ValidationError, A]): A =
    result match
      case Right(value) => value
      case Left(error)  => fail(s"invalid fixture: ${error.field} ${error.message}")
