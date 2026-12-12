package com.worxbend.codeberg4s.users.social.wire

import com.worxbend.codeberg4s.codec.TimeWindowQuery
import com.worxbend.codeberg4s.syntax.discard
import com.worxbend.codeberg4s.users.social.{ActivityFeedQuery, TrackedTimeWindow}

/** The query strings this group's endpoints send.
  *
  * Rendering lives beside the DTOs rather than in the API classes for the reason
  * [[com.worxbend.codeberg4s.issues.wire.IssueQueries]] gives: `only-performed-by` is a wire spelling — hyphenated,
  * like the notification filters, rather than snake_case — and rule 4 of
  * [[com.worxbend.codeberg4s.codec.WireConventions]] says a wire spelling is written exactly once. It also means the
  * shape of a request can be asserted on directly, without a stub backend.
  *
  * '''Only parameters the caller set are emitted.''' The paging window is not rendered here at all: it comes from
  * [[com.worxbend.codeberg4s.codec.PagingQuery]], which every paged endpoint calls directly.
  */
private[codeberg4s] object SocialQueries:

  /** The wire key restricting an activity feed to the account's own actions. Hyphenated, not underscored. */
  val OnlyPerformedByKey: String = "only-performed-by"

  /** MiMa 0.1.x compatibility forwarder to [[com.worxbend.codeberg4s.codec.TimeWindowQuery.DateKey]]: the wire key
    * restricting an activity feed to one calendar day.
    */
  val DateKey: String = TimeWindowQuery.DateKey

  /** MiMa 0.1.x compatibility forwarder to [[com.worxbend.codeberg4s.codec.TimeWindowQuery.SinceKey]]: the wire key of
    * the lower bound of a tracked-time window.
    */
  val SinceKey: String = TimeWindowQuery.SinceKey

  /** MiMa 0.1.x compatibility forwarder to [[com.worxbend.codeberg4s.codec.TimeWindowQuery.BeforeKey]]: the wire key of
    * the upper bound of a tracked-time window.
    */
  val BeforeKey: String = TimeWindowQuery.BeforeKey

  /** The filters of the activity-feed listing, in the order the spec declares them.
    *
    * The date is rendered as `yyyy-MM-dd`, which is what the spec's `format: date` means and what Go's date parsing
    * accepts. A [[java.time.LocalDate]] has no time zone to lose, so unlike
    * [[com.worxbend.codeberg4s.codec.Timestamps.render]] there is nothing to normalise here.
    */
  def activityFeeds(query: ActivityFeedQuery): List[(String, String)] =
    val builder = List.newBuilder[(String, String)]
    query.onlyPerformedBy.foreach(flag => builder.addOne(OnlyPerformedByKey -> flag.toString).discard)
    TimeWindowQuery.date(query.date).foreach(builder.addOne(_).discard)
    builder.result()

  /** The window of the tracked-time listing.
    *
    * `since` and `before` are rendered by [[com.worxbend.codeberg4s.codec.TimeWindowQuery]].
    */
  def trackedTimes(window: TrackedTimeWindow): List[(String, String)] =
    val builder = List.newBuilder[(String, String)]
    TimeWindowQuery.since(window.since).foreach(builder.addOne(_).discard)
    TimeWindowQuery.before(window.before).foreach(builder.addOne(_).discard)
    builder.result()
