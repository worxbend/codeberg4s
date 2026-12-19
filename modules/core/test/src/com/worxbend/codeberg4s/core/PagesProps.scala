package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.paging.{PageNumber, PageParams, PageSize}

import org.scalacheck.Prop.{AnyOperators, forAll}
import org.scalacheck.{Gen, Prop}

import scala.annotation.tailrec

/** Property tests for [[Pages]]:
  *
  *   - Total-only walks (`X-Total-Count` without `Link`) collect the full count with at most one spare request.
  *   - Combined `Link` / `X-Total-Count` / envelope signals always advance monotonically, terminate at `Int.MaxValue`,
  *     and treat any valid non-`next` paging relation without `rel="next"` as authoritative last-page termination.
  */
final class PagesProps extends PropertyBase:

  private final case class Walk(items: Long, requests: Int, finished: Boolean)

  private val NonNextPagingRelations: Set[String] =
    Set(LinkHeader.Prev, LinkHeader.Previous, LinkHeader.First, LinkHeader.Last)

  private val NonNextPagingRelationTokens: Vector[String] =
    Vector("prev", "previous", "first", "last", "PREV", "Previous", "First", "LAST")

  private val NonPagingRelationTokens: Vector[String] =
    Vector("preload", "canonical", "describedby", "alternate", "author")

  private def pageNumberOf(value: Int): PageNumber =
    PageNumber.from(value).getOrElse(PageNumber.First)

  private def pageSizeOf(value: Int): PageSize =
    PageSize.from(value).getOrElse(PageSize.Default)

  private val maxPageNumber: PageNumber = pageNumberOf(Int.MaxValue)

  private val pageNumberGen: Gen[PageNumber] =
    Gen.frequency(
      4 -> Gen.choose(1, 500).map(pageNumberOf),
      3 -> Gen.oneOf(1, 2, 3, 1 << 30, Int.MaxValue - 1, Int.MaxValue).map(pageNumberOf),
      2 -> Gen.choose(1, Int.MaxValue).map(pageNumberOf),
    )

  private val pageParamsGen: Gen[PageParams] =
    for
      page <- pageNumberGen
      size <- Gen.choose(PageSize.Min.value, PageSize.Max.value).map(pageSizeOf)
    yield PageParams(page, size)

  private val servedGen: Gen[Int] =
    Gen.frequency(
      1 -> Gen.const(0),
      5 -> Gen.choose(1, 60),
      1 -> Gen.choose(61, 150),
    )

  private val totalCountHeaderGen: Gen[Option[List[String]]] =
    Gen.frequency(
      2 -> Gen.const(None),
      3 -> Gen.choose(0, 10000).map(n => Some(List(n.toString))),
      2 ->
        Gen
          .oneOf("0", "1", Int.MaxValue.toString, (Int.MaxValue.toLong + 1L).toString, "-1", "abc", "")
          .map(raw => Some(List(raw))),
      2 -> Gen.choose(0, Int.MaxValue).map(n => Some(List(n.toString))),
    )

  private val envelopeTotalGen: Gen[Option[Int]] =
    Gen.frequency(
      2 -> Gen.const(None),
      3 -> Gen.choose(0, 10000).map(Some(_)),
      2 -> Gen.oneOf(0, 1, Int.MaxValue - 1, Int.MaxValue).map(Some(_)),
      2 -> Gen.choose(0, Int.MaxValue).map(Some(_)),
    )

  private def renderLinkElement(target: String, relation: String, quoted: Boolean): String =
    if quoted then s"""<$target>; rel="$relation"""" else s"<$target>; rel=$relation"

  private def nextLinkElementGen(current: PageNumber): Gen[String] =
    val forwardTarget: Gen[String] =
      if current.value < Int.MaxValue then
        Gen
          .oneOf(
            Gen.const(current.value + 1),
            Gen.choose(current.value + 1, Int.MaxValue),
          )
          .map(p => s"https://codeberg.org/api/v1/repos?page=$p&limit=50")
      else Gen.const(s"https://codeberg.org/api/v1/repos?page=${Int.MaxValue}&limit=50")

    val selfTarget: Gen[String] =
      Gen.const(s"https://codeberg.org/api/v1/repos?page=${current.value}&limit=50")

    val backwardsTarget: Gen[String] =
      val prev = if current.value > 1 then Gen.choose(1, current.value - 1) else Gen.const(1)
      prev.map(p => s"https://codeberg.org/api/v1/repos?page=$p&limit=50")

    val unreadableTarget: Gen[String] =
      Gen.oneOf(
        "https://codeberg.org/api/v1/repos?cursor=abc",
        "https://codeberg.org/api/v1/repos?page=0",
        "https://codeberg.org/api/v1/repos?page=-5",
        s"https://codeberg.org/api/v1/repos?page=${Int.MaxValue.toLong + 1L}",
        "https://codeberg.org/api/v1/repos?page=notanumber",
      )

    for
      target <- Gen.oneOf(forwardTarget, selfTarget, backwardsTarget, unreadableTarget)
      rel    <- Gen.oneOf("next", "NEXT", "Next")
      quoted <- Gen.oneOf(true, false)
    yield renderLinkElement(target, rel, quoted)

  private val nonNextPagingElementGen: Gen[String] =
    for
      page   <- Gen.oneOf(Gen.choose(1, 500), Gen.const(Int.MaxValue))
      rel    <- Gen.oneOf(NonNextPagingRelationTokens)
      quoted <- Gen.oneOf(true, false)
    yield renderLinkElement(s"https://codeberg.org/api/v1/repos?page=$page&limit=50", rel, quoted)

  private val nonPagingElementGen: Gen[String] =
    for
      word   <- PropertyBase.word
      rel    <- Gen.oneOf(NonPagingRelationTokens)
      quoted <- Gen.oneOf(true, false)
    yield renderLinkElement(s"https://codeberg.org/assets/$word.css", rel, quoted)

  private def mixedLinkLineGen(current: PageNumber): Gen[String] =
    val singleElement = Gen.frequency(
      3 -> nextLinkElementGen(current),
      2 -> nonNextPagingElementGen,
      2 -> nonPagingElementGen,
      2 -> PropertyBase.hostileText,
    )
    Gen.choose(1, 3).flatMap(count => Gen.listOfN(count, singleElement).map(_.mkString(", ")))

  private def responseWithHeaders(
      linkLines: List[String],
      totalHeader: Option[List[String]],
      linkName: String,
      totalName: String,
  ): CodebergResponse =
    val withLinks = if linkLines.isEmpty then Map.empty[String, List[String]] else Map(linkName -> linkLines)
    val headers   = totalHeader.fold(withLinks)(values => withLinks.updated(totalName, values))
    CodebergResponse(200, headers, ResponseBody.utf8("[]"))

  private def mixedResponseGen(current: PageNumber): Gen[CodebergResponse] =
    for
      linkLines   <- Gen.frequency(
                       1 -> Gen.const(Nil),
                       4 -> Gen.choose(1, 4).flatMap(count => Gen.listOfN(count, mixedLinkLineGen(current))),
                     )
      totalHeader <- totalCountHeaderGen
      linkName    <- Gen.oneOf("link", "Link", "LINK")
      totalName   <- Gen.oneOf("x-total-count", "X-Total-Count")
    yield responseWithHeaders(linkLines, totalHeader, linkName, totalName)

  private val hostileLineWithoutNextGen: Gen[String] =
    PropertyBase.hostileText.suchThat(line => !LinkHeader.parse(line).contains(LinkHeader.Next))

  private val nonNextAuthoritativeResponseGen: Gen[CodebergResponse] =
    val extraLineGen: Gen[String] =
      Gen.frequency(
        2 -> nonNextPagingElementGen,
        2 -> nonPagingElementGen,
        2 -> hostileLineWithoutNextGen,
      )
    for
      required    <- nonNextPagingElementGen
      companion   <- Gen.option(nonPagingElementGen)
      primaryLine  = companion.fold(required)(other => s"$required, $other")
      before      <- Gen.choose(0, 2).flatMap(n => Gen.listOfN(n, extraLineGen))
      after       <- Gen.choose(0, 2).flatMap(n => Gen.listOfN(n, extraLineGen))
      totalHeader <- totalCountHeaderGen
      linkName    <- Gen.oneOf("link", "Link")
      totalName   <- Gen.oneOf("x-total-count", "X-Total-Count")
    yield responseWithHeaders(before ++ List(primaryLine) ++ after, totalHeader, linkName, totalName)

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

  property("nextPage is strictly greater than params.page across combined Link, X-Total-Count, and envelope signals"):
    val caseGen =
      for
        params        <- pageParamsGen
        response      <- mixedResponseGen(params.page)
        served        <- servedGen
        envelopeTotal <- envelopeTotalGen
      yield (params, response, served, envelopeTotal)

    forAll(caseGen):
      case (params, response, served, envelopeTotal) =>
        val items    = Vector.fill(served)(())
        val fromBare = Pages.from(response, params, items)
        val fromEnv  = Pages.fromEnvelope(response, params, ListEnvelope(items, envelopeTotal))

        Prop
          .propBoolean(fromBare.nextPage.forall(_.value > params.page.value))
          .label(s"Pages.from returned non-increasing nextPage=${fromBare.nextPage} for page=${params.page.value}") &&
        Prop
          .propBoolean(fromEnv.nextPage.forall(_.value > params.page.value))
          .label(
            s"Pages.fromEnvelope returned non-increasing nextPage=${fromEnv.nextPage} for page=${params.page.value}"
          )

  property("params.page at Int.MaxValue always terminates with nextPage == None"):
    val caseGen =
      for
        size          <- Gen.choose(PageSize.Min.value, PageSize.Max.value).map(pageSizeOf)
        params         = PageParams(maxPageNumber, size)
        response      <- mixedResponseGen(maxPageNumber)
        served        <- servedGen
        envelopeTotal <- envelopeTotalGen
      yield (params, response, served, envelopeTotal)

    forAll(caseGen):
      case (params, response, served, envelopeTotal) =>
        val items    = Vector.fill(served)(())
        val fromBare = Pages.from(response, params, items)
        val fromEnv  = Pages.fromEnvelope(response, params, ListEnvelope(items, envelopeTotal))

        (fromBare.nextPage ?= None).label(s"Pages.from at Int.MaxValue with headers=${response.headers}") &&
        (fromEnv.nextPage ?= None).label(
          s"Pages.fromEnvelope at Int.MaxValue with headers=${response.headers}, envelopeTotal=$envelopeTotal"
        )

  property("a valid non-next paging relation without rel=\"next\" always yields nextPage == None regardless of total"):
    val caseGen =
      for
        params        <- pageParamsGen
        response      <- nonNextAuthoritativeResponseGen
        served        <- servedGen
        envelopeTotal <- envelopeTotalGen
      yield (params, response, served, envelopeTotal)

    forAll(caseGen):
      case (params, response, served, envelopeTotal) =>
        val items    = Vector.fill(served)(())
        val fromBare = Pages.from(response, params, items)
        val fromEnv  = Pages.fromEnvelope(response, params, ListEnvelope(items, envelopeTotal))

        Prop
          .propBoolean(
            !response.links.contains(LinkHeader.Next) && response.links.keySet.exists(NonNextPagingRelations.contains)
          )
          .label(s"generator invariant failed for links=${response.links}") &&
        (fromBare.nextPage ?= None).label(s"Pages.from ignored authoritative Link=${response.links}") &&
        (fromEnv.nextPage ?= None).label(
          s"Pages.fromEnvelope ignored authoritative Link=${response.links} with envelopeTotal=$envelopeTotal"
        )
