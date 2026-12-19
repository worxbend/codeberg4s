package com.worxbend.codeberg4s.pulls.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, NestedMembers, Timestamps, Wire, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.issues.wire.{IssueDto, LabelDto, MilestoneDto}
import com.worxbend.codeberg4s.pulls.{PullRequest, PullRequestNumber, PullRequestState}
import com.worxbend.codeberg4s.repositories.CommitSha
import com.worxbend.codeberg4s.users.wire.UserDto

/** Forgejo's `PullRequest` model, field for field.
  *
  * Every key observed across the five pull requests in the golden fixtures — `golden/pull/single-open.json`,
  * `single-merged.json`, `list-all.json` and `list-closed.json` — is represented, except one:
  *
  *   - `requested_reviewers_teams` is an array of Forgejo's `Team` model. It is `[]` on every fixture, this DTO does
  *     not decode it, and [[com.worxbend.codeberg4s.codec.JsonFields]] ignores the key.
  *
  * The represented keys include the two the domain does not model (`pin_order`, `flow`) and the one it folds away
  * (`assignee`). Keeping them costs nothing and means the DTO can be diffed against a captured payload with a short
  * exception list. See [[com.worxbend.codeberg4s.pulls.PullRequest]] for why each is dropped in conversion.
  *
  * ==Nulls==
  *
  * Measured on these fixtures rather than assumed. `assignee`, `assignees`, `milestone`, `due_date` and `closed_at` are
  * JSON `null` on the open pull request; `merged_at`, `merge_commit_sha` and `merged_by` are `null` on every pull
  * request that is not merged; and `assignees` is declared `type: array` while arriving as `null`, which a derived
  * codec aborts on. Hence the hand-written reader over [[com.worxbend.codeberg4s.codec.JsonFields]], where a null array
  * is an empty `Vector`.
  *
  * ==The one place the endpoints disagree==
  *
  * `merged_by` is a populated `User` on `golden/pull/single-merged.json` and `null` on the '''same''' pull request in
  * `golden/pull/list-closed.json`, which carries `merged: true`, a `merged_at` and a `merge_commit_sha` beside it. The
  * listing endpoint does not resolve the merging account. That measurement is why
  * [[com.worxbend.codeberg4s.pulls.PullRequestState.Merged]] keeps its three fields optional.
  */
final case class PullRequestDto(
    id: Option[Long],
    number: Option[Long],
    title: Option[String],
    body: Option[String],
    state: Option[String],
    draft: Option[Boolean],
    user: Option[UserDto],
    assignee: Option[UserDto],
    assignees: Vector[UserDto],
    requestedReviewers: Vector[UserDto],
    labels: Vector[LabelDto],
    milestone: Option[MilestoneDto],
    base: Option[PullRequestBranchDto],
    head: Option[PullRequestBranchDto],
    mergeBase: Option[String],
    mergeable: Option[Boolean],
    merged: Option[Boolean],
    mergedAt: Option[String],
    mergeCommitSha: Option[String],
    mergedBy: Option[UserDto],
    allowMaintainerEdit: Option[Boolean],
    isLocked: Option[Boolean],
    comments: Option[Long],
    reviewComments: Option[Long],
    additions: Option[Long],
    deletions: Option[Long],
    changedFiles: Option[Long],
    htmlUrl: Option[String],
    url: Option[String],
    diffUrl: Option[String],
    patchUrl: Option[String],
    dueDate: Option[String],
    closedAt: Option[String],
    createdAt: Option[String],
    updatedAt: Option[String],
    pinOrder: Option[Long],
    flow: Option[Long],
) extends WireModel[PullRequest]:

  /** Converts to the domain, reporting failure paths relative to `at`.
    *
    * Four things are required, because without them there is no pull request to speak of: `id`, `number`, `title` and
    * `state`. `number` goes through [[com.worxbend.codeberg4s.pulls.PullRequestNumber.from]] because it is what every
    * other endpoint in this group takes as its argument, and `state` is required because
    * [[com.worxbend.codeberg4s.pulls.PullRequestState]] has no case for "unknown", by design.
    *
    * '''`state`, `merged`, `merged_at`, `merge_commit_sha`, `merged_by` and `closed_at` all collapse into one value''',
    * and none of them survives as a field. That fold is the whole reason the domain model cannot express "open and
    * merged" or "merged without a merge"; [[com.worxbend.codeberg4s.pulls.PullRequestState.from]] performs it, and
    * checks the merge evidence before `state` because a merged pull request reports `state: "closed"`.
    *
    * Everything else is optional or defaulted: the counts absent become `0`, the flags become `false`, and the three
    * arrays become empty. A failure inside `user`, `assignees`, `requested_reviewers`, `labels`, `milestone`, `base` or
    * `head` is reported at that nested path — `$.head.repo.owner.login`, not `$` — while `merge_base`,
    * `merge_commit_sha` and each branch's `sha` fail at their own path if they are present and not hexadecimal.
    */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, PullRequest] =
    for
      identifier <- Wire.required(at, "id", id)
      index      <- Wire.validated(at, "number", number)(PullRequestNumber.from)
      headline   <- Wire.required(at, "title", title)
      author     <- Wire.nestedModel(at, "user", user)
      merger     <- Wire.nestedModel(at, "merged_by", mergedBy)
      mergeSha   <- Wire.optional(at, "merge_commit_sha", mergeCommitSha)(CommitSha.from)
      ancestor   <- Wire.optional(at, "merge_base", mergeBase)(CommitSha.from)
      lifecycle  <- Wire.validated(at, "state", state)(value =>
                      PullRequestState.from(
                        state       = value,
                        merged      = merged.getOrElse(false),
                        mergedAt    = Timestamps.parseOptional(mergedAt),
                        mergedBy    = merger,
                        mergeCommit = mergeSha,
                        closedAt    = Timestamps.parseOptional(closedAt),
                      )
                    )
      assigned   <- WireModel.allField(at, IssueDto.AssigneesKey, assignees)
      reviewers  <- WireModel.allField(at, PullRequestDto.RequestedReviewersKey, requestedReviewers)
      attached   <- WireModel.allField(at, IssueDto.LabelsKey, labels)
      target     <- Wire.nestedModel(at, "milestone", milestone)
      into       <- Wire.nestedModel(at, "base", base)
      from       <- Wire.nestedModel(at, "head", head)
    yield PullRequest(
      id                   = identifier,
      number               = index,
      title                = headline,
      body                 = body,
      state                = lifecycle,
      isDraft              = draft.getOrElse(false),
      author               = author,
      assignees            = assigned,
      requestedReviewers   = reviewers,
      labels               = attached,
      milestone            = target,
      base                 = into,
      head                 = from,
      mergeBase            = ancestor,
      isMergeable          = mergeable,
      allowsMaintainerEdit = allowMaintainerEdit.getOrElse(false),
      isLocked             = isLocked.getOrElse(false),
      commentCount         = comments.getOrElse(0L),
      reviewCommentCount   = reviewComments.getOrElse(0L),
      additions            = additions.getOrElse(0L),
      deletions            = deletions.getOrElse(0L),
      changedFileCount     = changedFiles.getOrElse(0L),
      htmlUrl              = htmlUrl,
      url                  = url,
      diffUrl              = diffUrl,
      patchUrl             = patchUrl,
      dueDate              = Timestamps.parseOptional(dueDate),
      createdAt            = Timestamps.parseOptional(createdAt),
      updatedAt            = Timestamps.parseOptional(updatedAt),
    )

object PullRequestDto:

  private val RequestedReviewersKey: String = "requested_reviewers"

  /** Validates only consumed array members, including embedded DTOs, before lenient projection. */
  private[codeberg4s] def validateMembers(fields: JsonFields, at: JsonPath): Either[DecodeFailure, Unit] =
    NestedMembers.objectArrays(fields, at, IssueDto.AssigneesKey, RequestedReviewersKey) match
      case Right(_) => NestedMembers.objectArray(fields, at, IssueDto.LabelsKey)
      case left     => left

  /** Reads a `PullRequest` object. Absent and `null` are the same thing for every field; see
    * [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[PullRequestDto] =
    JsonDecoder.checkedObjectOf(fromFields)(validateMembers)

  /** Projects an already-decoded object, reusing the `fromFields` of every model it embeds so that no field spelling is
    * written twice.
    */
  def fromFields(fields: JsonFields): PullRequestDto =
    IssueDto.projectCommonFields(fields):
      (id, number, title, body, state, user, assignee, assignees, labels, milestone) =>
        PullRequestDto(
          id                  = id,
          number              = number,
          title               = title,
          body                = body,
          state               = state,
          draft               = fields.boolean("draft"),
          user                = user,
          assignee            = assignee,
          assignees           = assignees,
          requestedReviewers  = fields.mapObjects(RequestedReviewersKey)(UserDto.fromFields),
          labels              = labels,
          milestone           = milestone,
          base                = fields.nested("base").map(PullRequestBranchDto.fromFields),
          head                = fields.nested("head").map(PullRequestBranchDto.fromFields),
          mergeBase           = fields.text("merge_base"),
          mergeable           = fields.boolean("mergeable"),
          merged              = fields.boolean("merged"),
          mergedAt            = fields.text("merged_at"),
          mergeCommitSha      = fields.text("merge_commit_sha"),
          mergedBy            = fields.nested("merged_by").map(UserDto.fromFields),
          allowMaintainerEdit = fields.boolean("allow_maintainer_edit"),
          isLocked            = fields.boolean("is_locked"),
          comments            = fields.number("comments"),
          reviewComments      = fields.number("review_comments"),
          additions           = fields.number("additions"),
          deletions           = fields.number("deletions"),
          changedFiles        = fields.number("changed_files"),
          htmlUrl             = fields.text("html_url"),
          url                 = fields.text("url"),
          diffUrl             = fields.text("diff_url"),
          patchUrl            = fields.text("patch_url"),
          dueDate             = fields.text("due_date"),
          closedAt            = fields.text("closed_at"),
          createdAt           = fields.text("created_at"),
          updatedAt           = fields.text("updated_at"),
          pinOrder            = fields.number("pin_order"),
          flow                = fields.number("flow"),
        )
