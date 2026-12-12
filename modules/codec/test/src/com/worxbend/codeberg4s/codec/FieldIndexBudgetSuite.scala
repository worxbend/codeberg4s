package com.worxbend.codeberg4s.codec

import munit.FunSuite

/** Exercises the actual shared index. Structural work budgets, never elapsed-time assertions. */
final class FieldIndexBudgetSuite extends FunSuite:
  private val family: Vector[String] = (0 until 14).foldLeft(Vector(""))((keys, _) =>
    keys.flatMap(key => Vector(s"${key}Aa", s"${key}BB"))
  )

  private def entries(width: Int): Vector[(String, JsonValue)] =
    family.take(width).zipWithIndex.map((key, index) => key -> JsonValue.Int64(index.toLong))

  test("an exactly budget-sized collision cluster stays on the hashed path"):
    val fields = entries(FieldIndex.MaxProbes)
    val index  = FieldIndex.build(fields)
    assert(!index.usesFallback)
    assertEquals(index.buildComparisons, 0L)
    fields.indices.foreach: position =>
      val read = index.measuredLookup(fields, fields(position)._1)
      assertEquals(read.position, position)
      assert(read.linearProbes <= FieldIndex.MaxProbes)

  test("one key beyond the per-insertion budget deterministically triggers fallback"):
    val fields = entries(FieldIndex.MaxProbes + 1)
    val index  = FieldIndex.build(fields)
    assert(index.usesFallback)
    assert(index.buildProbes <= FieldIndex.MaxProbes.toLong * fields.size)
    assert(index.buildComparisons > 0L)

  Vector(64, 257, 1024, 4096, 8192).foreach: width =>
    test(s"$width colliding fields build and lookup obey structural work budgets"):
      val fields           = entries(width)
      val index            = FieldIndex.build(fields)
      val logarithmicBound = Integer.SIZE - Integer.numberOfLeadingZeros(width)
      assert(index.usesFallback)
      assertEquals(index.firstDuplicate, -1)
      assert(index.buildProbes <= FieldIndex.MaxProbes.toLong * width)
      // Merge-sort + adjacent deduplication: O(n log n) comparisons without TreeMap node allocation.
      assert(index.buildComparisons <= 2L * width * logarithmicBound)
      fields.indices.foreach: position =>
        val read = index.measuredLookup(fields, fields(position)._1)
        assertEquals(read.position, position)
        assertEquals(read.linearProbes, 0)
        assert(read.orderedComparisons <= logarithmicBound)
      val absent           = index.measuredLookup(fields, family.last)
      assertEquals(absent.position, -1)
      assertEquals(absent.linearProbes, 0)
      assert(absent.orderedComparisons <= logarithmicBound)

  Vector(16, 64, 257).foreach: width =>
    test(s"duplicates at width $width retain their original first position on either index path"):
      val fields   = entries(width)
      val repeated = fields :+ (family.head -> JsonValue.Null) :+ (family.last -> JsonValue.Null) :+
        (family.last -> JsonValue.Str("later"))
      val index    = FieldIndex.build(repeated)
      assertEquals(index.firstDuplicate, width)
      assertEquals(index.lookup(repeated, family.head), 0)
      assertEquals(index.lookup(repeated, family.last), width + 1)
      assertEquals(JsonFields(repeated).value(family.last), None)
      assert(Json.parse(Json.render(JsonValue.Obj(repeated))).isLeft)

  test("an absent collision lookup is capped even before a fallback is needed"):
    val fields = entries(FieldIndex.MaxProbes)
    val read   = FieldIndex.build(fields).measuredLookup(fields, family.last)
    assertEquals(read.position, -1)
    assertEquals(read.linearProbes, FieldIndex.MaxProbes)

  test("fallback comparison index reports the earliest duplicate index regardless of sort order"):
    val base     = entries(FieldIndex.MaxProbes + 1)
    val dupA     = base(1)._1
    val dupB     = base(0)._1
    // dupA repeats earlier in the input (at index base.size) even though dupB sorts before dupA or vice versa.
    val withDups = base :+ (dupA -> JsonValue.Str("secondA")) :+ (dupB -> JsonValue.Str("secondB"))
    val index    = FieldIndex.build(withDups)
    assert(index.usesFallback)
    assertEquals(index.firstDuplicate, base.size)
    assertEquals(index.lookup(withDups, dupA), 1)
    assertEquals(index.lookup(withDups, dupB), 0)

  test("JsonValue.Obj caches cachedFields across field lookups and decoder projection"):
    val wide = JsonValue.Obj.from(entries(FieldIndex.MaxProbes + 8))
    assert(wide.cachedFields eq wide.cachedFields)
    assertEquals(wide.field(family.head), Some(JsonValue.Int64(0L)))
    assertEquals(wide.field(family.last), None)

  test("empty FieldIndex handles empty entries without fallback and hits empty slot on lookup"):
    val empty = FieldIndex.build(Vector.empty)
    assert(!empty.usesFallback)
    assertEquals(empty.firstDuplicate, -1)
    assertEquals(empty.buildProbes, 0L)
    assertEquals(empty.buildComparisons, 0L)
    assertEquals(empty.lookup(Vector.empty, "missing"), -1)
    assertEquals(empty.measuredLookup(Vector.empty, "missing"), FieldIndex.Lookup(-1, 1, 0))

  test("production lookup and JsonFields.value return absent for colliding key past MaxProbes"):
    val fields = entries(FieldIndex.MaxProbes)
    val index  = FieldIndex.build(fields)
    assert(!index.usesFallback)
    assertEquals(index.lookup(fields, family.last), -1)
    assertEquals(JsonFields(fields).value(family.last), None)
    assertEquals(JsonFields(fields).value(family.head), Some(JsonValue.Int64(0L)))

  test("measuredLookup stops at an empty slot before MaxProbes when collision chain is shorter"):
    val fields = entries(4)
    val index  = FieldIndex.build(fields)
    assert(!index.usesFallback)
    assertEquals(index.lookup(fields, family.last), -1)
    assertEquals(index.measuredLookup(fields, family.last), FieldIndex.Lookup(-1, 5, 0))
