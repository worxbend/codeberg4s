package com.worxbend.codeberg4s

/** The one copy of the sum over server-supplied int64 counts: it saturates at `Long.MaxValue` on positive overflow
  * instead of wrapping to a negative total.
  */
private[codeberg4s] object SaturatingSum:

  /** Adds up `values`, saturating at `Long.MaxValue` rather than wrapping. `0` for no values. */
  def of(values: IterableOnce[Long]): Long =
    values.iterator.foldLeft(0L)(add)

  private def add(acc: Long, n: Long): Long =
    if n > 0L && acc > Long.MaxValue - n then Long.MaxValue
    else if n < 0L && acc < Long.MinValue - n then Long.MinValue
    else acc + n
