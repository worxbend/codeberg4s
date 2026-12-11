package com.worxbend.codeberg4s.core

import munit.FunSuite

/** Direct port controls: a millisecond-grid engine must not hide inclusive-bound overflow in the source itself. */
final class JitterSourceSuite extends FunSuite:

  test("the production source accepts the inclusive Long.MaxValue bound directly"):
    // The bounds check alone holds for any Long; the upper-half and odd draws show the whole range is reachable.
    // Each of those two fails by chance with probability 2^-64.
    val draws = Vector.fill(64)(JitterSource.Random.upTo(Long.MaxValue))
    assert(draws.forall(_ >= 0L), s"negative draw in: $draws")
    assert(draws.exists(_ > Long.MaxValue / 2L), s"no draw in the upper half: $draws")
    assert(draws.exists(draw => (draw & 1L).equals(1L)), s"no odd draw: $draws")

  test("the production source stays within ordinary and near-maximum inclusive bounds"):
    Vector(1L, 251L, Long.MaxValue / 2L, Long.MaxValue - 1L).foreach: bound =>
      (0 until 64).foreach: _ =>
        val draw = JitterSource.Random.upTo(bound)
        assert(draw >= 0L && draw <= bound)

  test("both built-in sources return zero for non-positive bounds"):
    Vector(JitterSource.Random, JitterSource.Deterministic).foreach: source =>
      Vector(Long.MinValue, -1L, 0L).foreach: bound =>
        assertEquals(source.upTo(bound), 0L)

  test("the deterministic source includes every positive upper endpoint including Long.MaxValue"):
    Vector(1L, 251L, Long.MaxValue / 2L, Long.MaxValue - 1L, Long.MaxValue).foreach: bound =>
      assertEquals(JitterSource.Deterministic.upTo(bound), bound)
