package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.codec.{TimeWindowQuery, Timestamps}
import com.worxbend.codeberg4s.issues.{
  CommentQuery,
  IssueQuery,
  IssueSearchQuery,
  StateFilter,
  TrackedTimeQuery,
  UploadAttachment
}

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

  /** The filters of `GET /repos/{owner}/{repo}/issues`, in the order the spec declares them.
    *
    * `labels` and `milestones` are comma-joined by [[commaJoined]], and `since` and `before` are rendered by
    * [[com.worxbend.codeberg4s.codec.TimeWindowQuery]].
    *
    * `type` and `sort` take the same wire vocabularies as the cross-repository [[search]] — the spec declares the same
    * enums for both operations — so the same domain enums render them.
    */
  def issues(query: IssueQuery): List[(String, String)] =
    List(
      query.state.map(filter      => StateKey -> filter.wireValue),
      commaJoined(LabelsKey, query.labels.map(_.value)),
      query.text.map(keywords     => QueryKey -> keywords),
      query.kind.map(which        => TypeKey -> which.wireValue),
      commaJoined(MilestonesKey, query.milestones.map(_.value)),
      TimeWindowQuery.since(query.since),
      TimeWindowQuery.before(query.before),
      query.createdBy.map(login   => "created_by" -> login),
      query.assignedBy.map(login  => "assigned_by" -> login),
      query.mentionedBy.map(login => "mentioned_by" -> login),
      query.sort.map(order        => SortKey -> order.wireValue),
    ).flatten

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
    List(
      query.state.map(filter      => StateKey -> filter.wireValue),
      commaJoined(LabelsKey, query.labels.map(_.value)),
      commaJoined(MilestonesKey, query.milestones.map(_.value)),
      query.text.map(keywords     => QueryKey -> keywords),
      query.priorityRepoId.map(id => "priority_repo_id" -> id.toString),
      query.kind.map(which        => TypeKey -> which.wireValue),
      TimeWindowQuery.since(query.since),
      TimeWindowQuery.before(query.before),
      Option.when(query.assigned)("assigned"                -> "true"),
      Option.when(query.created)("created"                  -> "true"),
      Option.when(query.mentioned)("mentioned"              -> "true"),
      Option.when(query.reviewRequested)("review_requested" -> "true"),
      Option.when(query.reviewed)("reviewed"                -> "true"),
      query.owner.map(handle => "owner" -> handle.value),
      query.team.map(name    => "team" -> name),
      query.sort.map(order   => SortKey -> order.wireValue),
    ).flatten

  /** The `since` and `before` window of the repository comment listing and of the issue timeline.
    *
    * Both operations declare exactly these two; [[com.worxbend.codeberg4s.codec.TimeWindowQuery]] renders them.
    */
  def comments(query: CommentQuery): List[(String, String)] =
    List(
      TimeWindowQuery.since(query.since),
      TimeWindowQuery.before(query.before),
    ).flatten

  /** The filters of `GET /repos/{owner}/{repo}/issues/{index}/times`, in the order the spec declares them. */
  def trackedTimes(query: TrackedTimeQuery): List[(String, String)] =
    List(
      query.userName.map(login => "user" -> login),
      TimeWindowQuery.since(query.since),
      TimeWindowQuery.before(query.before),
    ).flatten

  /** The optional `name` and `updated_at` of an attachment upload.
    *
    * Both attachment `POST`s put these in the '''query string''', not in the multipart body — that is how
    * `spec/swagger.v1.json` declares them, alongside the one `formData` part. `name` is only sent when the caller wants
    * the recorded name to differ from the file name; see [[com.worxbend.codeberg4s.issues.UploadAttachment]].
    */
  def attachmentUpload(upload: UploadAttachment): List[(String, String)] =
    List(
      upload.storedName.map(stored => "name" -> stored),
      upload.updatedAt.map(moment  => "updated_at" -> Timestamps.render(moment)),
    ).flatten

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

  /** `values` joined with commas under `key`, or nothing when there are none.
    *
    * A comma is Forgejo's list encoding and has no escape; that is why the callers pass the values of
    * [[com.worxbend.codeberg4s.issues.LabelName]] and [[com.worxbend.codeberg4s.issues.MilestoneTitle]], which reject a
    * comma at construction.
    */
  private def commaJoined(key: String, values: Vector[String]): Option[(String, String)] =
    Option.when(values.nonEmpty)(key -> values.mkString(","))
