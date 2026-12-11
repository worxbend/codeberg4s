package com.worxbend.codeberg4s.it

import java.net.ConnectException

/** Pins how [[Reasons.attempting]] renders a failure: type and message of each link in the cause chain, no stack trace.
  *
  * Needs no Docker and no network; it extends [[IntegrationSuite]] only so it carries the module's tag.
  */
final class ReasonsSuite extends IntegrationSuite:

  test("a failure renders its own and its cause's type and message") {
    val result = Reasons.attempting("x")(throw new RuntimeException("outer", new ConnectException("refused")))
    assertEquals(result, Left("x failed: RuntimeException: outer; caused by ConnectException: refused"))
  }

  test("a failure without a message renders its type and a placeholder, not null") {
    val result = Reasons.attempting("x")(throw new NullPointerException())
    assertEquals(result, Left("x failed: NullPointerException: (no message)"))
  }

  test("a successful action is Right") {
    assertEquals(Reasons.attempting("x")(42), Right(42))
  }
