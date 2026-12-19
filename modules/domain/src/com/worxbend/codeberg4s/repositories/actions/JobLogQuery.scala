package com.worxbend.codeberg4s.repositories.actions

import com.worxbend.codeberg4s.{ValidationError, WireVocabulary}

/** Zero-based step index accepted by the `?step=` query parameter of
  * `GET /repos/{owner}/{repo}/actions/jobs/{job_id}/logs`.
  *
  * Matches [[ActionRunJobStep.number]]: `0` is `"Set up job"`, `1..N` are the workflow's steps, and the final index is
  * `"Complete job"`. Negative numbers are rejected before any request is built.
  */
opaque type JobStepNumber = Long

object JobStepNumber:

  /** Parses a step number, accepting `0` and positive integers. */
  def from(value: Long): Either[ValidationError, JobStepNumber] =
    if value < 0L then Left(ValidationError("jobStepNumber", "must not be negative"))
    else Right(value)

  extension (step: JobStepNumber)

    /** The zero-based step number as a `Long`. */
    def value: Long = step

/** Response shape for `GET /repos/{owner}/{repo}/actions/jobs/{job_id}/logs` — Forgejo's `?format=` enum. */
enum JobLogFormat:

  /** Plaintext lines (`text/plain`), Forgejo's default. */
  case Text

  /** Newline-delimited JSON (`application/x-ndjson`), one `{"time":"...","content":"..."}` object per line. */
  case Ndjson

object JobLogFormat:

  private val parseWire: String => Option[JobLogFormat] =
    WireVocabulary.closedParser(values)(_.wireValue)

  /** Parses Forgejo's lowercase spelling, case-insensitively and trimming. */
  def parse(value: String): Option[JobLogFormat] =
    parseWire(value)

  extension (format: JobLogFormat)

    /** The lowercase spelling Forgejo expects in `format`. */
    def wireValue: String =
      format match
        case Text   => "text"
        case Ndjson => "ndjson"

/** Optional filters for `GET /repos/{owner}/{repo}/actions/jobs/{job_id}/logs`.
  *
  * Every field is optional; only fields explicitly set are emitted on the query string. Setting [[query]] or
  * [[JobLogFormat.Ndjson]] disables server-side HTTP `Range` support on Forgejo because the filtered output length is
  * not known ahead of time.
  *
  * @param attempt
  *   one-based job execution attempt; `None` fetches the latest attempt
  * @param step
  *   zero-based step number from [[ActionRunJobStep.number]] to restrict the log to one step
  * @param query
  *   plain substring filter (`q`) matched against each line's content after its timestamp
  * @param caseInsensitive
  *   case-insensitive match flag (`qi`); only meaningful when [[query]] is set
  * @param format
  *   response shape (`text` or `ndjson`); `None` lets the server default to `text`
  */
final case class JobLogQuery(
    attempt: Option[JobAttempt],
    step: Option[JobStepNumber],
    query: Option[String],
    caseInsensitive: Option[Boolean],
    format: Option[JobLogFormat],
):

  /** Restricts the log to a specific one-based execution attempt. */
  def forAttempt(value: JobAttempt): JobLogQuery = copy(attempt = Some(value))

  /** Restricts the log to a single step index. */
  def forStep(value: JobStepNumber): JobLogQuery = copy(step = Some(value))

  /** Filters lines by a plain substring (`q`). */
  def matching(substring: String): JobLogQuery = copy(query = Some(substring))

  /** Sets the case-insensitive matching flag (`qi`). */
  def withCaseInsensitive(enabled: Boolean): JobLogQuery = copy(caseInsensitive = Some(enabled))

  /** Requests case-insensitive substring matching (`qi=true`). */
  def ignoringCase: JobLogQuery = withCaseInsensitive(true)

  /** Requests case-sensitive substring matching (`qi=false`). */
  def matchingCase: JobLogQuery = withCaseInsensitive(false)

  /** Sets the response format (`text` or `ndjson`). */
  def asFormat(value: JobLogFormat): JobLogQuery = copy(format = Some(value))

  /** Requests NDJSON log lines (`format=ndjson`). */
  def asNdjson: JobLogQuery = asFormat(JobLogFormat.Ndjson)

  /** Requests plaintext log lines (`format=text`). */
  def asText: JobLogQuery = asFormat(JobLogFormat.Text)

object JobLogQuery:

  /** No query parameters — fetches the latest attempt as plaintext. */
  val Empty: JobLogQuery = JobLogQuery(None, None, None, None, None)

  /** Builds a query filtering only by `attempt`. */
  def forAttempt(attempt: Option[JobAttempt]): JobLogQuery = Empty.copy(attempt = attempt)
