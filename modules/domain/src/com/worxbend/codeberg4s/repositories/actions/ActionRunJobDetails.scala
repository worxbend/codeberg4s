package com.worxbend.codeberg4s.repositories.actions

import java.time.Instant

/** One step inside a single workflow job's execution — Forgejo's `ActionRunJobStep`.
  *
  * Returned inside [[ActionRunJobDetails.steps]] by `GET /repos/{owner}/{repo}/actions/jobs/{job_id}`. Forgejo always
  * places `"Set up job"` at `number = 0` and `"Complete job"` at the tail, with the workflow's declared steps in
  * between. [[number]] is the value accepted by the job-logs `?step=` filter ([[JobStepNumber]]).
  *
  * @param number
  *   zero-based step index in the job's execution list
  * @param name
  *   step name (`"Set up job"`, `"Complete job"`, or the workflow YAML `name:`)
  * @param status
  *   step lifecycle status; absent when the instance sent a value outside [[ActionStatus]]
  * @param startedAt
  *   when the step started, if it has started
  * @param stoppedAt
  *   when the step finished, if it has stopped
  */
final case class ActionRunJobStep private[codeberg4s] (
    number: JobStepNumber,
    name: Option[String],
    status: Option[ActionStatus],
    startedAt: Option[Instant],
    stoppedAt: Option[Instant],
)

/** A single workflow job returned by `GET /repos/{owner}/{repo}/actions/jobs/{job_id}`, carrying the single-job fields
  * (`html_url` and `steps`) alongside the core [[ActionRunJob]] metadata.
  *
  * Separated from [[ActionRunJob]] on the `0.1.x` line to preserve binary compatibility with `0.1.1` (whose
  * `ActionRunJob` case class predates Forgejo 17's single-job endpoint). A job that has never been picked up by a
  * runner arrives with `steps` empty.
  *
  * @param job
  *   the core job metadata shared with the job listing endpoints
  * @param htmlUrl
  *   browser URL for viewing the job, when the instance includes it
  * @param steps
  *   ordered execution steps (`number = 0` is `"Set up job"`, tail is `"Complete job"`), empty if not yet started
  */
final case class ActionRunJobDetails private[codeberg4s] (
    job: ActionRunJob,
    htmlUrl: Option[String],
    steps: Vector[ActionRunJobStep],
)
