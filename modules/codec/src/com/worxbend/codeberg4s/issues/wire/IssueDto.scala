package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, NestedMembers, Timestamps, Wire, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.issues.{Issue, IssueNumber}
import com.worxbend.codeberg4s.users.wire.UserDto

/** Forgejo's `Issue` model, field for field.
  *
  * Every key observed across the thirteen issues in the golden fixtures — `golden/issue/single.json`, `list-open.json`,
  * `list-closed.json`, `list-labelled.json` and `search.json` — is represented, except two:
  *
  *   - `assets` is an array of Forgejo's `Attachment` model. It is `[]` on twelve of the thirteen and carries one
  *     attachment on the thirteenth. The model is [[com.worxbend.codeberg4s.issues.IssueAttachment]] (decoded by
  *     [[AttachmentDto]]), but this DTO does not decode `assets`; attachments are read through the dedicated attachment
  *     endpoints.
  *   - `pull_request` is Forgejo's `PullRequestMeta`, which `docs/LEDGER.md` puts in the pull-request wave. Only its
  *     '''presence''' is read, into [[isPullRequest]], because a listing of issues contains pull requests
  *     (`list-labelled.json` is entirely pull requests) and a caller has to be able to tell. The payload itself —
  *     draft, merged, merged_at — is not decoded here.
  *
  * [[com.worxbend.codeberg4s.codec.JsonFields]] ignores keys the DTO does not name, so a payload carrying either still
  * decodes.
  *
  * ==Nulls==
  *
  * `docs/HAZARDS.md` §1 was measured against this exact model: `assignee`, `assignees`, `closed_at`, `due_date` and
  * `milestone` arrive as JSON `null` on the first issue of the first page. `assignees` is declared `type: array` and
  * still arrives as `null`, which a derived codec aborts on — hence the hand-written reader over `JsonFields`, where a
  * null array is an empty `Vector`.
  *
  * `assignee`, the singular field, is kept here and dropped in conversion: it duplicates the first element of
  * `assignees`, and a domain model with both would invite a caller to read one and miss the rest.
  */
final case class IssueDto(
    id: Option[Long],
    number: Option[Long],
    title: Option[String],
    body: Option[String],
    state: Option[String],
    user: Option[UserDto],
    originalAuthor: Option[String],
    originalAuthorId: Option[Long],
    assignee: Option[UserDto],
    assignees: Vector[UserDto],
    labels: Vector[LabelDto],
    milestone: Option[MilestoneDto],
    repository: Option[RepositoryMetaDto],
    comments: Option[Long],
    isLocked: Option[Boolean],
    isPullRequest: Boolean,
    pinOrder: Option[Long],
    ref: Option[String],
    htmlUrl: Option[String],
    url: Option[String],
    dueDate: Option[String],
    closedAt: Option[String],
    createdAt: Option[String],
    updatedAt: Option[String],
) extends WireModel[Issue]:

  /** Converts to the domain, reporting failure paths relative to `at`.
    *
    * Four things are required, because without them there is no issue to speak of: `id`, `number`, `title` and `state`.
    * `number` goes through [[com.worxbend.codeberg4s.issues.IssueNumber.from]] because it is what every other issue
    * endpoint takes as its argument — an issue that cannot address itself would be useless — and `state` is required
    * because [[com.worxbend.codeberg4s.issues.LifecycleState]] has no case for "unknown", by design.
    *
    * `closed_at` is consumed by `state` and does not survive as a field; see
    * [[com.worxbend.codeberg4s.issues.LifecycleState]].
    *
    * Everything else is optional or defaulted. `comments` absent becomes `0`, the flags become `false`, and the two
    * arrays become empty. A failure inside `user`, `assignees`, `labels` or `milestone` is reported at that nested path
    * — `$.labels[1].id`, not `$` — while a `repository` that cannot be turned into a slug is silently dropped, for the
    * reason [[RepositoryMetaDto.toSlug]] gives.
    */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, Issue] =
    for
      identifier <- Wire.required(at, "id", id)
      index      <- Wire.validated(at, "number", number)(IssueNumber.from)
      headline   <- Wire.required(at, "title", title)
      lifecycle  <- MilestoneDto.lifecycleState(at, state, closedAt)
      author     <- Wire.nestedModel(at, "user", user)
      assigned   <- WireModel.allField(at, IssueDto.AssigneesKey, assignees)
      attached   <- WireModel.allField(at, IssueDto.LabelsKey, labels)
      target     <- Wire.nestedModel(at, "milestone", milestone)
    yield Issue(
      id             = identifier,
      number         = index,
      title          = headline,
      body           = body,
      state          = lifecycle,
      author         = author,
      originalAuthor = originalAuthor,
      assignees      = assigned,
      labels         = attached,
      milestone      = target,
      repository     = repository.flatMap(_.toSlug),
      commentCount   = comments.getOrElse(0L),
      isLocked       = isLocked.getOrElse(false),
      isPullRequest  = isPullRequest,
      htmlUrl        = htmlUrl,
      url            = url,
      ref            = ref,
      dueDate        = Timestamps.parseOptional(dueDate),
      createdAt      = Timestamps.parseOptional(createdAt),
      updatedAt      = Timestamps.parseOptional(updatedAt),
    )

object IssueDto:

  private[codeberg4s] val AssigneesKey: String = "assignees"
  private[codeberg4s] val LabelsKey: String    = "labels"

  /** Validates only consumed array members, including embedded DTOs, before lenient projection. */
  private[codeberg4s] def validateMembers(fields: JsonFields, at: JsonPath): Either[DecodeFailure, Unit] =
    NestedMembers.objectArrays(fields, at, AssigneesKey, LabelsKey)

  /** The key whose mere presence marks an issue as a pull request; see the class note. */
  private val PullRequestKey: String = "pull_request"

  /** Reads an `Issue` object. Absent and `null` are the same thing for every field; see
    * [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[IssueDto] =
    JsonDecoder.checkedObjectOf(fromFields)(validateMembers)

  /** Projects an already-decoded object, reusing the `fromFields` of every model it embeds so that no field spelling is
    * written twice.
    */
  def fromFields(fields: JsonFields): IssueDto =
    projectCommonFields(fields): (id, number, title, body, state, user, assignee, assignees, labels, milestone) =>
      IssueDto(
        id               = id,
        number           = number,
        title            = title,
        body             = body,
        state            = state,
        user             = user,
        originalAuthor   = fields.text("original_author"),
        originalAuthorId = fields.number("original_author_id"),
        assignee         = assignee,
        assignees        = assignees,
        labels           = labels,
        milestone        = milestone,
        repository       = fields.nested("repository").map(RepositoryMetaDto.fromFields),
        comments         = fields.number("comments"),
        isLocked         = fields.boolean("is_locked"),
        isPullRequest    = fields.nested(PullRequestKey).isDefined,
        pinOrder         = fields.number("pin_order"),
        ref              = fields.text("ref"),
        htmlUrl          = fields.text("html_url"),
        url              = fields.text("url"),
        dueDate          = fields.text("due_date"),
        closedAt         = fields.text("closed_at"),
        createdAt        = fields.text("created_at"),
        updatedAt        = fields.text("updated_at"),
      )

  /** Shared wire-fields projection for Forgejo fields common to [[IssueDto]] and
    * [[com.worxbend.codeberg4s.pulls.wire.PullRequestDto]].
    */
  private[codeberg4s] def projectCommonFields[D](fields: JsonFields)(
      build: (
          Option[Long],
          Option[Long],
          Option[String],
          Option[String],
          Option[String],
          Option[UserDto],
          Option[UserDto],
          Vector[UserDto],
          Vector[LabelDto],
          Option[MilestoneDto],
      ) => D
  ): D =
    build(
      fields.number("id"),
      fields.number("number"),
      fields.text("title"),
      fields.text("body"),
      fields.text("state"),
      fields.nested("user").map(UserDto.fromFields),
      fields.nested("assignee").map(UserDto.fromFields),
      fields.mapObjects(AssigneesKey)(UserDto.fromFields),
      fields.mapObjects(LabelsKey)(LabelDto.fromFields),
      fields.nested("milestone").map(MilestoneDto.fromFields),
    )
