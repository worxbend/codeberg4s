package com.worxbend.codeberg4s.organizations.wire

import com.worxbend.codeberg4s.codec.{PagingQuery, TimeWindowQuery}
import com.worxbend.codeberg4s.organizations.OrganizationLabelQuery
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.quota.QuotaSubject
import com.worxbend.codeberg4s.quota.wire.QuotaQueries
import com.worxbend.codeberg4s.syntax.discard

import java.time.LocalDate

/** The query strings this group's endpoints send.
  *
  * Rendering lives beside the DTOs rather than in the API classes, for the reason
  * [[com.worxbend.codeberg4s.repositories.hooks.wire.HookQueries]] gives: `limit`, `sort`, `date`, `subject`,
  * `include_desc` and `q` are wire spellings, and rule 4 of [[com.worxbend.codeberg4s.codec.WireConventions]] says a
  * wire spelling is written exactly once. It also means the shape of a request can be asserted on directly, without a
  * stub backend.
  *
  * '''Only parameters the caller set are emitted.''' An absent filter is not the same request as an empty one: omitting
  * `sort` lets Forgejo order labels its own way, and `sort=` is a value the endpoint's `enum` does not contain.
  */
private[codeberg4s] object OrganizationQueries:

  /** The wire key of the label sort ordering filter. */
  private val SortKey: String = "sort"

  /** The wire key of the free-text team search filter. */
  private val QueryKey: String = "q"

  /** The wire key deciding whether team search matches descriptions as well as names. */
  private val IncludeDescKey: String = "include_desc"

  /** The parameters of `GET /orgs/{org}/labels`: an optional ordering, then the window.
    *
    * `sort` is omitted entirely when the caller named no ordering; see
    * [[com.worxbend.codeberg4s.organizations.OrganizationLabelSort]] for why there is no case meaning "the default",
    * and [[com.worxbend.codeberg4s.organizations.OrganizationLabelQuery]] for the value that carries it.
    */
  def labels(query: OrganizationLabelQuery, params: PageParams): List[(String, String)] =
    val builder = List.newBuilder[(String, String)]
    query.sort.foreach(order => builder.addOne(SortKey -> order.wireValue).discard)
    builder.addAll(PagingQuery.window(params)).discard
    builder.result()

  /** The parameters of the two activity feeds: an optional day, then the window.
    *
    * '''A day, not an instant.''' The spec declares `format: date`, so the parameter selects a calendar day rather than
    * a point in time, and it carries no zone — which day that is depends on the instance's own clock. A caller who
    * needs a range asks for one day at a time.
    */
  def activities(date: Option[LocalDate], params: PageParams): List[(String, String)] =
    val builder = List.newBuilder[(String, String)]
    TimeWindowQuery.date(date).foreach(pair => builder.addOne(pair).discard)
    builder.addAll(PagingQuery.window(params)).discard
    builder.result()

  /** The parameters of `GET /orgs/{org}/teams/search`: the optional text, the optional description flag, the window.
    *
    * `q` is omitted when the caller passed no text, which asks Forgejo for every team it would list anyway.
    * `include_desc` is omitted rather than sent as `false`, because the spec does not say which way the instance
    * defaults and asserting one would be a guess.
    */
  def teamSearch(
      text: Option[String],
      includeDescription: Option[Boolean],
      params: PageParams,
  ): List[(String, String)] =
    val builder           = List.newBuilder[(String, String)]
    text.foreach(keywords           => builder.addOne(QueryKey -> keywords).discard)
    includeDescription.foreach(flag => builder.addOne(IncludeDescKey -> flag.toString).discard)
    builder.addAll(PagingQuery.window(params)).discard
    builder.result()

  /** The one required parameter of `GET /orgs/{org}/quota/check`.
    *
    * Always emitted: the spec marks `subject` required, and an omitted one is a `422` rather than a default. Delegates
    * to [[com.worxbend.codeberg4s.quota.wire.QuotaQueries.quotaCheck]], which owns the parameter's spelling.
    */
  def quotaCheck(subject: QuotaSubject): List[(String, String)] =
    QuotaQueries.quotaCheck(subject)
