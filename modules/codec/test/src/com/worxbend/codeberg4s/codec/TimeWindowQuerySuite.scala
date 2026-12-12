package com.worxbend.codeberg4s.codec

import munit.FunSuite

import java.time.{Instant, LocalDate, OffsetDateTime}

/** Query parameter rendering for `since`/`before`/`date` and shared request scalar/array builders in [[WireValues]]. */
final class TimeWindowQuerySuite extends FunSuite:

  test("wire keys match Forgejo parameter spellings"):
    assertEquals(TimeWindowQuery.SinceKey, "since")
    assertEquals(TimeWindowQuery.BeforeKey, "before")
    assertEquals(TimeWindowQuery.DateKey, "date")

  test("since and before omit absent instants and render present ones as RFC-3339 UTC seconds"):
    val withOffset = OffsetDateTime.parse("2026-08-01T20:14:16.987+02:00").toInstant

    assertEquals(TimeWindowQuery.since(None), None)
    assertEquals(TimeWindowQuery.before(None), None)
    assertEquals(TimeWindowQuery.since(Some(withOffset)), Some("since" -> "2026-08-01T18:14:16Z"))
    assertEquals(
      TimeWindowQuery.before(Some(Instant.parse("2026-08-02T00:00:00Z"))),
      Some("before" -> "2026-08-02T00:00:00Z")
    )

  test("date omits absent calendar days and formats present ones as ISO local dates"):
    assertEquals(TimeWindowQuery.date(None), None)
    assertEquals(TimeWindowQuery.date(Some(LocalDate.of(2026, 8, 1))), Some("date" -> "2026-08-01"))

  test("WireValues encodes int64 identifiers and counts without losing precision above 2^53"):
    val beyondDouble = 9007199254740993L

    assertEquals(WireValues.identifier(beyondDouble), JsonValue.Int64(beyondDouble))
    assertEquals(Json.render(WireValues.identifier(beyondDouble)), "9007199254740993")
    assertEquals(WireValues.whole(42L), JsonValue.Int64(42L))
    assertEquals(Json.render(WireValues.whole(42L)), "42")

  test("WireValues builds ordered JSON arrays of identifiers and strings"):
    assertEquals(
      WireValues.identifiers(Vector(1L, 9007199254740993L)),
      JsonValue.Arr(Vector(JsonValue.Int64(1L), JsonValue.Int64(9007199254740993L))),
    )
    assertEquals(WireValues.identifiers(Vector.empty), JsonValue.Arr(Vector.empty))
    assertEquals(
      WireValues.strings(Vector("alpha", "beta")),
      JsonValue.Arr(Vector(JsonValue.Str("alpha"), JsonValue.Str("beta"))),
    )
    assertEquals(WireValues.strings(Vector.empty), JsonValue.Arr(Vector.empty))
