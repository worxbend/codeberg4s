package com.worxbend.codeberg4s.repositories.hooks

import com.worxbend.codeberg4s.core.{ApiPipeline, CodebergRequest}
import com.worxbend.codeberg4s.paging.{Page, PageParams}
import com.worxbend.codeberg4s.repositories.hooks.wire.HookOptionDto

import scala.concurrent.Future

/** The webhook CRUD requests that repository, organisation and user hook APIs share.
  *
  * Each function takes the caller's operation id and its scope's `hooks` path prefix and fixes the HTTP method, path
  * segments, query and rendered body in one place.
  */
private[codeberg4s] object WebhookScopeRequests:

  def list(
      pipeline: ApiPipeline[Future],
      op: String,
      hooksPath: List[String],
      params: PageParams,
  ): Future[Page[Webhook]] =
    pipeline.callPage(list(op, hooksPath, params), params)(using WebhookDecoders.webhooks)

  def get(pipeline: ApiPipeline[Future], op: String, hooksPath: List[String], id: HookId): Future[Webhook] =
    pipeline.call(get(op, hooksPath, id), com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly)(using
      WebhookDecoders.webhook)

  def create(
      pipeline: ApiPipeline[Future],
      op: String,
      hooksPath: List[String],
      command: CreateHook,
  ): Future[Webhook] =
    pipeline.call(create(op, hooksPath, command), com.worxbend.codeberg4s.core.RetryEligibility.Never)(using
      WebhookDecoders.webhook)

  def edit(
      pipeline: ApiPipeline[Future],
      op: String,
      hooksPath: List[String],
      id: HookId,
      command: EditHook,
  ): Future[Webhook] =
    pipeline.call(edit(op, hooksPath, id, command), com.worxbend.codeberg4s.core.RetryEligibility.Never)(using
      WebhookDecoders.webhook)

  def delete(pipeline: ApiPipeline[Future], op: String, hooksPath: List[String], id: HookId): Future[Unit] =
    pipeline.callUnit(delete(op, hooksPath, id), com.worxbend.codeberg4s.core.RetryEligibility.AlwaysRetry)

  def list(op: String, hooksPath: List[String], params: PageParams): CodebergRequest =
    CodebergRequest.read(op, hooksPath, com.worxbend.codeberg4s.codec.PagingQuery.window(params))

  def get(op: String, hooksPath: List[String], id: HookId): CodebergRequest =
    CodebergRequest.read(op, hookPath(hooksPath, id), Nil)

  def create(op: String, hooksPath: List[String], command: CreateHook): CodebergRequest =
    CodebergRequest.write(
      op,
      com.worxbend.codeberg4s.HttpMethod.Post,
      hooksPath,
      HookOptionDto.renderCreate(command),
    )

  def edit(op: String, hooksPath: List[String], id: HookId, command: EditHook): CodebergRequest =
    CodebergRequest.write(
      op,
      com.worxbend.codeberg4s.HttpMethod.Patch,
      hookPath(hooksPath, id),
      HookOptionDto.renderEdit(command),
    )

  def delete(op: String, hooksPath: List[String], id: HookId): CodebergRequest =
    CodebergRequest.remove(op, hookPath(hooksPath, id))

  private def hookPath(hooksPath: List[String], id: HookId): List[String] =
    hooksPath :+ id.value.toString
