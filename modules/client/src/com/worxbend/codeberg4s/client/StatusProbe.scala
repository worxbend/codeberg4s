package com.worxbend.codeberg4s.client

import com.worxbend.codeberg4s.core.{ApiPipeline, CodebergRequest, RetryEligibility}

import scala.concurrent.Future

/** The one status-as-answer probe every yes/no endpoint shares: `204` is yes, `404` is no, everything else fails.
  *
  * Several Forgejo `GET`s answer with a status and no body — merged or not, member or not, following or not, starred or
  * not. Written once here so those checks cannot drift, and so a negative answer is a successful call rather than a
  * failure: the `404` reaches telemetry as a response, never as [[com.worxbend.codeberg4s.core.Telemetry.onError]].
  * Retried under [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]] like any other `GET`. Forgejo also
  * answers `404` for a subject that does not exist or that the credentials cannot see, so `false` covers those too;
  * only `401` and `403` stay on the error channel, and a caller reads the subject itself to tell them apart.
  */
private[codeberg4s] object StatusProbe:

  /** The status Forgejo answers a status-only `GET` with when the answer is no. */
  private[codeberg4s] val Absent: Int = 404

  /** Sends `request` and reads its status as a yes or a no; every other failure is raised unchanged. */
  def ask(pipeline: ApiPipeline[Future], request: CodebergRequest): Future[Boolean] =
    pipeline.callStatus(request, RetryEligibility.IdempotentOnly, true):
      case Absent => false
