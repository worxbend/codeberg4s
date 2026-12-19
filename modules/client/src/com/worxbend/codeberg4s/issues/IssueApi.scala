package com.worxbend.codeberg4s.issues

import com.worxbend.codeberg4s.codec.PagingQuery
import com.worxbend.codeberg4s.core.{ApiPipeline, CodebergRequest, Exec, RetryEligibility}
import com.worxbend.codeberg4s.issues.wire.{
  CreateIssueCommentOptionDto,
  CreateIssueOptionDto,
  EditDeadlineOptionDto,
  EditIssueOptionDto,
  IssueLockOptionDto,
  IssueQueries
}
import com.worxbend.codeberg4s.paging.{Page, PageParams}
import com.worxbend.codeberg4s.{CodebergError, HttpMethod, Owner, RepoName, RepositoryRequests}

import scala.concurrent.Future

import java.time.Instant

/** Issue endpoints, together with the comments, labels and milestones that hang off them.
  *
  * The edges between issues are on [[dependencies]] and the repository's pinned shortlist is on [[pins]], each a group
  * of its own.
  *
  * Reached as `client.issues`. Both error rails are here (ADR-0005): the methods on this class fail the `Future` with
  * [[com.worxbend.codeberg4s.CodebergException]], and the same operations on [[IssueApi.attempt]] return library
  * failures as an `Either` instead; defects and lifecycle failures still fail the `Future`, see
  * [[com.worxbend.codeberg4s.CodebergClient]]. The typed rail is derived from this one by
  * [[com.worxbend.codeberg4s.core.Exec.attempt]], so the two cannot disagree about what an operation does.
  *
  * ==Failures==
  *
  * Every operation here can produce the same four remote failures, so they are stated once rather than repeated on each
  * method; the per-method Scaladoc adds only what is specific to that endpoint.
  *
  *   - [[com.worxbend.codeberg4s.CodebergError.Api]] with status `404` when the repository does not exist '''or''' is
  *     private to credentials the client does not have — Forgejo does not distinguish the two, on purpose — `401` when
  *     a token was required and none was sent, and `403` when the token lacks the scope. `422` '''and''' `400` both
  *     mean the request was rejected as invalid: `docs/HAZARDS.md` §4 captured Forgejo using `400` for a malformed
  *     identifier and `422` for a malformed timestamp, so a caller checking only for `422` will miss half of them.
  *   - [[com.worxbend.codeberg4s.CodebergError.Transport]] when nothing reached the instance.
  *   - [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] when a `2xx` payload did not match the model; `path`
  *     names the offending field.
  *   - [[com.worxbend.codeberg4s.CodebergError.RetriesExhausted]] when a retryable failure outlived the policy.
  *
  * [[com.worxbend.codeberg4s.CodebergError.Validation]] is '''not''' produced by any operation here. Every argument is
  * an already-validated type — [[com.worxbend.codeberg4s.Owner]], [[IssueNumber]], [[LabelName]] — so a value that
  * would forge a path or a query parameter is rejected by its own smart constructor before a client is ever involved.
  *
  * ==Retries==
  *
  * Reads use [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]]. Every `POST` and every `PATCH` here uses
  * [[com.worxbend.codeberg4s.core.RetryEligibility.Never]]: Forgejo offers no idempotency key, so a retried `POST`
  * files a second issue and a retried `PATCH` re-applies an edit against whatever the resource has become in the
  * meantime. Neither is a decision this library makes on a caller's behalf.
  *
  * The `PUT` and `DELETE` operations added later are decided per endpoint and each decision is justified where it is
  * made; the rule they are measured against is that [[com.worxbend.codeberg4s.core.RetryEligibility.AlwaysRetry]]
  * requires the request to name exactly which object it acts on, by an identifier the instance never reuses, so that
  * the state after N attempts is the state after one and nothing is created. [[IssuePinApi.movePin]], in the
  * [[IssueApi.pins]] group, is the one `PATCH` on the issue surface that meets that bar, and it says why.
  *
  * ==The rest of the issue surface==
  *
  * Nine sub-APIs hang off this class, each owning one concept and each with its own `attempt` rail:
  * [[IssueApi.comments]], [[IssueApi.dependencies]], [[IssueApi.pins]], [[IssueApi.attachments]],
  * [[IssueApi.reactions]], [[IssueApi.labels]], [[IssueApi.milestones]], [[IssueApi.times]] and
  * [[IssueApi.subscriptions]]. They are separate classes rather than ninety more methods here for the reason
  * [[com.worxbend.codeberg4s.repositories.RepositoryApi]] splits actions, Git and publishing out: a class nobody can
  * read is a class nobody can review.
  */
final class IssueApi private[codeberg4s] (pipeline: ApiPipeline[Future])(using exec: Exec[Future]):

  /** The same operations, with failures as values instead of as a failed `Future`. */
  val attempt: IssueApi.Attempt = IssueApi.Attempt(this)

  /** Reading, editing and deleting a comment, and listing every comment in the repository. */
  val comments: IssueCommentApi = IssueCommentApi(pipeline)

  /** What an issue depends on, and what it blocks. */
  val dependencies: IssueDependencyApi = IssueDependencyApi(pipeline)

  /** The repository's pinned-issue shortlist. */
  val pins: IssuePinApi = IssuePinApi(pipeline)

  /** The files attached to an issue and to a comment. */
  val attachments: IssueAttachmentApi = IssueAttachmentApi(pipeline)

  /** Emoji reactions on an issue and on a comment. */
  val reactions: IssueReactionApi = IssueReactionApi(pipeline)

  /** A repository's labels once they exist, and which of them are on an issue. */
  val labels: IssueLabelApi = IssueLabelApi(pipeline)

  /** Creating, editing and deleting a repository's milestones. */
  val milestones: IssueMilestoneApi = IssueMilestoneApi(pipeline)

  /** Timetracking: the stopwatch, and the log of worked time. */
  val times: IssueTimeApi = IssueTimeApi(pipeline)

  /** Who follows an issue, and whether the authenticated account does. */
  val subscriptions: IssueSubscriptionApi = IssueSubscriptionApi(pipeline)

  /** Lists a repository's issues — `GET /repos/{owner}/{repo}/issues`.
    *
    * '''The listing contains pull requests.''' Forgejo serves both from this endpoint; [[Issue.isPullRequest]] is how
    * they are told apart. `golden/issue/list-labelled.json` is a capture of this endpoint in which every element is a
    * pull request.
    *
    * '''Paging.''' Ends where the response's `Link` header says it ends, never where a short page suggests it does —
    * Forgejo clamps `limit` to its own maximum while echoing the requested value, so `items.size < limit` fires on page
    * one of thirty-two (`docs/HAZARDS.md` §5). A page past the end is `200` with `[]`, not a `404`.
    *
    * '''Failures.''' The group contract above. A `422` here most often means a malformed `since` or `before`.
    *
    * @param query
    *   the filters to apply; [[IssueQuery.Empty]] asks for the instance's default, which is open issues only
    * @param params
    *   which window to fetch, and how large
    */
  def list(owner: Owner, name: RepoName, query: IssueQuery, params: PageParams): Future[Page[Issue]] =
    pipeline.callPage(IssueApi.listRequest(owner, name, query, params), params)(using IssueDecoders.issues)

  /** Reads one issue — `GET /repos/{owner}/{repo}/issues/{index}`.
    *
    * '''Failures.''' The group contract above. `404` covers both "no such issue in this repository" and "no such
    * repository"; the response body's `errors` array is the only thing that distinguishes them, and it is not always
    * present.
    *
    * @param number
    *   the per-repository issue number, '''not''' [[Issue.id]] — see [[IssueNumber]]
    */
  def get(owner: Owner, name: RepoName, number: IssueNumber): Future[Issue] =
    val request = IssueApi.getRequest(owner, name, number)

    pipeline.call(request, RetryEligibility.IdempotentOnly)(using IssueDecoders.issue)

  /** Opens an issue — `POST /repos/{owner}/{repo}/issues`.
    *
    * '''Never retried.''' Repeating this call files a second issue, and Forgejo has no idempotency key that would let
    * the instance recognise the repeat. A transport failure therefore leaves the caller genuinely unsure whether the
    * issue exists, which is the honest state of affairs and better than two issues.
    *
    * '''Failures.''' The group contract above, plus `403` when issues are disabled on the repository and `423` when the
    * repository is archived. A `422` means Forgejo rejected the payload — an assignee who cannot be assigned, a
    * milestone from another repository.
    *
    * @param command
    *   what to create; built from [[CreateIssue.of]], which has already rejected a blank title
    */
  def create(owner: Owner, name: RepoName, command: CreateIssue): Future[Issue] =
    pipeline.call(IssueApi.createRequest(owner, name, command), RetryEligibility.Never)(using IssueDecoders.issue)

  /** Edits an issue — `PATCH /repos/{owner}/{repo}/issues/{index}`.
    *
    * '''Never retried''', even though `PATCH` on a specific resource looks idempotent. It is not, here: the body is a
    * partial update applied to whatever the issue has become, so a repeat after a transport failure can overwrite a
    * change someone else made in between. A caller who knows their edit is safe to repeat can re-issue it themselves.
    *
    * '''Only what the command sets is sent'''; everything else keeps its current value. Clearing a deadline is
    * [[EditIssue.withoutDueDate]], and replacing assignees with none is [[EditIssue.assignedTo]] with an empty vector —
    * see [[EditIssue]] for why those are different from doing nothing.
    *
    * '''Failures.''' The group contract above. Forgejo answers a successful edit with `201`, not `200`; both are
    * success as far as [[com.worxbend.codeberg4s.core.StatusMapping]] is concerned.
    */
  def edit(owner: Owner, name: RepoName, number: IssueNumber, command: EditIssue): Future[Issue] =
    pipeline.call(IssueApi.editRequest(owner, name, number, command), RetryEligibility.Never)(using IssueDecoders.issue)

  /** Lists an issue's comments — `GET /repos/{owner}/{repo}/issues/{index}/comments`.
    *
    * '''Not paged, and that is the endpoint's decision.''' The pinned spec declares no `page` or `limit` for this
    * operation — only the `since` and `before` window — and Forgejo's handler lists every comment of the issue in one
    * answer, so the result is a `Vector` rather than a [[com.worxbend.codeberg4s.paging.Page]]: a page reporting a
    * window nobody chose, and an end nobody could detect, would be a lie about what was requested. An earlier version
    * of this method sent `page` and `limit` anyway and returned a page that always claimed to be the last; the captured
    * response (`golden/issue/comments-list.json`) carried `X-Total-Count` and '''no''' `Link` header, which is the
    * shape of an endpoint that does not page. An issue's comment count is bounded by a conversation, not by a
    * repository's history, so this is not the unbounded read that would make paging necessary.
    *
    * '''`since` and `before` are the only filters''', and they take the same [[CommentQuery]] as [[timeline]] and as
    * [[com.worxbend.codeberg4s.issues.IssueCommentApi.listForRepository]]. A malformed one is a `422` carrying a raw Go
    * parse error, per `docs/HAZARDS.md` §4; the query renders them through
    * [[com.worxbend.codeberg4s.codec.Timestamps.render]] so that cannot happen from here.
    *
    * '''Failures.''' The group contract above, plus `500`, which the spec declares for this operation and which arrives
    * as [[com.worxbend.codeberg4s.CodebergError.Api]] like any other status.
    *
    * '''The name keeps its `list` prefix''', against the rule in `SCALA_CODE_STYLE.md` that a sub-resource listing is
    * named after its plural noun: on this class `comments` is already the [[comments]] sub-API accessor, so the bare
    * noun is not available. This is one of the three collision exemptions.
    *
    * @param query
    *   the time window to restrict to; [[CommentQuery.Empty]] asks for every comment
    */
  def listComments(owner: Owner, name: RepoName, number: IssueNumber, query: CommentQuery): Future[Vector[Comment]] =
    pipeline.call(IssueApi.listCommentsRequest(owner, name, number, query), RetryEligibility.IdempotentOnly)(using
      IssueDecoders.comments)

  /** Comments on an issue — `POST /repos/{owner}/{repo}/issues/{index}/comments`.
    *
    * '''Never retried''', for the reason [[create]] gives: a repeat posts the comment twice.
    *
    * '''Failures.''' The group contract above, plus `423` when the issue is locked and `403` when the token may read
    * the repository but not write to it.
    */
  def createComment(
      owner: Owner,
      name: RepoName,
      number: IssueNumber,
      command: CreateComment,
  ): Future[Comment] =
    pipeline.call(IssueApi.createCommentRequest(owner, name, number, command), RetryEligibility.Never)(using
      IssueDecoders.presentComment)

  /** Lists a repository's labels — `GET /repos/{owner}/{repo}/labels`.
    *
    * These are the labels the repository '''offers''', not the ones on any particular issue; an issue's own labels
    * arrive on [[Issue.labels]].
    *
    * '''Paging.''' The endpoint declares `page` and `limit` and reports `X-Total-Count`, but `golden/MANIFEST.md`
    * records that it sends no `Link` header, so — as with
    * [[com.worxbend.codeberg4s.notifications.NotificationApi.list]] — `nextPage` is derived from the total: offered
    * while `page × items.size` is below `X-Total-Count`, the rule [[com.worxbend.codeberg4s.core.Pages]] states. A walk
    * therefore reaches every label, at the cost of one extra empty request when the last page is short.
    *
    * '''Failures.''' The group contract above.
    *
    * '''The name keeps its `list` prefix''', against the rule in `SCALA_CODE_STYLE.md` that a sub-resource listing is
    * named after its plural noun: on this class `labels` is already the [[labels]] sub-API accessor, so the bare noun
    * is not available. This is one of the three collision exemptions.
    */
  def listLabels(owner: Owner, name: RepoName, params: PageParams): Future[Page[Label]] =
    pipeline.callPage(IssueApi.listLabelsRequest(owner, name, params), params)(using IssueDecoders.labels)

  /** Creates a label on a repository — `POST /repos/{owner}/{repo}/labels`.
    *
    * '''Never retried''', for the reason [[create]] gives: Forgejo does not reject a duplicate label name, so a repeat
    * leaves two identical labels with different ids.
    *
    * '''Failures.''' The group contract above. A `422` means Forgejo rejected the name or the colour — the colour is
    * sent in the `#rrggbb` form it documents, so a `422` on colour is unlikely.
    */
  def createLabel(owner: Owner, name: RepoName, command: CreateLabel): Future[Label] =
    val request = IssueApi.createLabelRequest(owner, name, command)

    pipeline.call(request, RetryEligibility.Never)(using IssueDecoders.label)

  /** Lists a repository's milestones — `GET /repos/{owner}/{repo}/milestones`.
    *
    * '''Paging.''' As [[listLabels]]: `page` and `limit` are declared and `X-Total-Count` is sent, but no `Link`
    * header, so `nextPage` is derived from the total.
    *
    * '''Failures.''' The group contract above.
    *
    * '''The name keeps its `list` prefix''', against the rule in `SCALA_CODE_STYLE.md` that a sub-resource listing is
    * named after its plural noun: on this class `milestones` is already the [[milestones]] sub-API accessor, so the
    * bare noun is not available. This is one of the three collision exemptions.
    *
    * @param state
    *   which milestones to include. Explicit rather than optional here, unlike [[IssueQuery.state]], because the
    *   endpoint has no other filter worth naming and Forgejo's silent default of open-only surprises callers
    */
  def listMilestones(owner: Owner, name: RepoName, state: StateFilter, params: PageParams): Future[Page[Milestone]] =
    pipeline.callPage(IssueApi.listMilestonesRequest(owner, name, state, params), params)(using IssueDecoders.milestones)

  /** Reads one milestone — `GET /repos/{owner}/{repo}/milestones/{id}`.
    *
    * '''Failures.''' The group contract above. Forgejo accepts either a milestone id or a milestone title in this path
    * segment; this library sends only the id, because a title is not unique and is freely renamed.
    */
  def getMilestone(owner: Owner, name: RepoName, id: MilestoneId): Future[Milestone] =
    pipeline.call(IssueApi.getMilestoneRequest(owner, name, id), RetryEligibility.IdempotentOnly)(using
      IssueDecoders.milestone)

  /** Searches issues across every repository the caller can see — `GET /repos/issues/search`.
    *
    * '''The body is a bare array, and that is worth knowing.''' `GET /repos/search` and `GET /users/search` both answer
    * a `{"ok": true, "data": [...]}` envelope — `docs/HAZARDS.md` §3 records them by name — and '''this endpoint does
    * not'''. `golden/issue/search.json` is a capture of exactly this operation and its first character is `[`. Decoding
    * it as an envelope fails.
    *
    * '''The results contain pull requests''' unless [[IssueSearchQuery.onlyOf]] says otherwise; see
    * [[Issue.isPullRequest]] and [[IssueKind]]. [[Issue.repository]] is worth reading here in a way it is not on a
    * single repository's listing, because the issues come from everywhere.
    *
    * '''Paging.''' Ends where the response's `Link` header says it ends, never where a short page suggests it does —
    * Forgejo clamps `limit` to its own maximum while echoing the requested value (`docs/HAZARDS.md` §5). The capture
    * above reported 193 825 matching issues on a page of three, so this is an endpoint where treating a short page as
    * the end would silently lose almost everything.
    *
    * '''Anonymously this is still useful''', because the endpoint's security is optional: it then searches every public
    * repository. The five "me" filters on [[IssueSearchQuery]] simply match nothing.
    *
    * '''Failures.''' The group contract above. A `422` here most often means a malformed `since` or `before`.
    *
    * @param query
    *   the filters to apply; [[IssueSearchQuery.Empty]] asks for the instance's default, which is open issues
    */
  def search(query: IssueSearchQuery, params: PageParams): Future[Page[Issue]] =
    pipeline.callPage(IssueApi.searchRequest(query, params), params)(using IssueDecoders.issues)

  /** Deletes an issue — `DELETE /repos/{owner}/{repo}/issues/{index}`.
    *
    * '''There is no undo, and the issue takes its comments, attachments, reactions and tracked time with it.''' Closing
    * an issue is [[edit]] with [[EditIssue.close]]; that is almost always what a caller wants instead.
    *
    * '''Retried''', because the request names exactly one object — `owner`, `repo` and `index` together identify one
    * issue forever, since a repository's issue counter only ever increases and never reuses a number — so the state
    * after N attempts is the state after one and nothing is created. The cost is one a caller has to know: if the first
    * attempt succeeded and its response was lost, the retry addresses something that no longer exists and answers
    * `404`. A `404` from this call therefore means "it is gone", not necessarily "it was never there", and a caller who
    * needs to distinguish those must read the issue before deleting it.
    *
    * '''Answers `204`''', so there is nothing to return.
    *
    * '''Failures.''' The group contract above. `403` is what a token that may read the repository but not administer it
    * gets.
    */
  def delete(owner: Owner, name: RepoName, number: IssueNumber): Future[Unit] =
    pipeline.callUnit(IssueApi.deleteRequest(owner, name, number), RetryEligibility.AlwaysRetry)

  /** Sets an issue's deadline — `POST /repos/{owner}/{repo}/issues/{index}/deadline`.
    *
    * '''Only the date is used.''' The spec says so in words: "if using deadline only the date will be taken into
    * account, and time of day ignored". The instant is still sent whole, because truncating it here would decide the
    * caller's time zone for them.
    *
    * To clear a deadline through this endpoint on Forgejo 17+, use the `Option[Instant]` overload with `None` (sending
    * `{"due_date": null}`), or [[edit]] with [[EditIssue.withoutDueDate]].
    *
    * '''Never retried''', because it is a `POST` and this library never repeats a mutating `POST`.
    *
    * '''Answers `201`''' with the deadline the instance now holds; see [[IssueDeadline]].
    *
    * '''Failures.''' The group contract above. A `422` carrying a raw Go parse error is what a timestamp Forgejo cannot
    * read produces (`docs/HAZARDS.md` §4), though [[com.worxbend.codeberg4s.codec.Timestamps.render]] renders one it
    * can.
    */
  def setDeadline(owner: Owner, name: RepoName, number: IssueNumber, dueDate: Instant): Future[IssueDeadline] =
    setDeadline(owner, name, number, Some(dueDate))

  /** Sets or clears an issue's deadline — `POST /repos/{owner}/{repo}/issues/{index}/deadline`.
    *
    * Passing `Some(instant)` sets the deadline; passing `None` sends `{"due_date": null}` to remove it (supported since
    * Forgejo 17 dropped `required: [due_date]` on `EditDeadlineOption`).
    *
    * '''Never retried''', because it is a `POST`.
    *
    * '''Failures.''' The group contract above.
    */
  def setDeadline(owner: Owner, name: RepoName, number: IssueNumber, dueDate: Option[Instant]): Future[IssueDeadline] =
    pipeline.call(IssueApi.setDeadlineRequest(owner, name, number, dueDate), RetryEligibility.Never)(using
      IssueDecoders.deadline)

  /** Locks an issue — `PUT /repos/{owner}/{repo}/issues/{index}/lock`.
    *
    * '''Never retried.''' Forgejo answers `409` when the issue is already locked, so a retry after a lost `204` would
    * turn a completed lock into a `409` failure.
    *
    * '''Answers `204`.''' Nothing comes back.
    *
    * '''Failures.''' The group contract above, plus `409` when the issue is already locked.
    */
  def lock(owner: Owner, name: RepoName, number: IssueNumber, command: LockIssue): Future[Unit] =
    pipeline.callUnit(IssueApi.lockRequest(owner, name, number, command), RetryEligibility.Never)

  /** Unlocks an issue — `DELETE /repos/{owner}/{repo}/issues/{index}/lock`.
    *
    * '''Never retried.''' Forgejo answers `409` when the issue is not locked, so a retry after a lost `204` would turn
    * a completed unlock into a `409` failure.
    *
    * '''Answers `204`.''' Nothing comes back.
    *
    * '''Failures.''' The group contract above, plus `409` when the issue is not locked.
    */
  def unlock(owner: Owner, name: RepoName, number: IssueNumber): Future[Unit] =
    pipeline.callUnit(IssueApi.unlockRequest(owner, name, number), RetryEligibility.Never)

  /** Lists everything that has happened to an issue — `GET /repos/{owner}/{repo}/issues/{index}/timeline`.
    *
    * '''Comments '''and''' events''', which is what makes this different from [[listComments]]: a label added, a
    * milestone changed, a title edited and a reference from another issue are all entries here, and each carries a
    * `type` a caller matches on. See [[TimelineEvent]] for why that discriminator is a raw `String` rather than an
    * enum, and for the one wire field that is deliberately not decoded.
    *
    * '''Paging.''' As [[list]]: the `Link` header decides, not the number of items.
    *
    * '''Failures.''' The group contract above, plus the `500` the spec declares for this operation. A `422` most often
    * means a malformed `since` or `before`.
    *
    * @param query
    *   the time window to restrict to; [[CommentQuery.Empty]] asks for the whole history
    */
  def timeline(
      owner: Owner,
      name: RepoName,
      number: IssueNumber,
      query: CommentQuery,
      params: PageParams,
  ): Future[Page[TimelineEvent]] =
    pipeline.callPage(IssueApi.timelineRequest(owner, name, number, query, params), params)(using IssueDecoders.timeline)

/** The requests this group issues, its operation ids, and its typed rail. */
object IssueApi:

  /** The stable operation id [[IssueApi.list]] copies into every failure's [[com.worxbend.codeberg4s.CallContext]].
    * Safe to alert on.
    */
  val ListOperation: String = "issues.list"

  /** The stable operation id of the single-issue read on [[IssueApi]]. */
  val GetOperation: String = "issues.get"

  /** The stable operation id of [[IssueApi.create]]. */
  val CreateOperation: String = "issues.create"

  /** The stable operation id of [[IssueApi.edit]]. */
  val EditOperation: String = "issues.edit"

  /** The stable operation id of [[IssueApi.listComments]]. */
  val ListCommentsOperation: String = "issues.comments.list"

  /** The stable operation id of [[IssueApi.createComment]]. */
  val CreateCommentOperation: String = "issues.comments.create"

  /** The stable operation id of [[IssueApi.listLabels]]. */
  val ListLabelsOperation: String = "issues.labels.list"

  /** The stable operation id of [[IssueApi.createLabel]]. */
  val CreateLabelOperation: String = "issues.labels.create"

  /** The stable operation id of [[IssueApi.listMilestones]]. */
  val ListMilestonesOperation: String = "issues.milestones.list"

  /** The stable operation id of [[IssueApi.getMilestone]]. */
  val GetMilestoneOperation: String = "issues.milestones.get"

  /** The stable operation id of [[IssueApi.search]]. */
  val SearchOperation: String = "issues.search"

  /** The stable operation id of [[IssueApi.delete]]. */
  val DeleteOperation: String = "issues.delete"

  /** The stable operation id of [[IssueApi.setDeadline]]. */
  val SetDeadlineOperation: String = "issues.deadline.set"

  /** The stable operation id of [[IssueApi.lock]]. */
  val LockOperation: String = "issues.lock"

  /** The stable operation id of [[IssueApi.unlock]]. */
  val UnlockOperation: String = "issues.unlock"

  /** The stable operation id of [[IssueApi.timeline]]. */
  val TimelineOperation: String = "issues.timeline.list"

  /** The typed rail of [[IssueApi]]: every operation, with [[com.worxbend.codeberg4s.CodebergError]] as a value.
    *
    * Obtained as `client.issues.attempt`. Each method is the convenience-rail method with its failure channel
    * materialised, so an operation exists on exactly one of the rails only if it is missing from both.
    */
  final class Attempt private[codeberg4s] (rail: IssueApi)(using exec: Exec[Future]):

    /** [[IssueApi.list]] with its failure as a value. */
    def list(
        owner: Owner,
        name: RepoName,
        query: IssueQuery,
        params: PageParams,
    ): Future[Either[CodebergError, Page[Issue]]] =
      exec.attempt(rail.list(owner, name, query, params))

    /** The single-issue read on [[IssueApi]], with its failure as a value. */
    def get(owner: Owner, name: RepoName, number: IssueNumber): Future[Either[CodebergError, Issue]] =
      exec.attempt(rail.get(owner, name, number))

    /** [[IssueApi.create]] with its failure as a value. */
    def create(owner: Owner, name: RepoName, command: CreateIssue): Future[Either[CodebergError, Issue]] =
      exec.attempt(rail.create(owner, name, command))

    /** [[IssueApi.edit]] with its failure as a value. */
    def edit(
        owner: Owner,
        name: RepoName,
        number: IssueNumber,
        command: EditIssue,
    ): Future[Either[CodebergError, Issue]] =
      exec.attempt(rail.edit(owner, name, number, command))

    /** [[IssueApi.listComments]] with its failure as a value. */
    def listComments(
        owner: Owner,
        name: RepoName,
        number: IssueNumber,
        query: CommentQuery,
    ): Future[Either[CodebergError, Vector[Comment]]] =
      exec.attempt(rail.listComments(owner, name, number, query))

    /** [[IssueApi.createComment]] with its failure as a value. */
    def createComment(
        owner: Owner,
        name: RepoName,
        number: IssueNumber,
        command: CreateComment,
    ): Future[Either[CodebergError, Comment]] =
      exec.attempt(rail.createComment(owner, name, number, command))

    /** [[IssueApi.listLabels]] with its failure as a value. */
    def listLabels(owner: Owner, name: RepoName, params: PageParams): Future[Either[CodebergError, Page[Label]]] =
      exec.attempt(rail.listLabels(owner, name, params))

    /** [[IssueApi.createLabel]] with its failure as a value. */
    def createLabel(owner: Owner, name: RepoName, command: CreateLabel): Future[Either[CodebergError, Label]] =
      exec.attempt(rail.createLabel(owner, name, command))

    /** [[IssueApi.listMilestones]] with its failure as a value. */
    def listMilestones(
        owner: Owner,
        name: RepoName,
        state: StateFilter,
        params: PageParams,
    ): Future[Either[CodebergError, Page[Milestone]]] =
      exec.attempt(rail.listMilestones(owner, name, state, params))

    /** [[IssueApi.getMilestone]] with its failure as a value. */
    def getMilestone(owner: Owner, name: RepoName, id: MilestoneId): Future[Either[CodebergError, Milestone]] =
      exec.attempt(rail.getMilestone(owner, name, id))

    /** [[IssueApi.search]] with its failure as a value. */
    def search(query: IssueSearchQuery, params: PageParams): Future[Either[CodebergError, Page[Issue]]] =
      exec.attempt(rail.search(query, params))

    /** [[IssueApi.delete]] with its failure as a value. */
    def delete(owner: Owner, name: RepoName, number: IssueNumber): Future[Either[CodebergError, Unit]] =
      exec.attempt(rail.delete(owner, name, number))

    /** [[IssueApi.setDeadline]] with its failure as a value. */
    def setDeadline(
        owner: Owner,
        name: RepoName,
        number: IssueNumber,
        dueDate: Instant,
    ): Future[Either[CodebergError, IssueDeadline]] =
      exec.attempt(rail.setDeadline(owner, name, number, dueDate))

    /** [[IssueApi.setDeadline]] (optional instant) with its failure as a value. */
    def setDeadline(
        owner: Owner,
        name: RepoName,
        number: IssueNumber,
        dueDate: Option[Instant],
    ): Future[Either[CodebergError, IssueDeadline]] =
      exec.attempt(rail.setDeadline(owner, name, number, dueDate))

    /** [[IssueApi.lock]] with its failure as a value. */
    def lock(
        owner: Owner,
        name: RepoName,
        number: IssueNumber,
        command: LockIssue,
    ): Future[Either[CodebergError, Unit]] =
      exec.attempt(rail.lock(owner, name, number, command))

    /** [[IssueApi.unlock]] with its failure as a value. */
    def unlock(owner: Owner, name: RepoName, number: IssueNumber): Future[Either[CodebergError, Unit]] =
      exec.attempt(rail.unlock(owner, name, number))

    /** [[IssueApi.timeline]] with its failure as a value. */
    def timeline(
        owner: Owner,
        name: RepoName,
        number: IssueNumber,
        query: CommentQuery,
        params: PageParams,
    ): Future[Either[CodebergError, Page[TimelineEvent]]] =
      exec.attempt(rail.timeline(owner, name, number, query, params))

  private def searchRequest(query: IssueSearchQuery, params: PageParams): CodebergRequest =
    CodebergRequest.read(
      SearchOperation,
      RepositoryRequests.reposPath ++ List("issues", "search"),
      IssueQueries.search(query) ++ PagingQuery.window(params),
    )

  private def deleteRequest(owner: Owner, name: RepoName, number: IssueNumber): CodebergRequest =
    CodebergRequest.remove(DeleteOperation, IssueRequests.issuePath(owner, name, number))

  private def setDeadlineRequest(
      owner: Owner,
      name: RepoName,
      number: IssueNumber,
      dueDate: Option[Instant],
  ): CodebergRequest =
    CodebergRequest.write(
      SetDeadlineOperation,
      HttpMethod.Post,
      IssueRequests.issuePath(owner, name, number) :+ "deadline",
      EditDeadlineOptionDto.renderOptional(dueDate),
    )

  private def lockRequest(
      owner: Owner,
      name: RepoName,
      number: IssueNumber,
      command: LockIssue,
  ): CodebergRequest =
    CodebergRequest.write(
      LockOperation,
      HttpMethod.Put,
      IssueRequests.issuePath(owner, name, number) :+ "lock",
      IssueLockOptionDto.render(command),
    )

  private def unlockRequest(owner: Owner, name: RepoName, number: IssueNumber): CodebergRequest =
    CodebergRequest.remove(UnlockOperation, IssueRequests.issuePath(owner, name, number) :+ "lock")

  private def timelineRequest(
      owner: Owner,
      name: RepoName,
      number: IssueNumber,
      query: CommentQuery,
      params: PageParams,
  ): CodebergRequest =
    CodebergRequest.read(
      TimelineOperation,
      IssueRequests.issuePath(owner, name, number) :+ "timeline",
      IssueQueries.comments(query) ++ PagingQuery.window(params),
    )

  private def listRequest(owner: Owner, name: RepoName, query: IssueQuery, params: PageParams): CodebergRequest =
    CodebergRequest.read(
      ListOperation,
      IssueRequests.issuesPath(owner, name),
      IssueQueries.issues(query) ++ PagingQuery.window(params),
    )

  private def getRequest(owner: Owner, name: RepoName, number: IssueNumber): CodebergRequest =
    CodebergRequest.read(GetOperation, IssueRequests.issuePath(owner, name, number), Nil)

  private def createRequest(owner: Owner, name: RepoName, command: CreateIssue): CodebergRequest =
    CodebergRequest.write(
      CreateOperation,
      HttpMethod.Post,
      IssueRequests.issuesPath(owner, name),
      CreateIssueOptionDto.render(command),
    )

  private def editRequest(
      owner: Owner,
      name: RepoName,
      number: IssueNumber,
      command: EditIssue,
  ): CodebergRequest =
    CodebergRequest.write(
      EditOperation,
      HttpMethod.Patch,
      IssueRequests.issuePath(owner, name, number),
      EditIssueOptionDto.render(command),
    )

  private def listCommentsRequest(
      owner: Owner,
      name: RepoName,
      number: IssueNumber,
      query: CommentQuery,
  ): CodebergRequest =
    CodebergRequest.read(
      ListCommentsOperation,
      IssueRequests.issuePath(owner, name, number) :+ "comments",
      IssueQueries.comments(query),
    )

  private def createCommentRequest(
      owner: Owner,
      name: RepoName,
      number: IssueNumber,
      command: CreateComment,
  ): CodebergRequest =
    CodebergRequest.write(
      CreateCommentOperation,
      HttpMethod.Post,
      IssueRequests.issuePath(owner, name, number) :+ "comments",
      CreateIssueCommentOptionDto.render(command),
    )

  private def listLabelsRequest(owner: Owner, name: RepoName, params: PageParams): CodebergRequest =
    CodebergRequest.read(ListLabelsOperation, IssueRequests.labelsPath(owner, name), PagingQuery.window(params))

  private def createLabelRequest(owner: Owner, name: RepoName, command: CreateLabel): CodebergRequest =
    LabelScopeRequests.create(CreateLabelOperation, IssueRequests.labelsPath(owner, name), command)

  private def listMilestonesRequest(
      owner: Owner,
      name: RepoName,
      state: StateFilter,
      params: PageParams,
  ): CodebergRequest =
    CodebergRequest.read(
      ListMilestonesOperation,
      IssueRequests.milestonesPath(owner, name),
      IssueQueries.milestones(state) ++ PagingQuery.window(params),
    )

  private def getMilestoneRequest(owner: Owner, name: RepoName, id: MilestoneId): CodebergRequest =
    CodebergRequest.read(GetMilestoneOperation, IssueRequests.milestonesPath(owner, name) :+ id.value.toString, Nil)
