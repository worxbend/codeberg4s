package com.worxbend.codeberg4s.quota

import com.worxbend.codeberg4s.codec.PagingQuery
import com.worxbend.codeberg4s.core.{ApiPipeline, CodebergRequest}
import com.worxbend.codeberg4s.paging.{Page, PageParams}
import com.worxbend.codeberg4s.quota.wire.QuotaQueries

import scala.concurrent.Future

/** The five quota requests that user (`/user/quota`) and organisation (`/orgs/{org}/quota`) surfaces share. */
private[codeberg4s] object QuotaScopeRequests:

  def get(pipeline: ApiPipeline[Future], op: String, quotaPath: List[String]): Future[QuotaInfo] =
    pipeline.call(get(op, quotaPath), com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly)(using
      QuotaDecoders.info)

  def check(
      pipeline: ApiPipeline[Future],
      op: String,
      quotaPath: List[String],
      subject: QuotaSubject,
  ): Future[Boolean] =
    pipeline.call(check(op, quotaPath, subject), com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly)(using
      QuotaDecoders.check)

  def artifacts(
      pipeline: ApiPipeline[Future],
      op: String,
      quotaPath: List[String],
      params: PageParams,
  ): Future[Page[QuotaUsedArtifact]] =
    pipeline.callPage(artifacts(op, quotaPath, params), params)(using QuotaDecoders.artifacts)

  def attachments(
      pipeline: ApiPipeline[Future],
      op: String,
      quotaPath: List[String],
      params: PageParams,
  ): Future[Page[QuotaUsedAttachment]] =
    pipeline.callPage(attachments(op, quotaPath, params), params)(using QuotaDecoders.attachments)

  def packages(
      pipeline: ApiPipeline[Future],
      op: String,
      quotaPath: List[String],
      params: PageParams,
  ): Future[Page[QuotaUsedPackage]] =
    pipeline.callPage(packages(op, quotaPath, params), params)(using QuotaDecoders.packages)

  def get(op: String, quotaPath: List[String]): CodebergRequest =
    CodebergRequest.read(op, quotaPath, Nil)

  def check(op: String, quotaPath: List[String], subject: QuotaSubject): CodebergRequest =
    CodebergRequest.read(op, quotaPath :+ "check", QuotaQueries.quotaCheck(subject))

  def artifacts(op: String, quotaPath: List[String], params: PageParams): CodebergRequest =
    CodebergRequest.read(op, quotaPath :+ "artifacts", PagingQuery.window(params))

  def attachments(op: String, quotaPath: List[String], params: PageParams): CodebergRequest =
    CodebergRequest.read(op, quotaPath :+ "attachments", PagingQuery.window(params))

  def packages(op: String, quotaPath: List[String], params: PageParams): CodebergRequest =
    CodebergRequest.read(op, quotaPath :+ "packages", PagingQuery.window(params))
