package com.worxbend.codeberg4s.repositories.actions.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.{ArrayElements, JsonDecoder, JsonFields, NestedMembers, Timestamps, WireModel}
import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.repositories.actions.{ActionRunJobDetails, ActionRunJobStep}

/** Forgejo's `ActionRunJobStep` model — one step inside a single-job response. */
final case class ActionRunJobStepDto(
    number: Option[Long],
    name: Option[String],
    status: Option[String],
    started: Option[String],
    stopped: Option[String],
) extends WireModel[ActionRunJobStep]:

  /** Converts to the domain, requiring a non-negative step `number`. */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, ActionRunJobStep] =
    number match
      case Some(n) if n >= 0L =>
        Right(
          ActionRunJobStep(
            number    = n,
            name      = name,
            status    = ActionWire.status(status),
            startedAt = Timestamps.parseOptional(started),
            stoppedAt = Timestamps.parseOptional(stopped),
          )
        )
      case Some(_)            =>
        Left(DecodeFailure(at.field("number"), "must not be negative"))
      case None               =>
        Left(DecodeFailure(at.field("number"), "missing required field"))

object ActionRunJobStepDto:

  /** Reads an `ActionRunJobStep` object. Absent and `null` are the same thing for every field. */
  given JsonDecoder[ActionRunJobStepDto] =
    JsonFields.reader(fromFields)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): ActionRunJobStepDto =
    ActionRunJobStepDto(
      number  = fields.number("number"),
      name    = fields.text("name"),
      status  = fields.text("status"),
      started = fields.text("started"),
      stopped = fields.text("stopped"),
    )

/** Forgejo's single-job `ActionRunJob` response model, including the `html_url` and `steps` fields added in Forgejo 17. */
final case class ActionRunJobDetailsDto(
    job: ActionRunJobDto,
    htmlUrl: Option[String],
    steps: Vector[ActionRunJobStepDto],
) extends WireModel[ActionRunJobDetails]:

  /** Converts to the domain, preserving per-element failure paths inside `steps`. */
  def toDomainAt(at: JsonPath): Either[DecodeFailure, ActionRunJobDetails] =
    for
      base        <- job.toDomainAt(at)
      domainSteps <- ArrayElements.convert(at.field("steps"), steps)(_.toDomainAt(_))
    yield ActionRunJobDetails(
      job     = base,
      htmlUrl = htmlUrl,
      steps   = domainSteps,
    )

object ActionRunJobDetailsDto:

  /** Validates consumed array members on both the base job and its step list. */
  private[codeberg4s] def validateMembers(fields: JsonFields, at: JsonPath): Either[DecodeFailure, Unit] =
    for
      _ <- ActionRunJobDto.validateMembers(fields, at)
      _ <- NestedMembers.objectArray(fields, at, "steps")
    yield ()

  /** Reads an `ActionRunJob` object with its single-job `html_url` and `steps` fields. */
  given JsonDecoder[ActionRunJobDetailsDto] =
    JsonDecoder.checkedObjectOf(fromFields)(validateMembers)

  /** Projects an already-decoded object. */
  def fromFields(fields: JsonFields): ActionRunJobDetailsDto =
    ActionRunJobDetailsDto(
      job     = ActionRunJobDto.fromFields(fields),
      htmlUrl = fields.text("html_url"),
      steps   = fields.mapObjects("steps")(ActionRunJobStepDto.fromFields),
    )
