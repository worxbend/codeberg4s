package com.worxbend.codeberg4s.repositories.gitdata.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, NestedMembers, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.repositories.gitdata.CommitComparison
import com.worxbend.codeberg4s.repositories.wire.{CommitAffectedFileDto, CommitDto}

/** Forgejo's `Compare` model — three keys, all of them arrays or counts.
  *
  * '''Derived from `spec/swagger.v1.json`, not from a capture.''' Both nested arrays are the repository wave's models:
  * `commits` holds the same `Commit` objects the commit listing returns and `files` the same `CommitAffectedFiles`.
  *
  * @param totalCommits
  *   the `total_commits` key: the instance's count of the whole difference, which is not `commits.size` when the
  *   comparison was truncated
  * @param commits
  *   the `commits` key
  * @param files
  *   the `files` key
  */
final case class CompareDto(
    totalCommits: Option[Long],
    commits: Vector[CommitDto],
    files: Vector[CommitAffectedFileDto],
) extends WireModel[CommitComparison]:

  /** Converts to the domain, reporting failure paths relative to `at`.
    *
    * Demands nothing of its own — comparing a ref with itself is a legitimate request whose answer is empty. A failure
    * inside either array is reported at that element's own index.
    */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, CommitComparison] =
    for
      history <- WireModel.allField(at, CompareDto.CommitsKey, commits)
      changed <- WireModel.allField(at, CompareDto.FilesKey, files)
    yield CommitComparison(totalCommits = totalCommits.getOrElse(0L), commits = history, files = changed)

object CompareDto:

  private val CommitsKey: String = "commits"
  private val FilesKey: String   = "files"

  /** Validates only consumed array members, including embedded DTOs, before lenient projection. */
  private[codeberg4s] def validateMembers(fields: JsonFields, at: JsonPath): Either[DecodeFailure, Unit] =
    NestedMembers.objects(fields, at, CommitsKey)(CommitDto.validateMembers) match
      case Right(_) => NestedMembers.objectArray(fields, at, FilesKey)
      case left     => left

  /** Reads a `Compare` object. */
  given JsonDecoder[CompareDto] =
    JsonDecoder.checkedObjectOf(fromFields)(validateMembers)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): CompareDto =
    CompareDto(
      totalCommits = fields.number("total_commits"),
      commits      = fields.mapObjects(CommitsKey)(CommitDto.fromFields),
      files        = fields.mapObjects(FilesKey)(CommitAffectedFileDto.fromFields),
    )
