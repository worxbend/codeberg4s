package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.codec.{TimeWindowQuery, Timestamps}
import com.worxbend.codeberg4s.issues.{
  CommentQuery,
  IssueQuery,
  IssueSearchQuery,
  LabelName,
  StateFilter,
  TrackedTimeQuery,
  UploadAttachment
}
import com.worxbend.codeberg4s.syntax.discard

import scala.annotation.tailrec
import scala.collection.mutable.Builder

import java.lang.StringBuilder as JStringBuilder
import java.time.Instant

/** The query strings this group's listing endpoints send.
  *
  * Rendering lives beside the DTOs rather than in the API class for the same reason the DTOs do: `state`, `labels`,
  * `created_by` and `assigned_by` are wire spellings, and rule 4 of [[com.worxbend.codeberg4s.codec.WireConventions]]
  * says a wire spelling is written exactly once. It also means the shape of a request can be asserted on directly,
  * without a stub backend.
  *
  * '''Only parameters the caller set are emitted.''' An absent filter is not the same request as an empty one —
  * omitting `state` gets Forgejo's default of open issues, and `state=` gets a `422` — so nothing here has a default to
  * fall back on.
  *
  * Parameter order is fixed rather than incidental. Forgejo does not care, but a stable order makes a recorded request
  * comparable between runs.
  */
private[codeberg4s] object IssueQueries:

  private type QueryBuilder = Builder[(String, String), List[(String, String)]]

  /** The filters of `GET /repos/{owner}/{repo}/issues`, in the order the spec declares them.
    *
    * `labels` and `milestones` are comma-joined by [[appendCommaJoined]], and `since` and `before` are rendered using
    * [[com.worxbend.codeberg4s.codec.TimeWindowQuery]] keys.
    *
    * `type` and `sort` take the same wire vocabularies as the cross-repository [[search]] — the spec declares the same
    * enums for both operations — so the same domain enums render them.
    */
  def issues(query: IssueQuery): List[(String, String)] =
    val builder     = List.newBuilder[(String, String)]
    commonFilters(builder, query.state, query.labels)
    query.text.foreach(keywords     => builder.addOne(QueryKey -> keywords).discard)
    query.kind.foreach(which        => builder.addOne(TypeKey -> which.wireValue).discard)
    appendCommaJoined(builder, MilestonesKey, query.milestones)(_.value)
    appendTimeWindow(builder, query.since, query.before)
    query.createdBy.foreach(login   => builder.addOne("created_by" -> login).discard)
    query.assignedBy.foreach(login  => builder.addOne("assigned_by" -> login).discard)
    query.mentionedBy.foreach(login => builder.addOne("mentioned_by" -> login).discard)
    query.sort.foreach(order        => builder.addOne(SortKey -> order.wireValue).discard)
    builder.result()

  /** The `state` filter of `GET /repos/{owner}/{repo}/milestones`.
    *
    * Always emitted, unlike the issue filters: the milestone listing takes a state and nothing else worth naming, so a
    * caller who wants Forgejo's default asks for [[com.worxbend.codeberg4s.issues.StateFilter.Open]] explicitly rather
    * than by omission.
    */
  def milestones(state: StateFilter): List[(String, String)] =
    List(StateKey -> state.wireValue)

  /** The filters of `GET /repos/issues/search`, in the order the spec declares them.
    *
    * Sixteen optional parameters, none of which is emitted unless the caller set it. Five of them — `assigned`,
    * `created`, `mentioned`, `review_requested` and `reviewed` — are booleans the spec gives a `default: false`, so
    * only a `true` is emitted: sending `assigned=false` and omitting it ask the same question, and a query string
    * carrying five explicit falsehoods is harder to read for no gain.
    *
    * `labels` and `milestones` are comma-joined, and `since` and `before` rendered, exactly as in [[issues]].
    */
  def search(query: IssueSearchQuery): List[(String, String)] =
    val builder     = List.newBuilder[(String, String)]
    commonFilters(builder, query.state, query.labels)
    appendCommaJoined(builder, MilestonesKey, query.milestones)(_.value)
    query.text.foreach(keywords     => builder.addOne(QueryKey -> keywords).discard)
    query.priorityRepoId.foreach(id => builder.addOne("priority_repo_id" -> id.toString).discard)
    query.kind.foreach(which        => builder.addOne(TypeKey -> which.wireValue).discard)
    appendTimeWindow(builder, query.since, query.before)
    if query.assigned then builder.addOne("assigned" -> TrueFlag).discard
    if query.created then builder.addOne("created" -> TrueFlag).discard
    if query.mentioned then builder.addOne("mentioned" -> TrueFlag).discard
    if query.reviewRequested then builder.addOne("review_requested" -> TrueFlag).discard
    if query.reviewed then builder.addOne("reviewed" -> TrueFlag).discard
    query.owner.foreach(handle      => builder.addOne("owner" -> handle.value).discard)
    query.team.foreach(name         => builder.addOne("team" -> name).discard)
    query.sort.foreach(order        => builder.addOne(SortKey -> order.wireValue).discard)
    builder.result()

  /** The `since` and `before` window of the repository comment listing and of the issue timeline.
    *
    * Both operations declare exactly these two; [[com.worxbend.codeberg4s.codec.TimeWindowQuery]] keys name them.
    */
  def comments(query: CommentQuery): List[(String, String)] =
    val builder = List.newBuilder[(String, String)]
    appendTimeWindow(builder, query.since, query.before)
    builder.result()

  /** The filters of `GET /repos/{owner}/{repo}/issues/{index}/times`, in the order the spec declares them. */
  def trackedTimes(query: TrackedTimeQuery): List[(String, String)] =
    val builder = List.newBuilder[(String, String)]
    query.userName.foreach(login => builder.addOne("user" -> login).discard)
    appendTimeWindow(builder, query.since, query.before)
    builder.result()

  /** The optional `name` and `updated_at` of an attachment upload.
    *
    * Both attachment `POST`s put these in the '''query string''', not in the multipart body — that is how
    * `spec/swagger.v1.json` declares them, alongside the one `formData` part. `name` is only sent when the caller wants
    * the recorded name to differ from the file name; see [[com.worxbend.codeberg4s.issues.UploadAttachment]].
    */
  def attachmentUpload(upload: UploadAttachment): List[(String, String)] =
    val builder = List.newBuilder[(String, String)]
    upload.storedName.foreach(stored => builder.addOne("name" -> stored).discard)
    upload.updatedAt.foreach(moment  => builder.addOne("updated_at" -> Timestamps.render(moment)).discard)
    builder.result()

  /** The wire key of the issue or milestone state filter. */
  private val StateKey: String = "state"

  /** The wire key of the free-text search filter. */
  private val QueryKey: String = "q"

  /** The wire key of the issue/pull-request kind filter. */
  private val TypeKey: String = "type"

  /** The wire key of the sort ordering filter. */
  private val SortKey: String = "sort"

  /** The wire key of the comma-joined label filter. */
  private val LabelsKey: String = "labels"

  /** The wire key of the comma-joined milestone filter. */
  private val MilestonesKey: String = "milestones"

  /** The wire value emitted for enabled boolean search flags. */
  private val TrueFlag: String = "true"

  /** Appends the leading `state` and `labels` filters shared by [[issues]] and [[search]]. */
  private def commonFilters(
      builder: QueryBuilder,
      state: Option[StateFilter],
      labels: Vector[LabelName],
  ): Unit =
    state.foreach(filter => builder.addOne(StateKey -> filter.wireValue).discard)
    appendCommaJoined(builder, LabelsKey, labels)(_.value)

  private def appendTimeWindow(
      builder: QueryBuilder,
      since: Option[Instant],
      before: Option[Instant],
  ): Unit =
    since.foreach(moment  => builder.addOne(TimeWindowQuery.SinceKey -> Timestamps.render(moment)).discard)
    before.foreach(moment => builder.addOne(TimeWindowQuery.BeforeKey -> Timestamps.render(moment)).discard)

  /** Appends `values` joined with commas under `key`, or nothing when there are none.
    *
    * A comma is Forgejo's list encoding and has no escape; that is why the callers pass the values of
    * [[com.worxbend.codeberg4s.issues.LabelName]] and [[com.worxbend.codeberg4s.issues.MilestoneTitle]], which reject a
    * comma at construction.
    */
  private def appendCommaJoined[A](
      builder: QueryBuilder,
      key: String,
      values: Vector[A],
  )(extract: A => String): Unit =
    values.size match
      case 0 => ()
      case 1 => builder.addOne(key -> extract(values(0))).discard
      case _ =>
        val joined                          = JStringBuilder()
        joined.append(extract(values(0))).discard
        @tailrec def loop(index: Int): Unit =
          if index < values.size then
            joined.append(',').append(extract(values(index))).discard
            loop(index + 1)
        loop(1)
        builder.addOne(key -> joined.toString).discard
