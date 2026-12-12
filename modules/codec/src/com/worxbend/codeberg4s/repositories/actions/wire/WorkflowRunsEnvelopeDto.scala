package com.worxbend.codeberg4s.repositories.actions.wire

import com.worxbend.codeberg4s.codec.JsonDecoder

/** The wrapper the run and task listings put around their results.
  *
  * ==Two of this group's listings are not arrays==
  *
  * `GET /repos/{owner}/{repo}/actions/runs` and `GET /repos/{owner}/{repo}/actions/tasks` return
  * `{"total_count": n, "workflow_runs": [...]}` — `ListActionRunResponse` and `ActionTaskResponse` in
  * `spec/swagger.v1.json`, two definitions with identical shapes and different element types. Every other listing in
  * this group returns the bare array the rest of the API returns, which is exactly the trap
  * [[com.worxbend.codeberg4s.wire.SearchEnvelopeDto]] documents for `/repos/search`: an endpoint that looks like the
  * ones that work and is not.
  *
  * The key is `workflow_runs` in both, including the one whose elements are tasks. That is Forgejo's spelling, not a
  * transcription error.
  *
  * ==How `total_count` is used==
  *
  * [[com.worxbend.codeberg4s.core.ApiPipeline.callEnvelopePage]] and
  * [[com.worxbend.codeberg4s.core.Pages]].fromEnvelope give `X-Total-Count` precedence when present, and fall back to
  * this field when headers are absent. The two should agree; nothing forces them to, and this fallback ensures
  * [[com.worxbend.codeberg4s.paging.Page.totalCount]] and next-page synthesis still work when an instance or proxy
  * omits paging headers.
  *
  * @param totalCount
  *   how many items the whole collection holds, as the body reports it
  * @param entries
  *   the results; empty when `workflow_runs` is absent, `null`, or not an array
  */
final case class WorkflowRunsEnvelopeDto[+A](totalCount: Option[Long], entries: Vector[A])

object WorkflowRunsEnvelopeDto:

  /** The key both listings put their results under, whatever those results are. */
  val EntriesKey: String = "workflow_runs"

  /** Reads the envelope around any element type that already has a reader.
    *
    * Elements are decoded one at a time, so an element that fails fails the whole envelope — the same contract a bare
    * list body has. Original member indexes are reported below `workflow_runs`, including checked DTO child paths.
    */
  given [A](using JsonDecoder[A]): JsonDecoder[WorkflowRunsEnvelopeDto[A]] =
    JsonDecoder.envelopeOf[A, WorkflowRunsEnvelopeDto[A]](EntriesKey)((fields, decoded) =>
      WorkflowRunsEnvelopeDto(totalCount = fields.number("total_count"), entries = decoded)
    )
