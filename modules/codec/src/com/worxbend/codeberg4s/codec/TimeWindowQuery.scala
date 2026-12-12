package com.worxbend.codeberg4s.codec

import java.time.format.DateTimeFormatter
import java.time.{Instant, LocalDate}

/** How an optional `since`/`before` time window is written into a query string.
  *
  * Every listing that filters by time spells the window the same way, so both wire names live here and are written
  * exactly once, as rule 4 of [[WireConventions]] requires — the same move [[PagingQuery]] made for `page` and `limit`.
  *
  * '''One renderer, reused rather than copied.''' Both bounds go through [[Timestamps.render]] in the RFC-3339 form Go
  * parses. A second renderer that drifted from it would show up as a `422` whose message is a raw Go parse error,
  * exactly as `docs/HAZARDS.md` §4 captured for `?since=notadate`. An unset bound contributes nothing rather than an
  * empty value, because an empty value is the same malformed timestamp.
  */
private[codeberg4s] object TimeWindowQuery:

  /** The wire key of the lower bound of a time window. */
  val SinceKey: String = "since"

  /** The wire key of the upper bound of a time window. */
  val BeforeKey: String = "before"

  /** The wire key selecting a single calendar day on activity feeds. */
  val DateKey: String = "date"

  private val IsoDate: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

  /** The `since` parameter, when the caller set a lower bound. */
  def since(moment: Option[Instant]): Option[(String, String)] =
    moment.map(instant => SinceKey -> Timestamps.render(instant))

  /** The `before` parameter, when the caller set an upper bound. */
  def before(moment: Option[Instant]): Option[(String, String)] =
    moment.map(instant => BeforeKey -> Timestamps.render(instant))

  /** The `date` parameter (`yyyy-MM-dd`), when the caller selected a calendar day. */
  def date(day: Option[LocalDate]): Option[(String, String)] =
    day.map(value => DateKey -> IsoDate.format(value))
