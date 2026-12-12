package com.worxbend.codeberg4s.repositories.actions.wire

import com.worxbend.codeberg4s.repositories.actions.{
  ActionRunQuery,
  ActionTaskQuery,
  ArtifactQuery,
  JobAttempt,
  RunnerLabel,
  RunnerVisibility
}
import com.worxbend.codeberg4s.syntax.discard

import scala.annotation.tailrec
import scala.collection.mutable.Builder

import java.lang.StringBuilder as JStringBuilder

/** The query strings this group's endpoints send.
  *
  * Rendering lives beside the DTOs rather than in the API class for the reason
  * [[com.worxbend.codeberg4s.issues.wire.IssueQueries]] gives: `head_sha`, `workflow_id`, `run_number` and `visible`
  * are wire spellings, and rule 4 of [[com.worxbend.codeberg4s.codec.WireConventions]] says a wire spelling is written
  * exactly once. It also means the shape of a request can be asserted on directly, without a stub backend.
  *
  * '''Only parameters the caller set are emitted''', with one deliberate exception: [[runners]] always states the
  * visibility it wants, so that what a listing contains is a property of the request rather than of the Forgejo version
  * answering it.
  *
  * ==Arrays are repeated keys==
  *
  * `event` and `status` on the run listing, and `status` on the task listing, are declared `type: array` in
  * `spec/swagger.v1.json`. They are therefore emitted as one key per value — `?status=failure&status=cancelled` — and
  * not as a comma-joined string. That is why [[com.worxbend.codeberg4s.core.CodebergRequest.query]] is a list of pairs
  * and not a map. `labels` on the job search is the exception: the spec declares it `type: string`, and Forgejo splits
  * it on commas itself, which is what [[com.worxbend.codeberg4s.repositories.actions.RunnerLabel]] rejects a comma for.
  */
private[codeberg4s] object ActionQueries:

  private val StatusKey: String = "status"

  /** The filters of the run listing, in the order the spec declares them. */
  def runs(query: ActionRunQuery): List[(String, String)] =
    val builder    = List.newBuilder[(String, String)]
    appendRepeated(builder, "event", query.events)(identity)
    appendRepeated(builder, StatusKey, query.statuses)(_.wireValue)
    query.runNumber.foreach(number    => builder.addOne("run_number" -> number.toString).discard)
    query.headSha.foreach(sha         => builder.addOne("head_sha" -> sha.value).discard)
    query.ref.foreach(reference       => builder.addOne("ref" -> reference).discard)
    query.workflowId.foreach(workflow => builder.addOne("workflow_id" -> workflow.value).discard)
    builder.result()

  /** The filter of the task listing. */
  def tasks(query: ActionTaskQuery): List[(String, String)] =
    val builder = List.newBuilder[(String, String)]
    appendRepeated(builder, StatusKey, query.statuses)(_.wireValue)
    builder.result()

  /** The filter both artifact listings take. */
  def artifacts(query: ArtifactQuery): List[(String, String)] =
    query.name match
      case Some(name) => List("name" -> name)
      case None       => Nil

  /** The `visible` parameter of the runner listing. Always emitted; see the object note. */
  def runners(visibility: RunnerVisibility): List[(String, String)] =
    List("visible" -> visibility.wireValue)

  /** The `labels` parameter of the job search, comma-joined because the spec declares it as one string.
    *
    * Empty when the caller named no labels, which asks for every job rather than for none.
    */
  def runnerJobs(labels: Vector[RunnerLabel]): List[(String, String)] =
    labels.size match
      case 0 => Nil
      case 1 => List("labels" -> labels(0).value)
      case _ =>
        val joined                          = JStringBuilder()
        joined.append(labels(0).value).discard
        @tailrec def loop(index: Int): Unit =
          if index < labels.size then
            joined.append(',').append(labels(index).value).discard
            loop(index + 1)
        loop(1)
        List("labels" -> joined.toString)

  /** The `attempt` parameter of the job-logs endpoint.
    *
    * Empty when the caller named no attempt, which is how the endpoint is asked for the latest one — see
    * [[com.worxbend.codeberg4s.repositories.actions.JobAttempt]] for why that is not spelled `attempt=0`.
    */
  def jobLogs(attempt: Option[JobAttempt]): List[(String, String)] =
    attempt match
      case Some(value) => List("attempt" -> value.value.toString)
      case None        => Nil

  private def appendRepeated[A](
      builder: Builder[(String, String), List[(String, String)]],
      key: String,
      values: Vector[A],
  )(render: A => String): Unit =
    @tailrec def loop(index: Int): Unit =
      if index < values.size then
        builder.addOne(key -> render(values(index))).discard
        loop(index + 1)
    loop(0)
