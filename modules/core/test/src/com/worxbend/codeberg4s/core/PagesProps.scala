package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.paging.PageNumber
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.paging.PageSize

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.forAll

import scala.annotation.tailrec

/** A walk over a listing that sends `x-total-count` and never `Link`, the shape of Forgejo's hook, tree and topic
  * handlers. Following [[Pages.from]]'s `nextPage` must collect exactly the total, at the cost of at most one spare
  * request for a short last page.
  */
final class PagesProps extends PropertyBase:

  private final case class Walk(items: Long, requests: Int, finished: Boolean)

  /** Walks from page one, serving `served` items per page, for at most `budget` requests so a regression fails. */
  private def walk(total: Int, served: Int, budget: Int): Walk =
    val response = CodebergResponse(200, Map("x-total-count" -> List(total.toString)), ResponseBody.utf8("[]"))

    @tailrec
    def loop(params: PageParams, walked: Walk): Walk =
      if walked.requests >= budget then walked
      else
        val alreadyServed = (params.page.value.toLong - 1L) * served.toLong
        val count         = math.min(served.toLong, math.max(0L, total.toLong - alreadyServed)).toInt
        val built         = Pages.from(response, params, Vector.fill(count)(()))
        val next          = Walk(walked.items + count, walked.requests + 1, finished = built.nextPage.isEmpty)
        built.nextPage match
          case Some(page) => loop(params.at(page), next)
          case None       => next

    loop(PageParams(PageNumber.First, PageSize.Max), Walk(0L, 0, finished = false))

  property("a total-only walk collects exactly the total in at most one request more than the pages it needs"):
    forAll(Gen.choose(0, 5000), Gen.choose(1, 100)) { (total, served) =>
      val pagesNeeded = (total + served - 1) / served
      val walked      = walk(total, served, budget = total / served + 3)

      Prop.propBoolean(walked.finished).label(s"the walk did not end: $walked") &&
      Prop.propBoolean(walked.items.equals(total.toLong)).label(s"collected ${walked.items} of $total") &&
      Prop.propBoolean(walked.requests <= pagesNeeded + 1).label(s"${walked.requests} requests for $pagesNeeded pages")
    }
