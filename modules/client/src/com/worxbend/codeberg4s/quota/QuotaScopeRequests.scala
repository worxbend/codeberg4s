package com.worxbend.codeberg4s.quota

import com.worxbend.codeberg4s.codec.PagingQuery
import com.worxbend.codeberg4s.core.CodebergRequest
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.quota.wire.QuotaQueries

/** The five quota requests that user (`/user/quota`) and organisation (`/orgs/{org}/quota`) surfaces share. */
private[codeberg4s] object QuotaScopeRequests:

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
