package com.worxbend.codeberg4s.codec

import scala.annotation.tailrec

/** Shared bounded name index for parser duplicate detection and DTO lookup.
  *
  * Ordinary objects use one open-addressed array. No insertion or lookup probes more than MaxProbes slots. A cluster
  * exceeding that budget switches the whole object to comparison-ordered first positions: a pure O(n log n) merge-sort
  * builds them independent of hashes, then lookup is binary search. Arrays are confined to construction and never
  * exposed or mutated after publication.
  */
private[codec] final class FieldIndex private (
    private val slots: Array[Int],
    private val ordered: Array[Int],
    val firstDuplicate: Int,
    val buildProbes: Long,
    val buildComparisons: Long,
):
  def isIndexed: Boolean = this ne FieldIndex.Unindexed

  def usesFallback: Boolean = ordered.length > 0

  def lookup(entries: Vector[(String, JsonValue)], name: String): Int =
    if usesFallback then binary(entries, name, 0, ordered.length - 1, 0).toInt
    else probe(entries, name, FieldIndex.slotFor(name, slots.length), 0).toInt

  /** Counts real slot visits / string comparisons for deterministic tests, with no process-global counters. */
  def measuredLookup(entries: Vector[(String, JsonValue)], name: String): FieldIndex.Lookup =
    if usesFallback then
      val packed = binary(entries, name, 0, ordered.length - 1, 0)
      FieldIndex.Lookup(packed.toInt, 0, (packed >>> 32).toInt)
    else
      val packed = probe(entries, name, FieldIndex.slotFor(name, slots.length), 0)
      FieldIndex.Lookup(packed.toInt, (packed >>> 32).toInt, 0)

  @tailrec private def probe(
      entries: Vector[(String, JsonValue)],
      name: String,
      slot: Int,
      visited: Int,
  ): Long =
    if visited >= FieldIndex.MaxProbes then FieldIndex.pack(-1, visited)
    else
      val nextVisited = visited + 1
      val taken       = slots(slot) - 1
      if taken < 0 then FieldIndex.pack(-1, nextVisited)
      else if entries(taken)._1.contentEquals(name) then FieldIndex.pack(taken, nextVisited)
      else probe(entries, name, (slot + 1) & (slots.length - 1), nextVisited)

  @tailrec private def binary(
      entries: Vector[(String, JsonValue)],
      name: String,
      low: Int,
      high: Int,
      visited: Int,
  ): Long =
    if low > high then FieldIndex.pack(-1, visited)
    else
      val middle      = low + (high - low) / 2
      val nextVisited = visited + 1
      val comparison  = entries(ordered(middle))._1.compareTo(name)
      if comparison < 0 then binary(entries, name, middle + 1, high, nextVisited)
      else if comparison > 0 then binary(entries, name, low, middle - 1, nextVisited)
      else FieldIndex.pack(ordered(middle), nextVisited)

private[codec] object FieldIndex:
  val MaxProbes: Int = 32

  private[codec] val Unindexed: FieldIndex =
    new FieldIndex(Array.emptyIntArray, Array.emptyIntArray, -1, 0L, 0L)

  final case class Lookup(position: Int, linearProbes: Int, orderedComparisons: Int)

  /** Narrow views keep the allocation-free scan via [[Unindexed]]; wider views build the bounded index. */
  def forEntries(entries: Vector[(String, JsonValue)]): FieldIndex =
    if entries.size <= JsonValue.MaxComparedFields then Unindexed
    else build(entries)

  def build(entries: Vector[(String, JsonValue)]): FieldIndex =
    val slots = new Array[Int](JsonValue.indexSize(math.max(1, entries.size)))

    @tailrec def step(position: Int, slot: Int, visited: Int, duplicate: Int, probes: Long): FieldIndex =
      if position >= entries.size then new FieldIndex(slots, Array.emptyIntArray, duplicate, probes, 0L)
      else if visited >= MaxProbes then comparisonIndex(entries, probes)
      else
        val nextProbes = probes + 1L
        val taken      = slots(slot) - 1
        val nextPos    = position + 1
        if taken < 0 then
          slots(slot) = nextPos
          val nextSlot = if nextPos < entries.size then slotFor(entries(nextPos)._1, slots.length) else 0
          step(nextPos, nextSlot, 0, duplicate, nextProbes)
        else if entries(taken)._1.contentEquals(entries(position)._1) then
          val repeated = if duplicate < 0 then position else duplicate
          val nextSlot = if nextPos < entries.size then slotFor(entries(nextPos)._1, slots.length) else 0
          step(nextPos, nextSlot, 0, repeated, nextProbes)
        else step(position, (slot + 1) & (slots.length - 1), visited + 1, duplicate, nextProbes)

    if entries.isEmpty then new FieldIndex(slots, Array.emptyIntArray, -1, 0L, 0L)
    else step(0, slotFor(entries(0)._1, slots.length), 0, -1, 0L)

  private def pack(position: Int, count: Int): Long = (count.toLong << 32) | (position.toLong & 0xFFFFFFFFL)

  private def comparisonIndex(entries: Vector[(String, JsonValue)], probes: Long): FieldIndex =
    val size   = entries.size
    val sorted = new Array[Int](size)
    val aux    = new Array[Int](size)

    @tailrec def init(index: Int): Unit =
      if index < size then
        sorted(index) = index
        aux(index)    = index
        init(index + 1)

    @tailrec def merge(
        src: Array[Int],
        dst: Array[Int],
        left: Int,
        mid: Int,
        right: Int,
        until: Int,
        out: Int,
        comparisons: Long,
    ): Long =
      if left >= mid then
        System.arraycopy(src, right, dst, out, until - right)
        comparisons
      else if right >= until then
        System.arraycopy(src, left, dst, out, mid - left)
        comparisons
      else
        val leftPos  = src(left)
        val rightPos = src(right)
        val nextCmp  = comparisons + 1L
        if entries(leftPos)._1.compareTo(entries(rightPos)._1) <= 0 then
          dst(out) = leftPos
          merge(src, dst, left + 1, mid, right, until, out + 1, nextCmp)
        else
          dst(out) = rightPos
          merge(src, dst, left, mid, right + 1, until, out + 1, nextCmp)

    def sortRange(from: Int, until: Int, target: Array[Int], scratch: Array[Int]): Long =
      if until - from <= 1 then 0L
      else
        val mid      = from + (until - from) / 2
        val leftCmp  = sortRange(from, mid, scratch, target)
        val rightCmp = sortRange(mid, until, scratch, target)
        merge(scratch, target, from, mid, mid, until, from, leftCmp + rightCmp)

    @tailrec def dedup(
        srcIndex: Int,
        uniqueCount: Int,
        lastPos: Int,
        duplicate: Int,
        comparisons: Long,
    ): FieldIndex =
      if srcIndex >= size then
        val ordered = if duplicate < 0 then aux else java.util.Arrays.copyOf(aux, uniqueCount)
        new FieldIndex(Array.emptyIntArray, ordered, duplicate, probes, comparisons)
      else
        val pos = sorted(srcIndex)
        if entries(lastPos)._1.contentEquals(entries(pos)._1) then
          val nextDup = if duplicate < 0 || pos < duplicate then pos else duplicate
          dedup(srcIndex + 1, uniqueCount, lastPos, nextDup, comparisons + 1L)
        else
          aux(uniqueCount) = pos
          dedup(srcIndex + 1, uniqueCount + 1, pos, duplicate, comparisons + 1L)

    init(0)
    val sortComparisons = sortRange(0, size, sorted, aux)
    aux(0) = sorted(0)
    dedup(1, 1, sorted(0), -1, sortComparisons)

  private def slotFor(name: String, length: Int): Int =
    val hash = name.hashCode
    (hash ^ (hash >>> 16)) & (length - 1)
