package com.worxbend.codeberg4s.codec

import munit.FunSuite

import scala.util.Try

import java.time.Instant
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit

final class TimestampsSuite extends FunSuite:

  test("an RFC-3339 timestamp with an offset parses to the instant it names"):
    assertEquals(Timestamps.parse("2022-11-26T18:56:24+01:00"), Some(Instant.parse("2022-11-26T17:56:24Z")))

  test("a Z-suffixed timestamp parses"):
    assertEquals(Timestamps.parse("2026-08-01T22:12:04Z"), Some(Instant.parse("2026-08-01T22:12:04Z")))

  test("a negative offset is subtracted, even when that moves the date"):
    assertEquals(Timestamps.parse("2026-08-01T22:12:04-05:00"), Some(Instant.parse("2026-08-02T03:12:04Z")))

  test("fractional seconds survive, and the offset still applies"):
    assertEquals(Timestamps.parse("2022-11-26T18:56:24.123+01:00"), Some(Instant.parse("2022-11-26T17:56:24.123Z")))
    assertEquals(Timestamps.parse("2026-08-01T22:12:04.1Z"), Some(Instant.parse("2026-08-01T22:12:04.100Z")))
    assertEquals(
      Timestamps.parse("2026-08-01T22:12:04.123456789Z"),
      Some(Instant.parse("2026-08-01T22:12:04.123456789Z")),
    )

  test("the Go zero-time sentinel is absence, not a year-1 timestamp"):
    assertEquals(Timestamps.parse("0001-01-01T00:00:00Z"), None)

  test("the Unix-epoch sentinel Forgejo sends for archived_at is absence"):
    assertEquals(Timestamps.parse("1970-01-01T01:00:00+01:00"), None)
    assertEquals(Timestamps.parse("1970-01-01T00:00:00Z"), None)

  test("a blank or malformed value is absence, never an exception"):
    assertEquals(Timestamps.parse(""), None)
    assertEquals(Timestamps.parse("   "), None)
    assertEquals(Timestamps.parse("notadate"), None)
    assertEquals(Timestamps.parse("2022-11-26"), None)

  test("a timestamp with no offset at all is absence"):
    assertEquals(Timestamps.parse("2026-08-01T22:12:04"), None)
    assertEquals(Timestamps.parse("2026-08-01T22:12:04.123"), None)

  test("anything trailing the offset makes the whole value absence"):
    assertEquals(Timestamps.parse("2026-08-01T22:12:04Zx"), None)
    assertEquals(Timestamps.parse("2026-08-01T22:12:04+02:00x"), None)
    assertEquals(Timestamps.parse("2026-08-01T22:12:04Z 2026-08-01T22:12:04Z"), None)

  test("a value that is not a real point on the calendar is absence"):
    assertEquals(Timestamps.parse("2024-02-29T00:00:00Z"), Some(Instant.parse("2024-02-29T00:00:00Z")))
    assertEquals(Timestamps.parse("2023-02-29T00:00:00Z"), None)
    assertEquals(Timestamps.parse("2026-04-31T00:00:00Z"), None)
    assertEquals(Timestamps.parse("2026-13-01T00:00:00Z"), None)
    assertEquals(Timestamps.parse("2026-00-01T00:00:00Z"), None)
    assertEquals(Timestamps.parse("2026-08-00T00:00:00Z"), None)
    assertEquals(Timestamps.parse("2026-08-01T24:00:00Z"), None)
    assertEquals(Timestamps.parse("2026-08-01T22:60:04Z"), None)
    assertEquals(Timestamps.parse("2026-08-01T22:12:60Z"), None)
    assertEquals(Timestamps.parse("2026-08-01T22:12:04+24:00"), None)

  test("single-digit calendar fields are not padded for us"):
    assertEquals(Timestamps.parse("2026-8-01T22:12:04Z"), None)
    assertEquals(Timestamps.parse("2026-08-1T22:12:04Z"), None)

  test("surrounding whitespace is tolerated"):
    assertEquals(Timestamps.parse("  2022-11-26T18:56:24+01:00  "), Some(Instant.parse("2022-11-26T17:56:24Z")))

  /** RFC-3339 spellings Forgejo does not send, but which the library accepts today.
    *
    * They are pinned so that a faster parser tuned to Forgejo's exact layout cannot silently narrow what the library
    * understands: whatever shape a caller was already feeding it has to keep working.
    */
  test("RFC-3339 spellings outside Forgejo's own layout still parse"):
    assertEquals(Timestamps.parse("2026-08-01t22:12:04z"), Some(Instant.parse("2026-08-01T22:12:04Z")))
    assertEquals(Timestamps.parse("2022-11-26T18:56+01:00"), Some(Instant.parse("2022-11-26T17:56:00Z")))
    assertEquals(Timestamps.parse("2026-08-01T22:12:04+01:00:30"), Some(Instant.parse("2026-08-01T21:11:34Z")))
    assertEquals(Timestamps.parse("2026-08-01T22:12:04-00:00"), Some(Instant.parse("2026-08-01T22:12:04Z")))
    assertEquals(
      Timestamps.parse("+12026-08-01T22:12:04Z"),
      Some(OffsetDateTime.parse("+12026-08-01T22:12:04Z").toInstant),
    )

  test(
    "parseInstant pre-filter boundaries accept 17-char and signed-year inputs and reject 16-char or non-date prefixes"
  ):
    val shortestValid = "2026-08-01T12:34Z"
    assertEquals(shortestValid.length, 17)
    assertEquals(Timestamps.parse(shortestValid), Some(Instant.parse("2026-08-01T12:34:00Z")))
    assertEquals(Timestamps.parseGit(shortestValid), Some(Instant.parse("2026-08-01T12:34:00Z")))

    val sixteenChars = Seq("2026-08-01T12:34", "2026-08-01T12:3Z")
    sixteenChars.foreach: value =>
      assertEquals(value.length, 16)
      assertEquals(Timestamps.parse(value), None, value)
      assertEquals(Timestamps.parseGit(value), None, value)
      assertEquals(viaJdk(value), None, value)

    val positiveYear = "+12026-08-01T22:12:04Z"
    assertEquals(Timestamps.parse(positiveYear), viaJdk(positiveYear))
    assertEquals(Timestamps.parseGit(positiveYear), viaJdkGit(positiveYear))

    val negativeYear = "-0001-01-01T00:00:00Z"
    assertEquals(Timestamps.parse(negativeYear), None)
    assertEquals(Timestamps.parseGit(negativeYear), Some(OffsetDateTime.parse(negativeYear).toInstant))

    Seq("x2026-08-01T12:34Z", "not-a-valid-timestamp-at-all").foreach: value =>
      assertEquals(Timestamps.parse(value), None, value)
      assertEquals(Timestamps.parseGit(value), None, value)
      assertEquals(viaJdk(value), None, value)

  test("parseOptional threads absence through"):
    assertEquals(Timestamps.parseOptional(None), None)
    assertEquals(Timestamps.parseOptional(Some("0001-01-01T00:00:00Z")), None)
    assertEquals(Timestamps.parseOptional(Some("2026-08-01T22:12:04Z")), Some(Instant.parse("2026-08-01T22:12:04Z")))

  /** What [[Timestamps.parse]] has to mean, spelled out with the JDK doing the work.
    *
    * The sweep below compares every generated value against this, so an implementation that hand-rolls the arithmetic —
    * days since the epoch, leap years, offset subtraction — is checked against `java.time` rather than against a
    * handful of examples someone remembered to write down.
    */
  private def viaJdk(value: String): Option[Instant] =
    Try(OffsetDateTime.parse(value.trim).toInstant).toOption
      .filter(_.isAfter(Instant.EPOCH))

  test("the parser agrees with the JDK across a sweep of dates, times and offsets"):
    val dates =
      for
        year  <- Seq(1969, 1970, 1971, 1999, 2000, 2001, 2023, 2024, 2026, 2100, 2400)
        month <- 1 to 12
        day   <- Seq(1, 15, 28, 29, 30, 31)
      yield f"$year%04d-$month%02d-$day%02d"

    for value <- sweep(dates) do assertEquals(Timestamps.parse(value), viaJdk(value), value)

  private val times   = Seq("00:00:00", "12:34:56", "23:59:59", "22:12:04.123", "06:07:08.000000001")
  private val offsets =
    Seq("Z", "+00:00", "-00:00", "+01:00", "-05:00", "+05:30", "-09:30", "+14:00", "-12:00", "+18:00")

  /** Every date in `dates` combined with every sweep time and offset. */
  private def sweep(dates: Seq[String]): Seq[String] =
    for
      date   <- dates
      time   <- times
      offset <- offsets
    yield s"${date}T$time$offset"

  /** What [[Timestamps.parseGit]] has to mean: the JDK's instant, minus only the exact Go zero instant. */
  private def viaJdkGit(value: String): Option[Instant] =
    Try(OffsetDateTime.parse(value.trim).toInstant).toOption
      .filterNot(_.equals(Instant.parse("0001-01-01T00:00:00Z")))

  /** [[viaJdk]] drops everything up to the epoch, so this sweep is where the day arithmetic meets `java.time` before
    * 1970: the year-0000 January/February branch and the century leap rules.
    */
  test("the Git parser agrees with the JDK before the epoch too"):
    val generated =
      for
        year  <- Seq(0, 1, 4, 100, 400, 1600, 1700, 1800, 1900, 1960, 1969, 1970, 2000)
        month <- 1 to 12
        day   <- Seq(1, 15, 28, 29, 30, 31)
      yield f"$year%04d-$month%02d-$day%02d"
    val dates     = generated ++ Seq("0000-01-01", "0000-02-29", "0000-03-01")

    for value <- sweep(dates) do assertEquals(Timestamps.parseGit(value), viaJdkGit(value), value)

  test("render truncates to whole seconds rather than rounding up"):
    assertEquals(Timestamps.render(Instant.parse("2026-08-01T18:14:16.999999999Z")), "2026-08-01T18:14:16Z")

  test("render leaves a whole-second instant unchanged"):
    assertEquals(Timestamps.render(Instant.parse("2026-08-01T18:14:16Z")), "2026-08-01T18:14:16Z")

  test("render always writes the Z offset, whatever offset the instant came from"):
    val fromOffset = OffsetDateTime.parse("2026-08-01T20:14:16+02:00").toInstant
    assertEquals(Timestamps.render(fromOffset), "2026-08-01T18:14:16Z")

  /** Go's `time.RFC3339` layout takes a four-digit year; past 9999 `render` writes a wider, signed year Forgejo
    * rejects.
    */
  test("render writes a four-digit year up to 9999 and a signed wider year beyond it"):
    assertEquals(Timestamps.render(Instant.parse("9999-12-31T23:59:59Z")), "9999-12-31T23:59:59Z")
    assertEquals(Timestamps.render(Instant.MAX), "+1000000000-12-31T23:59:59Z")

  /** Near-misses that reach each guard of the fixed-layout fast path: offset minutes past 59, a non-digit offset hour,
    * a non-sign offset prefix, an empty fraction, a ten-digit fraction, and the nine-digit fraction that is accepted.
    */
  test("the fast-path guards agree with the JDK on malformed offsets and fractions"):
    Seq(
      "0000-00-00T00:00:00Z",
      "9999-12-31T23:59:59.999999999-18:00",
      "202a-01-01T00:00:00Z",
      "2024-0a-01T00:00:00Z",
      "2024-01-0aT00:00:00Z",
      "2024-01-01Ta0:00:00Z",
      "2024-01-01T00:a0:00Z",
      "2024-01-01T00:00:a0Z",
      "2024-01-02T03:04:05+05:60",
      "2024-01-02T03:04:05+0a:00",
      "2024-01-02T03:04:05x05:00",
      "2024-01-02T03:04:05.Z",
      "2024-01-02T03:04:05.1234567890Z",
      "2024-01-02T03:04:05.123456789Z",
    ).foreach: value =>
      assertEquals(Timestamps.parse(value), viaJdk(value), value)
      assertEquals(Timestamps.parseGit(value), viaJdkGit(value), value)

  test("parse reads back what render writes, at second precision"):
    Seq(
      "2001-09-09T01:46:40.000000001Z",
      "2022-11-26T17:56:24.123456789Z",
      "2026-08-01T18:14:16.5Z",
      "2038-01-19T03:14:07.987654321Z",
      "2400-02-29T23:59:59.000999Z",
    ).map(Instant.parse).foreach: instant =>
      assertEquals(Timestamps.parse(Timestamps.render(instant)), Some(instant.truncatedTo(ChronoUnit.SECONDS)))

  test("nanosecond boundaries around Instant.EPOCH and GoZero behave identically on fast and fallback paths"):
    val beforeEpoch  = Instant.parse("1969-12-31T23:59:59.999999999Z")
    val afterEpoch   = Instant.parse("1970-01-01T00:00:00.000000001Z")
    val beforeGoZero = Instant.parse("0000-12-31T23:59:59.999999999Z")
    val afterGoZero  = Instant.parse("0001-01-01T00:00:00.000000001Z")

    // Instant.EPOCH boundaries (fast path and lowercase-t/z fallback path)
    assertEquals(Timestamps.parse("1969-12-31T23:59:59.999999999Z"), None)
    assertEquals(Timestamps.parse("1969-12-31t23:59:59.999999999z"), None)
    assertEquals(Timestamps.parseGit("1969-12-31T23:59:59.999999999Z"), Some(beforeEpoch))
    assertEquals(Timestamps.parseGit("1969-12-31t23:59:59.999999999z"), Some(beforeEpoch))

    assertEquals(Timestamps.parse("1970-01-01T00:00:00.000000000Z"), None)
    assertEquals(Timestamps.parse("1970-01-01t00:00:00z"), None)
    assertEquals(Timestamps.parse("1970-01-01T00:00Z"), None)
    assertEquals(Timestamps.parseGit("1970-01-01T00:00:00.000000000Z"), Some(Instant.EPOCH))
    assertEquals(Timestamps.parseGit("1970-01-01t00:00:00z"), Some(Instant.EPOCH))

    assertEquals(Timestamps.parse("1970-01-01T00:00:00.000000001Z"), Some(afterEpoch))
    assertEquals(Timestamps.parse("1970-01-01T01:00:00.000000001+01:00"), Some(afterEpoch))
    assertEquals(Timestamps.parse("1970-01-01t00:00:00.000000001z"), Some(afterEpoch))
    assertEquals(Timestamps.parseGit("1970-01-01T00:00:00.000000001Z"), Some(afterEpoch))

    // GoZero boundaries (fast path and lowercase-t/z fallback path)
    assertEquals(Timestamps.parse("0000-12-31T23:59:59.999999999Z"), None)
    assertEquals(Timestamps.parseGit("0000-12-31T23:59:59.999999999Z"), Some(beforeGoZero))
    assertEquals(Timestamps.parseGit("0000-12-31t23:59:59.999999999z"), Some(beforeGoZero))

    assertEquals(Timestamps.parse("0001-01-01T00:00:00.000000000Z"), None)
    assertEquals(Timestamps.parseGit("0001-01-01T00:00:00.000000000Z"), None)
    assertEquals(Timestamps.parseGit("0001-01-01T01:00:00+01:00"), None)
    assertEquals(Timestamps.parseGit("0001-01-01t00:00:00z"), None)
    assertEquals(Timestamps.parseGit("0001-01-01T00:00Z"), None)

    assertEquals(Timestamps.parse("0001-01-01T00:00:00.000000001Z"), None)
    assertEquals(Timestamps.parseGit("0001-01-01T00:00:00.000000001Z"), Some(afterGoZero))
    assertEquals(Timestamps.parseGit("0001-01-01T01:00:00.000000001+01:00"), Some(afterGoZero))
    assertEquals(Timestamps.parseGit("0001-01-01t00:00:00.000000001z"), Some(afterGoZero))

  test("lowercase z and provably invalid offsets agree with the JDK on the fixed-layout fast path"):
    val samples = Seq(
      "2026-08-01T22:12:04z",
      "2026-08-01T22:12:04.123z",
      "2026-08-01T22:12:04.123456789z",
      "1970-01-01T00:00:00z",
      "1970-01-01T00:00:00.000000001z",
      "0001-01-01T00:00:00z",
      "0001-01-01T00:00:00.000000001z",
      "2024-01-02T03:04:05.1",
      "2024-01-02T03:04:05.123",
      "2024-01-02T03:04:05x",
      "2024-01-02T03:04:05.123x",
      "2024-01-02T03:04:05+",
      "2024-01-02T03:04:05+18:00",
      "2024-01-02T03:04:05-18:00",
      "2024-01-02T03:04:05+18:01",
      "2024-01-02T03:04:05-18:01",
      "2024-01-02T03:04:05+05:60",
      "2024-01-02T03:04:05+0a:00",
      "2024-01-02T03:04:05+05:0a",
      "2024-01-02T03:04:05x05:00",
      "2024-01-02T03:04:05+01:00:30",
    )

    samples.foreach: value =>
      assertEquals(Timestamps.parse(value), viaJdk(value), value)
      assertEquals(Timestamps.parseGit(value), viaJdkGit(value), value)
