package com.worxbend.codeberg4s.codec

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.AnyOperators
import org.scalacheck.Prop.forAll

import scala.annotation.tailrec

/** Oracle equivalence properties for [[FieldIndex]] and [[JsonFields]].
  *
  * [[JsonFields]] splits field lookup and duplicate detection across three internal regimes: unindexed linear scan (`<=
  * MaxComparedFields`), open-addressed hash table, and comparison-ordered merge-sort/binary-search fallback when a hash
  * collision cluster exceeds [[FieldIndex.MaxProbes]]. These properties verify all three regimes agree with a simple
  * reference linear scan on both lookup and earliest duplicate index.
  */
final class FieldIndexProps extends PropertyBase:

  private val CollidingFamily: Vector[String] = (0 until 7).foldLeft(Vector(""))((keys, _) =>
    keys.flatMap(key => Vector(s"${key}Aa", s"${key}BB"))
  )

  private val smallValueGen: Gen[JsonValue] =
    Gen.oneOf(
      Gen.const[JsonValue](JsonValue.Null),
      Gen.choose(-200L, 200L).map(JsonValue.int64),
      Gen.alphaNumStr.map(s => if s.isEmpty then JsonValue.EmptyStr else JsonValue.Str(s)),
      Gen.oneOf(JsonValue.True, JsonValue.False),
    )

  private val normalKeyGen: Gen[String] =
    Gen.frequency(
      4 -> Gen.choose(0, 40).map(n => s"k$n"),
      2 -> PropertyBase.key,
    )

  private def entriesOf(sizeGen: Gen[Int], keyGen: Gen[String]): Gen[Vector[(String, JsonValue)]] =
    for
      size  <- sizeGen
      pairs <- Gen.listOfN(size, keyGen.flatMap(k => smallValueGen.map(v => k -> v)))
    yield pairs.toVector

  private val narrowEntriesGen: Gen[Vector[(String, JsonValue)]] =
    entriesOf(Gen.choose(0, JsonValue.MaxComparedFields), normalKeyGen)

  private val wideEntriesGen: Gen[Vector[(String, JsonValue)]] =
    entriesOf(Gen.choose(JsonValue.MaxComparedFields + 1, 64), normalKeyGen)

  private val collidingFallbackEntriesGen: Gen[Vector[(String, JsonValue)]] =
    for
      distinctCount <- Gen.choose(FieldIndex.MaxProbes + 1, 72)
      extraDups     <- Gen.choose(0, 6)
      baseKeys       = CollidingFamily.take(distinctCount)
      dupKeys       <- Gen.listOfN(extraDups, Gen.oneOf(baseKeys))
      mixedKeys     <- Gen.choose(0, 4).flatMap(n => Gen.listOfN(n, normalKeyGen))
      allKeys        = baseKeys ++ dupKeys ++ mixedKeys
      shuffled      <- Gen.pick(allKeys.size, allKeys).map(_.toVector)
      values        <- Gen.listOfN(shuffled.size, smallValueGen)
    yield shuffled.zip(values)

  private val anyEntriesGen: Gen[Vector[(String, JsonValue)]] =
    Gen.oneOf(narrowEntriesGen, wideEntriesGen, collidingFallbackEntriesGen)

  private def lookupLinear(entries: Vector[(String, JsonValue)], name: String): Int =
    @tailrec def scan(index: Int): Int =
      if index >= entries.size then -1
      else if entries(index)._1.contentEquals(name) then index
      else scan(index + 1)
    scan(0)

  private def firstDuplicateLinear(entries: Vector[(String, JsonValue)]): Int =
    @tailrec def scan(pos: Int, earlier: Int): Int =
      if pos >= entries.size then -1
      else if earlier >= pos then scan(pos + 1, 0)
      else if entries(earlier)._1.contentEquals(entries(pos)._1) then pos
      else scan(pos, earlier + 1)
    scan(1, 0)

  private def valueLinear(entries: Vector[(String, JsonValue)], name: String): Option[JsonValue] =
    val at = lookupLinear(entries, name)
    if at < 0 then None
    else
      entries(at)._2 match
        case JsonValue.Null => None
        case found          => Some(found)

  private def probeKeysFor(entries: Vector[(String, JsonValue)]): Vector[String] =
    val present = entries.map(_._1).distinct
    val absent  = Vector("absent-key", CollidingFamily.last, CollidingFamily(CollidingFamily.size - 2))
    (present ++ absent).distinct

  property(
    "JsonFields.firstDuplicate and FieldIndex.firstDuplicate agree with linear scan across all regimes".tag(Property)
  ):
    forAll(anyEntriesGen) { entries =>
      val expected = firstDuplicateLinear(entries)
      val fields   = JsonFields(entries)
      val built    = FieldIndex.build(entries)

      ((fields.firstDuplicate ?= expected) && (built.firstDuplicate ?= expected))
        .label(s"size=${entries.size} usesFallback=${built.usesFallback}")
    }

  property(
    "JsonFields.value and FieldIndex.lookup agree with linear scan for present and absent keys".tag(Property)
  ):
    forAll(anyEntriesGen) { entries =>
      val fields = JsonFields(entries)
      val built  = FieldIndex.build(entries)
      val probes = probeKeysFor(entries)

      Prop.all(
        probes.map { key =>
          val expectedIdx = lookupLinear(entries, key)
          val expectedVal = valueLinear(entries, key)
          ((built.lookup(entries, key) ?= expectedIdx) && (fields.value(key) ?= expectedVal))
            .label(s"key='$key' size=${entries.size} usesFallback=${built.usesFallback}")
        }*
      )
    }

  property(
    "colliding objects exceeding MaxProbes trigger the comparison fallback and match linear scan".tag(Property)
  ):
    forAll(collidingFallbackEntriesGen) { entries =>
      val built  = FieldIndex.build(entries)
      val fields = JsonFields(entries)
      val probes = probeKeysFor(entries)

      Prop.propBoolean(built.usesFallback).label("expected fallback index for >MaxProbes colliding keys") &&
      (fields.firstDuplicate ?= firstDuplicateLinear(entries)) &&
      (built.firstDuplicate ?= firstDuplicateLinear(entries)) &&
      Prop.all(
        probes.map { key =>
          (built.lookup(entries, key) ?= lookupLinear(entries, key)) &&
          (fields.value(key) ?= valueLinear(entries, key))
        }*
      )
    }
