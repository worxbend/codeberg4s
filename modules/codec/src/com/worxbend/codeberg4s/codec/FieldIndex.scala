package com.worxbend.codeberg4s.codec

import scala.annotation.tailrec
import scala.collection.immutable.TreeMap

/** Shared bounded name index for parser duplicate detection and DTO lookup.
  *
  * Ordinary objects use one open-addressed array. No insertion or lookup probes more than MaxProbes slots. A cluster
  * exceeding that budget switches the whole object to comparison-ordered first positions: an immutable red-black tree
  * builds them in O(n log n), then lookup is binary search, independent of hashes. Arrays are confined to construction
  * and never exposed or mutated after publication.
  */
private[codec] final class FieldIndex private (
    private val slots: Array[Int],
    private val ordered: Array[Int],
    val firstDuplicate: Int,
    val buildProbes: Long,
    val buildComparisons: Long,
):
  def usesFallback: Boolean = ordered.nonEmpty

  def lookup(entries: Vector[(String, JsonValue)], name: String): Int =
    if usesFallback then binary(entries, name, 0, ordered.length - 1)
    else probe(entries, name, FieldIndex.slotFor(name, slots.length), 0)

  /** Counts real slot visits / string comparisons for deterministic tests, with no process-global counters. */
  def measuredLookup(entries: Vector[(String, JsonValue)], name: String): FieldIndex.Lookup =
    if usesFallback then measuredBinary(entries, name, 0, ordered.length - 1, 0)
    else measuredProbe(entries, name, FieldIndex.slotFor(name, slots.length), 0)

  @tailrec private def probe(
      entries: Vector[(String, JsonValue)],
      name: String,
      slot: Int,
      visited: Int,
  ): Int =
    if visited >= FieldIndex.MaxProbes then -1
    else
      val taken = slots(slot) - 1
      if taken < 0 then -1
      else if entries(taken)._1.contentEquals(name) then taken
      else probe(entries, name, (slot + 1) & (slots.length - 1), visited + 1)

  @tailrec private def measuredProbe(
      entries: Vector[(String, JsonValue)],
      name: String,
      slot: Int,
      visited: Int,
  ): FieldIndex.Lookup =
    if visited >= FieldIndex.MaxProbes then FieldIndex.Lookup(-1, visited, 0)
    else
      val nextVisited = visited + 1
      val taken       = slots(slot) - 1
      if taken < 0 then FieldIndex.Lookup(-1, nextVisited, 0)
      else if entries(taken)._1.contentEquals(name) then FieldIndex.Lookup(taken, nextVisited, 0)
      else measuredProbe(entries, name, (slot + 1) & (slots.length - 1), nextVisited)

  @tailrec private def binary(
      entries: Vector[(String, JsonValue)],
      name: String,
      low: Int,
      high: Int,
  ): Int =
    if low > high then -1
    else
      val middle     = low + (high - low) / 2
      val comparison = entries(ordered(middle))._1.compareTo(name)
      if comparison < 0 then binary(entries, name, middle + 1, high)
      else if comparison > 0 then binary(entries, name, low, middle - 1)
      else ordered(middle)

  @tailrec private def measuredBinary(
      entries: Vector[(String, JsonValue)],
      name: String,
      low: Int,
      high: Int,
      visited: Int,
  ): FieldIndex.Lookup =
    if low > high then FieldIndex.Lookup(-1, 0, visited)
    else
      val middle      = low + (high - low) / 2
      val nextVisited = visited + 1
      val comparison  = entries(ordered(middle))._1.compareTo(name)
      if comparison < 0 then measuredBinary(entries, name, middle + 1, high, nextVisited)
      else if comparison > 0 then measuredBinary(entries, name, low, middle - 1, nextVisited)
      else FieldIndex.Lookup(ordered(middle), 0, nextVisited)

private[codec] object FieldIndex:
  val MaxProbes: Int = 32

  final case class Lookup(position: Int, linearProbes: Int, orderedComparisons: Int)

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

  private def comparisonIndex(entries: Vector[(String, JsonValue)], probes: Long): FieldIndex =
    val comparisons                = Array(0L)
    val ordering: Ordering[String] = new Ordering[String]:
      def compare(left: String, right: String): Int =
        comparisons(0) += 1
        left.compareTo(right)

    @tailrec def collect(position: Int, first: TreeMap[String, Int], duplicate: Int): FieldIndex =
      if position >= entries.size then
        new FieldIndex(Array.emptyIntArray, first.valuesIterator.toArray, duplicate, probes, comparisons(0))
      else
        val name = entries(position)._1
        first.get(name) match
          case Some(_) => collect(position + 1, first, if duplicate < 0 then position else duplicate)
          case None    => collect(position + 1, first.updated(name, position), duplicate)

    collect(0, TreeMap.empty[String, Int](using ordering), -1)

  private def slotFor(name: String, length: Int): Int =
    val hash = name.hashCode
    (hash ^ (hash >>> 16)) & (length - 1)
