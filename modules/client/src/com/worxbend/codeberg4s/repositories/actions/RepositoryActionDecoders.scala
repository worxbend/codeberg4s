package com.worxbend.codeberg4s.repositories.actions

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.client.{PlainText, WireDecode}
import com.worxbend.codeberg4s.codec.{Json, JsonDecoder, WireModel}
import com.worxbend.codeberg4s.core.{Decode, ListEnvelope}
import com.worxbend.codeberg4s.repositories.actions.wire.{
  ActionArtifactDto,
  ActionRunDto,
  ActionTaskDto,
  DispatchedWorkflowRunDto,
  WorkflowRunsEnvelopeDto
}

/** Every response shape [[RepositoryActionApi]] can receive, decoded once and shared.
  *
  * The instances are stateless and immutable, so they are built as `val`s rather than per call, exactly as
  * [[com.worxbend.codeberg4s.repositories.RepositoryDecoders]] does.
  *
  * ==Three envelope shapes, and one of them is not JSON==
  *
  * Most listings here are the bare JSON array the rest of the API returns. The run and task listings are not: they wrap
  * their results in `{"total_count", "workflow_runs"}` — see
  * [[com.worxbend.codeberg4s.repositories.actions.wire.WorkflowRunsEnvelopeDto]] — which is why their elements are
  * reported at `$.workflow_runs[n]` and not at `$[n]`. And the job-logs endpoint answers plain text, so it is read by
  * [[com.worxbend.codeberg4s.client.PlainText]] and never by a JSON parser.
  */
private[actions] object RepositoryActionDecoders:

  /** Where the elements of a `{"total_count", "workflow_runs"}` envelope sit, so a bad element reports
    * `$.workflow_runs[n]...`.
    */
  private val EntriesPath: JsonPath =
    JsonPath.Root.field(WorkflowRunsEnvelopeDto.EntriesKey)

  /** One artifact object. */
  val artifact: Decode[ActionArtifact] =
    WireDecode.model(Json.decoder[ActionArtifactDto])

  /** A bare array of artifact objects, as both artifact listings return it. */
  val artifacts: Decode[Vector[ActionArtifact]] =
    WireDecode.vector(Json.decoder[Vector[ActionArtifactDto]])

  /** One run object. */
  val run: Decode[ActionRun] =
    WireDecode.model(Json.decoder[ActionRunDto])

  /** The `{"total_count", "workflow_runs"}` envelope the run listing returns: its runs, and the body's own
    * `total_count`, which stands in for `X-Total-Count` when the instance omits that header.
    */
  val runs: Decode[ListEnvelope[ActionRun]] =
    workflowEnvelope[ActionRunDto, ActionRun]

  /** The same envelope as [[runs]], carrying tasks. The key is `workflow_runs` there too; see the envelope's note. */
  val tasks: Decode[ListEnvelope[ActionTask]] =
    workflowEnvelope[ActionTaskDto, ActionTask]

  private def workflowEnvelope[D <: WireModel[A], A](using JsonDecoder[D]): Decode[ListEnvelope[A]] =
    WireDecode.single(Json.decoder[WorkflowRunsEnvelopeDto[D]]): dto =>
      WireModel
        .all(EntriesPath, dto.entries)
        .map(items => ListEnvelope(items, ListEnvelope.countOf(dto.totalCount)))

  /** Every shape the organisation and account Actions surfaces answer too, decoded by [[ActionDecoders]].
    *
    * These are re-exported rather than re-derived so that this object stays the one decoder table
    * [[RepositoryActionApi]] reads, while the definitions — including the
    * [[com.worxbend.codeberg4s.core.Decode.sensitive]] marking on the credential-carrying registeredRunner — exist
    * once.
    */
  export ActionDecoders.{jobs, registeredRunner, runner, runners, secrets, variable, variables}

  /** The dispatch acknowledgement, which is present only when the request asked for it.
    *
    * The endpoint answers `204` with nothing unless `return_run_info` was set. How a blank or malformed body is read is
    * [[com.worxbend.codeberg4s.client.WireDecode.optional]].
    */
  val dispatchedRun: Decode[Option[DispatchedWorkflowRun]] =
    WireDecode.optional(WireDecode.single(Json.decoder[DispatchedWorkflowRunDto])(_.toDomain))

  /** A job's log, exactly as the instance sent it.
    *
    * Never parsed. `GET /repos/{owner}/{repo}/actions/jobs/{job_id}/logs` produces `text/plain`, and running a log
    * through a JSON parser would turn a perfectly good response into a decoding failure — see
    * [[com.worxbend.codeberg4s.client.PlainText]].
    */
  val jobLog: Decode[String] =
    PlainText.decoder
