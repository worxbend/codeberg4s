package com.worxbend.codeberg4s.notifications.wire

import com.worxbend.codeberg4s.codec.{TimeWindowQuery, Timestamps}
import com.worxbend.codeberg4s.notifications.{NotificationQuery, NotificationStatus}
import com.worxbend.codeberg4s.syntax.discard

import java.time.Instant

/** The query strings this group's endpoints send.
  *
  * Rendering lives beside the DTOs rather than in the API class for the same reason the DTOs do: `all`, `status-types`,
  * `subject-type`, `since`, `before`, `last_read_at` and `to-status` are wire spellings, and rule 4 of
  * [[com.worxbend.codeberg4s.codec.WireConventions]] says a wire spelling is written exactly once. It also means the
  * shape of a request can be asserted on directly, without a stub backend.
  *
  * '''Only parameters the caller set are emitted.''' An absent filter is not the same request as an empty one, and
  * Forgejo's defaults for this group are documented in prose only ("Defaults to unread & pinned"), so nothing here has
  * a default to fall back on. `all=false` in particular is never sent: it is the instance's own default, and sending it
  * would assert a behaviour that could not be probed, since these endpoints answer `401` without a token.
  *
  * '''Two parameters repeat.''' `status-types` and `subject-type` are declared `collectionFormat: multi`, so each
  * selected value becomes its own `key=value` pair rather than a comma-joined list — which is why
  * [[com.worxbend.codeberg4s.core.CodebergRequest.query]] is a list of pairs and not a map.
  *
  * Parameter order is fixed rather than incidental. Forgejo does not care, but a stable order makes a recorded request
  * comparable between runs.
  */
private[codeberg4s] object NotificationQueries:

  /** The wire key requesting read notifications as well as unread ones. */
  private val AllKey: String = "all"

  /** The repeating wire key filtering by notification status. */
  private val StatusTypesKey: String = "status-types"

  /** The repeating wire key filtering by notification subject kind. */
  private val SubjectTypeKey: String = "subject-type"

  /** The wire key carrying the mark-read timestamp cursor. */
  private val LastReadAtKey: String = "last_read_at"

  /** The wire key carrying the target status for mark-read and thread updates. */
  private val ToStatusKey: String = "to-status"

  /** The filters of both notification listings, in the order the spec declares them.
    *
    * `since` and `before` are rendered by [[com.worxbend.codeberg4s.codec.TimeWindowQuery]].
    */
  def notifications(query: NotificationQuery): List[(String, String)] =
    val builder                     = List.newBuilder[(String, String)]
    if query.includeRead then builder.addOne(AllKey -> "true").discard
    query.statuses.foreach(status                     => builder.addOne(StatusTypesKey -> status.wireValue).discard)
    query.subjects.foreach(subject                    => builder.addOne(SubjectTypeKey -> subject.wireValue).discard)
    TimeWindowQuery.since(query.since).foreach(pair   => builder.addOne(pair).discard)
    TimeWindowQuery.before(query.before).foreach(pair => builder.addOne(pair).discard)
    builder.result()

  /** The `last_read_at` cursor and `to-status` of the two mark-read `PUT`s — `/notifications` and
    * `/repos/{owner}/{repo}/notifications`.
    *
    * Both routes declare the same two parameters under the same spellings, which is why one renderer serves both. The
    * cursor goes through [[com.worxbend.codeberg4s.codec.Timestamps.render]] for the reason
    * [[com.worxbend.codeberg4s.codec.TimeWindowQuery]] gives; the status is the
    * [[com.worxbend.codeberg4s.notifications.NotificationStatus]] wire value, the same vocabulary the `status-types`
    * filter uses. `all` and `status-types`, which the routes also accept, are deliberately not rendered — see
    * `NotificationApi.markAllRead`.
    */
  def markRead(lastReadAt: Option[Instant], toStatus: Option[NotificationStatus]): List[(String, String)] =
    val builder = List.newBuilder[(String, String)]
    lastReadAt.foreach(moment => builder.addOne(LastReadAtKey -> Timestamps.render(moment)).discard)
    toStatus.foreach(wanted   => builder.addOne(ToStatusKey -> wanted.wireValue).discard)
    builder.result()

  /** The `to-status` of the thread `PATCH` — `/notifications/threads/{id}`.
    *
    * The spec declares it as a free string defaulting to `read`; the values Forgejo accepts are its own
    * `NotificationStatus` vocabulary, so the domain enum stands in for the string. Absent, nothing is sent and the
    * instance's default applies.
    */
  def toStatus(status: Option[NotificationStatus]): List[(String, String)] =
    status.map(wanted => ToStatusKey -> wanted.wireValue).toList
