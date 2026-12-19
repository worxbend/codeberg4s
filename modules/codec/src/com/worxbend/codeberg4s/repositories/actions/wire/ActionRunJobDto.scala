package com.worxbend.codeberg4s.repositories.actions.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{JsonDecoder, JsonFields, NestedMembers, Wire, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.repositories.actions.{ActionRunJob, JobAttempt, JobId}

/** Forgejo's `ActionRunJob` model, field for field.
  *
  * '''Derived from the spec, not from a capture'''; see [[ActionArtifactDto]].
  *
  * This base listing model carries no timestamps at all — not a creation time, not a start time — which is why nothing
  * here goes through [[com.worxbend.codeberg4s.codec.Timestamps]]. On the `0.1.x` line, Forgejo 17's single-job
  * `html_url` and timestamped `steps` live on [[ActionRunJobDetailsDto]] / [[ActionRunJobStepDto]] instead so the
  * published `ActionRunJob` case class stays binary-compatible; callers needing job-level timing on listings still read
  * the run it belongs to, or the task listing.
  */
final case class ActionRunJobDto(
    id: Option[Long],
    name: Option[String],
    runId: Option[Long],
    status: Option[String],
    needs: Vector[String],
    runsOn: Vector[String],
    attempt: Option[Long],
    taskId: Option[Long],
    handle: Option[String],
    ownerId: Option[Long],
    repoId: Option[Long],
) extends WireModel[ActionRunJob]:

  /** Converts to the domain, reporting failure paths relative to `at`.
    *
    * Only `id` is required: it is what the job-logs endpoint takes. `needs` and `runs_on` are declared as arrays and
    * are read as such, which — per `docs/HAZARDS.md` §1 — means a JSON `null` in either position becomes an empty
    * `Vector` rather than aborting the read.
    *
    * `attempt` goes through [[com.worxbend.codeberg4s.repositories.actions.JobAttempt]] and is dropped when it is not a
    * positive number, because `0` would be a value the logs endpoint rejects. `owner_id` and `repo_id` are dropped when
    * they are `0`, which is Forgejo's spelling of "not this kind of owner" — see
    * [[com.worxbend.codeberg4s.repositories.actions.wire.ActionWire.identifier]].
    */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, ActionRunJob] =
    Wire
      .validated(at, "id", id)(JobId.from)
      .map: identifier =>
        ActionRunJob(
          id      = identifier,
          name    = name,
          runId   = ActionWire.run(runId),
          status  = ActionWire.status(status),
          needs   = needs,
          runsOn  = runsOn,
          attempt = attempt.flatMap(value => JobAttempt.from(value).toOption),
          taskId  = ActionWire.identifier(taskId),
          handle  = handle,
          ownerId = ActionWire.identifier(ownerId),
          repoId  = ActionWire.identifier(repoId),
        )

object ActionRunJobDto:

  /** Validates only consumed array members before lenient projection. */
  private[codeberg4s] def validateMembers(fields: JsonFields, at: JsonPath): Either[DecodeFailure, Unit] =
    NestedMembers.stringArrays(fields, at, "needs", "runs_on")

  /** Reads an `ActionRunJob` object. Absent and `null` are the same thing for every field; see
    * [[com.worxbend.codeberg4s.codec.JsonFields]].
    */
  given JsonDecoder[ActionRunJobDto] =
    JsonDecoder.checkedObjectOf(fromFields)(validateMembers)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): ActionRunJobDto =
    ActionRunJobDto(
      id      = fields.number("id"),
      name    = fields.text("name"),
      runId   = fields.number("run_id"),
      status  = fields.text("status"),
      needs   = fields.texts("needs"),
      runsOn  = fields.texts("runs_on"),
      attempt = fields.number("attempt"),
      taskId  = fields.number("task_id"),
      handle  = fields.text("handle"),
      ownerId = fields.number("owner_id"),
      repoId  = fields.number("repo_id"),
    )
