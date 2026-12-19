package com.worxbend.codeberg4s.repositories.hooks

import com.worxbend.codeberg4s.HttpMethod
import com.worxbend.codeberg4s.codec.PagingQuery
import com.worxbend.codeberg4s.core.CodebergRequest
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.repositories.hooks.wire.HookOptionDto

/** The webhook CRUD requests that repository, organisation and user hook APIs share.
  *
  * Each function takes the caller's operation id and its scope's `hooks` path prefix and fixes the HTTP method, path
  * segments, query and rendered body in one place.
  */
private[codeberg4s] object WebhookScopeRequests:

  def list(op: String, hooksPath: List[String], params: PageParams): CodebergRequest =
    CodebergRequest.read(op, hooksPath, PagingQuery.window(params))

  def get(op: String, hooksPath: List[String], id: HookId): CodebergRequest =
    CodebergRequest.read(op, hookPath(hooksPath, id), Nil)

  def create(op: String, hooksPath: List[String], command: CreateHook): CodebergRequest =
    CodebergRequest.write(op, HttpMethod.Post, hooksPath, HookOptionDto.renderCreate(command))

  def edit(op: String, hooksPath: List[String], id: HookId, command: EditHook): CodebergRequest =
    CodebergRequest.write(op, HttpMethod.Patch, hookPath(hooksPath, id), HookOptionDto.renderEdit(command))

  def delete(op: String, hooksPath: List[String], id: HookId): CodebergRequest =
    CodebergRequest.remove(op, hookPath(hooksPath, id))

  private def hookPath(hooksPath: List[String], id: HookId): List[String] =
    hooksPath :+ id.value.toString
