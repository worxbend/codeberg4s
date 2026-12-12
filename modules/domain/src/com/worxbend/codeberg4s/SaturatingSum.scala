package com.worxbend.codeberg4s

/** The one copy of the sum over server-supplied int64 counts: it saturates at `Long.MaxValue` on positive overflow
  * instead of wrapping to a negative total.
  */
private[codeberg4s] object SaturatingSum:

  /** Adds up `values`, saturating at `Long.MaxValue` / `Long.MinValue` rather than wrapping. `0` for no values. */
  def of(values: IterableOnce[Long]): Long =
    values.iterator.foldLeft(0L)(add)

  /** Adds `value` to `acc` when present, saturating on overflow/underflow. */
  def addOption(acc: Long, value: Option[Long]): Long =
    value.fold(acc)(add(acc, _))

  private def add(acc: Long, n: Long): Long =
    if n > 0L && acc > Long.MaxValue - n then Long.MaxValue
    else if n < 0L && acc < Long.MinValue - n then Long.MinValue
    else acc + n
