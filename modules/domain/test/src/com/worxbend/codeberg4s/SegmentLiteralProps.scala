package com.worxbend.codeberg4s

import org.scalacheck.Gen
import org.scalacheck.Prop.AnyOperators
import org.scalacheck.Prop.forAllNoShrink

/** The drift guard of `SegmentLiteralSuite`, widened from a fixed corpus to every short string over an edge alphabet.
  *
  * The alphabet holds the characters each spelling of the rule treats specially: `.` and `/` for traversal and empty
  * segments, the whitespace `trim` removes, hard controls, `U+0085` (a control to `Char.isControl` but not to Java's
  * `\p{Cntrl}`), and `U+2028`/`U+2029` (line terminators to Java's `.` and `$`, but not whitespace to `trim`). Only
  * values equal to their own `trim` are kept: padding is where the two rules disagree on purpose.
  */
final class SegmentLiteralProps extends PropertyBase:

  private val Alphabet: Vector[Char] =
    Vector('a', '.', '/', ' ', '\t', '\n', '\u0001', '\u001c', '\u0085', ' ', ' ', '-')

  private val untrimmable: Gen[String] =
    Gen
      .chooseNum(0, 8)
      .flatMap(length => Gen.listOfN(length, Gen.oneOf(Alphabet)))
      .map(_.mkString)
      .suchThat(candidate => candidate.equals(candidate.trim))

  property("the compile-time rule for one segment agrees with PathSegment.from".tag(Property)):
    val plain = scala.compiletime.constValue[SegmentLiteral.Plain]
    forAllNoShrink(untrimmable)(candidate => candidate.matches(plain) ?= PathSegment.from("field", candidate).isRight)

  property("the compile-time rule for several segments agrees with PathSegment.segmented".tag(Property)):
    val segmented = scala.compiletime.constValue[SegmentLiteral.Segmented]
    forAllNoShrink(untrimmable)(candidate =>
      candidate.matches(segmented) ?= PathSegment.segmented("field", candidate).isRight
    )
