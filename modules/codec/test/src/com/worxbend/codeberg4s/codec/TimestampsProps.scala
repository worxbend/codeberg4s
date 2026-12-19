package com.worxbend.codeberg4s.codec

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.AnyOperators
import org.scalacheck.Prop.forAll

import scala.util.Try

import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

/** Oracle equivalence and round-trip properties for [[Timestamps]].
  *
  * `Timestamps.fixedLayout` handles the common RFC-3339 shape with integer arithmetic and short-circuits proven-invalid
  * fixed-layout dates, times, and fractions directly to `None` without throwing in `java.time.OffsetDateTime.parse`.
  * These properties prove that both [[Timestamps.parse]] and [[Timestamps.parseGit]] agree with `OffsetDateTime.parse`
  * (modulo their documented sentinel rules) across generated valid, malformed, padded, signed-year, fractional, and
  * offset-with-seconds inputs.
  */
final class TimestampsProps extends PropertyBase:

  private val GoZero: Instant = Instant.parse("0001-01-01T00:00:00Z")

  private val MinFourDigitEpochSecond: Long = Instant.parse("0000-01-01T00:00:00Z").getEpochSecond
  private val MaxFourDigitEpochSecond: Long = Instant.parse("9999-12-31T23:59:59Z").getEpochSecond

  private def viaJdk(value: String): Option[Instant] =
    Try(OffsetDateTime.parse(value.trim).toInstant).toOption
      .filter(_.isAfter(Instant.EPOCH))

  private def viaJdkGit(value: String): Option[Instant] =
    Try(OffsetDateTime.parse(value.trim).toInstant).toOption
      .filterNot(_.equals(GoZero))

  private val paddingGen: Gen[String] =
    Gen.frequency(
      5 -> Gen.const(""),
      1 -> Gen.const(" "),
      1 -> Gen.const("  \t"),
      1 -> Gen.const("\n "),
    )

  private val yearGen: Gen[String] =
    Gen.frequency(
      6 -> Gen.choose(0, 9999).map(y => f"$y%04d"),
      3 -> Gen.oneOf("0000", "0001", "0004", "0100", "0400", "1969", "1970", "2000", "2023", "2024", "2400", "9999"),
      2 -> Gen.oneOf("-0001", "-1234", "+12026", "+0000", "-123", "+2024"),
      1 -> Gen.oneOf("202a", "abcd", "202"),
    )

  private val monthGen: Gen[String] =
    Gen.frequency(
      7 -> Gen.choose(1, 12).map(m => f"$m%02d"),
      2 -> Gen.oneOf("00", "13", "99", "02", "04", "12"),
      1 -> Gen.oneOf("0a", "2"),
    )

  private val dayGen: Gen[String] =
    Gen.frequency(
      6 -> Gen.choose(1, 31).map(d => f"$d%02d"),
      3 -> Gen.oneOf("00", "01", "28", "29", "30", "31", "32"),
      1 -> Gen.oneOf("a1", "1"),
    )

  private val hourGen: Gen[String] =
    Gen.frequency(
      7 -> Gen.choose(0, 23).map(h => f"$h%02d"),
      2 -> Gen.oneOf("00", "23", "24", "99"),
      1 -> Gen.const("a0"),
    )

  private val minuteOrSecondGen: Gen[String] =
    Gen.frequency(
      7 -> Gen.choose(0, 59).map(v => f"$v%02d"),
      2 -> Gen.oneOf("00", "59", "60", "99"),
      1 -> Gen.const("0a"),
    )

  private val fractionGen: Gen[String] =
    Gen.frequency(
      4 -> Gen.const(""),
      5 ->
        Gen
          .choose(1, 9)
          .flatMap(len => Gen.listOfN(len, Gen.choose('0', '9')).map(digits => "." + digits.mkString)),
      2 -> Gen.oneOf(".", ".1234567890", ".0000000000", ".12a"),
    )

  private val offsetGen: Gen[String] =
    Gen.frequency(
      4 -> Gen.const("Z"),
      1 -> Gen.const("z"),
      4 ->
        (for
          sign <- Gen.oneOf("+", "-")
          h    <- Gen.choose(0, 18)
          m    <- Gen.choose(0, 59)
        yield f"$sign$h%02d:$m%02d"),
      2 ->
        (for
          sign <- Gen.oneOf("+", "-")
          h    <- Gen.choose(0, 18)
          m    <- Gen.choose(0, 59)
          s    <- Gen.choose(0, 59)
        yield f"$sign$h%02d:$m%02d:$s%02d"),
      2 -> Gen.oneOf("+00:00", "-00:00", "+18:00", "-18:00", "+18:01", "-18:01", "+24:00", "+05:60", "x05:00", "Zx", ""),
    )

  private val structuredCandidateGen: Gen[String] =
    for
      before   <- paddingGen
      after    <- paddingGen
      year     <- yearGen
      month    <- monthGen
      day      <- dayGen
      sepT     <- Gen.frequency(7 -> Gen.const("T"), 1 -> Gen.const("t"), 1 -> Gen.const(" "))
      hour     <- hourGen
      minute   <- minuteOrSecondGen
      hasSecs  <- Gen.frequency(8 -> Gen.const(true), 2 -> Gen.const(false))
      second   <- minuteOrSecondGen
      fraction <- fractionGen
      offset   <- offsetGen
    yield
      val time = if hasSecs then s"$hour:$minute:$second$fraction" else s"$hour:$minute"
      s"$before$year-$month-$day$sepT$time$offset$after"

  private val validDateTimeWithVariedSuffixGen: Gen[String] =
    for
      before   <- paddingGen
      after    <- paddingGen
      year     <- Gen.frequency(
                    5 -> Gen.choose(0, 9999).map(y => f"$y%04d"),
                    2 -> Gen.oneOf("0000", "0001", "1969", "1970", "2000", "2024", "9999"),
                    1 -> Gen.oneOf("-0001", "-1234", "+12026"),
                  )
      month    <- Gen.choose(1, 12)
      day      <- Gen.choose(1, 28)
      hour     <- Gen.choose(0, 23)
      minute   <- Gen.choose(0, 59)
      second   <- Gen.choose(0, 59)
      sepT     <- Gen.frequency(6 -> Gen.const("T"), 1 -> Gen.const("t"))
      fraction <- fractionGen
      offset   <- offsetGen
    yield f"$before$year-$month%02d-$day%02d$sepT$hour%02d:$minute%02d:$second%02d$fraction$offset$after"

  private val timestampCandidateGen: Gen[String] =
    Gen.frequency(
      5 -> validDateTimeWithVariedSuffixGen,
      4 -> structuredCandidateGen,
      1 -> Gen.oneOf(
        "",
        "   ",
        "0000-00-00T00:00:00Z",
        "0001-01-01T00:00:00Z",
        "0001-01-01T00:00:00.000000001Z",
        "1970-01-01T00:00:00Z",
        "1970-01-01T00:00:00.000000001Z",
        "9999-12-31T23:59:59.999999999-18:00",
        "2024-01-02T03:04:05.Z",
        "2024-01-02T03:04:05.+01:00",
        "not-a-timestamp",
      ),
      1 -> Gen.asciiPrintableStr,
    )

  private val fourDigitInstantGen: Gen[Instant] =
    for
      seconds <- Gen.frequency(
                   5 -> Gen.choose(MinFourDigitEpochSecond, MaxFourDigitEpochSecond),
                   2 -> Gen.choose(1L, MaxFourDigitEpochSecond),
                   1 -> Gen.oneOf(
                     MinFourDigitEpochSecond,
                     GoZero.getEpochSecond - 1L,
                     GoZero.getEpochSecond,
                     GoZero.getEpochSecond + 1L,
                     -1L,
                     0L,
                     1L,
                     MaxFourDigitEpochSecond,
                   ),
                 )
      nanos   <- Gen.frequency(
                   3 -> Gen.const(0),
                   2 -> Gen.choose(1, 999_999_999),
                   1 -> Gen.oneOf(1, 500_000_000, 999_999_999),
                 )
    yield Instant.ofEpochSecond(seconds, nanos.toLong)

  property("Timestamps.parse agrees with OffsetDateTime.parse across valid, malformed, and padded inputs".tag(Property)):
    forAll(timestampCandidateGen)(raw => (Timestamps.parse(raw) ?= viaJdk(raw)).label(s"input: '$raw'"))

  property(
    "Timestamps.parseGit agrees with OffsetDateTime.parse across valid, malformed, and padded inputs".tag(Property)
  ):
    forAll(timestampCandidateGen)(raw => (Timestamps.parseGit(raw) ?= viaJdkGit(raw)).label(s"input: '$raw'"))

  property("Timestamps.render round-trips through parse and parseGit for years 0000-9999".tag(Property)):
    forAll(fourDigitInstantGen) { instant =>
      val rendered  = Timestamps.render(instant)
      val truncated = instant.truncatedTo(ChronoUnit.SECONDS)

      val expectedParse = if truncated.isAfter(Instant.EPOCH) then Some(truncated) else None
      val expectedGit   = if truncated.equals(GoZero) then None else Some(truncated)

      ((Timestamps.parse(rendered) ?= expectedParse) && (Timestamps.parseGit(rendered) ?= expectedGit))
        .label(s"instant=$instant rendered='$rendered'")
    }
