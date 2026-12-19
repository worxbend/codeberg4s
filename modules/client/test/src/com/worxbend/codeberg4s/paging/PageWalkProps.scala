package com.worxbend.codeberg4s.paging

import com.worxbend.codeberg4s.client.QueuedExecutionContext
import com.worxbend.codeberg4s.core.{CodebergResponse, ListEnvelope, Pages, ResponseBody}
import com.worxbend.codeberg4s.syntax.discard
import com.worxbend.codeberg4s.{CodebergError, CodebergException, PropertyBase}

import org.scalacheck.Prop.forAll
import org.scalacheck.rng.Seed
import org.scalacheck.util.Pretty
import org.scalacheck.{Gen, Prop, Test}

import scala.collection.mutable.ListBuffer
import scala.concurrent.{ExecutionContext, Future, Promise}
import scala.util.{Failure, Success, Try}

import java.util.concurrent.atomic.AtomicInteger

/** Property-based laws for [[PageWalk]] across both rails and its composition with [[Pages.from]] and
  * [[Pages.fromEnvelope]].
  */
final class PageWalkProps extends PropertyBase:

  private given ExecutionContext = ExecutionContext.parasitic

  private final case class PageSpec(number: PageNumber, items: Vector[Int])

  private final case class ChainFixture(start: PageParams, pages: Vector[PageSpec]):

    private val lookup: Map[Int, (Vector[Int], Option[PageNumber])] =
      pages.zipWithIndex.map {
        case (spec, idx) =>
          val next = pages.lift(idx + 1).map(_.number)
          spec.number.value -> (spec.items, next)
      }.toMap

    def pageAt(params: PageParams): Page[Int] =
      lookup.get(params.page.value) match
        case Some((items, next)) => Page(items, params, None, next, None)
        case None                => fail(s"unexpected page requested: ${params.page.value}")

  private def pageNumber(value: Int): PageNumber =
    PageNumber.from(value).fold(err => fail(s"invalid PageNumber fixture $value: $err"), identity)

  private def pageSize(value: Int): PageSize =
    PageSize.from(value).fold(err => fail(s"invalid PageSize fixture $value: $err"), identity)

  private val pageSizeGen: Gen[PageSize] =
    Gen.choose(1, PageSize.Max.value).map(pageSize)

  private val pageItemsGen: Gen[Vector[Int]] =
    Gen.frequency(
      2 -> Gen.const(Vector.empty[Int]),
      5 -> Gen.choose(1, 5).flatMap(n => Gen.containerOfN[Vector, Int](n, Gen.choose(-1000, 1000))),
      3 -> Gen.choose(6, 20).flatMap(n => Gen.containerOfN[Vector, Int](n, Gen.choose(-1000, 1000))),
    )

  /** Arbitrary non-empty chain of 1..12 pages with arbitrary start page, non-consecutive jumps, empty pages and
    * short/clamped pages relative to the requested [[PageSize]].
    */
  private val chainGen: Gen[ChainFixture] =
    for
      startNum <- Gen.choose(1, 50)
      size     <- pageSizeGen
      count    <- Gen.choose(1, 12)
      steps    <- Gen.containerOfN[Vector, Int](count - 1, Gen.frequency(5 -> Gen.const(1), 3 -> Gen.choose(2, 7)))
      items    <- Gen.containerOfN[Vector, Vector[Int]](count, pageItemsGen)
    yield
      val numbers = steps.scanLeft(startNum)(_ + _).map(pageNumber)
      val specs   = numbers.zip(items).map { case (num, elems) => PageSpec(num, elems) }
      ChainFixture(PageParams(numbers.head, size), specs)

  private def settled[A](future: Future[A]): Try[A] =
    future.value match
      case Some(outcome) => outcome
      case None          => fail("Future did not complete synchronously under ExecutionContext.parasitic")

  property("all concatenates items and visits offered pages in order across empty, clamped and non-consecutive pages"):
    forAll(chainGen) { fixture =>
      val visited = ListBuffer.empty[PageNumber]
      val outcome = settled(PageWalk.all(fixture.start) { params =>
        visited.append(params.page)
        Future.successful(fixture.pageAt(params))
      })

      val expectedItems = fixture.pages.flatMap(_.items)
      val expectedPages = fixture.pages.map(_.number)

      Prop.propBoolean(outcome.equals(Success(expectedItems))).label(s"items: $outcome != $expectedItems") &&
      Prop.propBoolean(visited.toVector.equals(expectedPages)).label(s"visited: ${visited.toVector} != $expectedPages")
    }

  property("every fetched page preserves the caller's PageSize unchanged"):
    forAll(chainGen) { fixture =>
      val seenSizes = ListBuffer.empty[PageSize]
      val outcome   = settled(PageWalk.all(fixture.start) { params =>
        seenSizes.append(params.size)
        Future.successful(fixture.pageAt(params))
      })

      Prop.propBoolean(outcome.isSuccess).label(s"walk failed: $outcome") &&
      Prop
        .propBoolean(seenSizes.toVector.equals(Vector.fill(fixture.pages.size)(fixture.start.size)))
        .label(s"sizes drifted: ${seenSizes.toVector} vs ${fixture.start.size}")
    }

  property("fold, foreach and all agree on visited pages and items on both rails"):
    forAll(chainGen) { fixture =>
      val foldVisited    = ListBuffer.empty[PageNumber]
      val foreachVisited = ListBuffer.empty[PageNumber]
      val foreachItems   = ListBuffer.empty[Int]

      val allResult     = settled(PageWalk.all(fixture.start)(p => Future.successful(fixture.pageAt(p))))
      val foldResult    = settled(
        PageWalk.fold(fixture.start, Vector.empty[Int]) { p =>
          foldVisited.append(p.page)
          Future.successful(fixture.pageAt(p))
        }((acc, page) => acc ++ page.items)
      )
      val foreachResult = settled(
        PageWalk.foreach(fixture.start) { p =>
          foreachVisited.append(p.page)
          Future.successful(fixture.pageAt(p))
        }(page => foreachItems.appendAll(page.items).discard)
      )

      val attemptFoldItems    = settled(
        PageWalk.attempt.fold(fixture.start, Vector.empty[Int])(p => Future.successful(Right(fixture.pageAt(p))))(
          (acc, page) => acc ++ page.items
        )
      )
      val attemptForeachItems = ListBuffer.empty[Int]
      val attemptForeach      = settled(
        PageWalk.attempt.foreach(fixture.start)(p => Future.successful(Right(fixture.pageAt(p))))(page =>
          attemptForeachItems.appendAll(page.items).discard
        )
      )

      val expectedItems = fixture.pages.flatMap(_.items)
      val expectedPages = fixture.pages.map(_.number)

      Prop.propBoolean(allResult.equals(Success(expectedItems))).label("all items") &&
      Prop.propBoolean(foldResult.equals(Success(expectedItems))).label("fold items") &&
      Prop.propBoolean(foreachResult.equals(Success(()))).label("foreach unit") &&
      Prop.propBoolean(foreachItems.toVector.equals(expectedItems)).label("foreach items") &&
      Prop.propBoolean(foldVisited.toVector.equals(expectedPages)).label("fold visited") &&
      Prop.propBoolean(foreachVisited.toVector.equals(expectedPages)).label("foreach visited") &&
      Prop.propBoolean(attemptFoldItems.equals(Success(Right(expectedItems)))).label("attempt.fold items") &&
      Prop.propBoolean(attemptForeach.equals(Success(Right(())))).label("attempt.foreach unit") &&
      Prop.propBoolean(attemptForeachItems.toVector.equals(expectedItems)).label("attempt.foreach items")
    }

  property("Future and Attempt rails agree on success and mid-walk CodebergError failures"):
    val gen =
      for
        fixture <- chainGen
        failAt  <- Gen.choose(0, fixture.pages.size - 1)
      yield (fixture, failAt)

    forAll(gen) {
      case (fixture, failAt) =>
        val error      = CodebergError.Validation("page", s"failed at index $failAt")
        val failNumber = fixture.pages(failAt).number.value

        val okFutureVisited  = ListBuffer.empty[PageNumber]
        val okAttemptVisited = ListBuffer.empty[PageNumber]
        val okFuture         = settled(PageWalk.all(fixture.start) { p =>
          okFutureVisited.append(p.page)
          Future.successful(fixture.pageAt(p))
        })
        val okAttempt        = settled(PageWalk.attempt.all(fixture.start) { p =>
          okAttemptVisited.append(p.page)
          Future.successful(Right(fixture.pageAt(p)))
        })

        val errFutureVisited  = ListBuffer.empty[PageNumber]
        val errAttemptVisited = ListBuffer.empty[PageNumber]
        val errFuture         = settled(PageWalk.all(fixture.start) { p =>
          errFutureVisited.append(p.page)
          if p.page.value == failNumber then Future.failed(CodebergException(error))
          else Future.successful(fixture.pageAt(p))
        })
        val errAttempt        = settled(PageWalk.attempt.all(fixture.start) { p =>
          errAttemptVisited.append(p.page)
          if p.page.value == failNumber then Future.successful(Left(error))
          else Future.successful(Right(fixture.pageAt(p)))
        })

        val foldErrFutureVisited  = ListBuffer.empty[PageNumber]
        val foldErrFutureStepped  = ListBuffer.empty[PageNumber]
        val foldErrFuture         = settled(
          PageWalk.fold(fixture.start, Vector.empty[Int]) { p =>
            foldErrFutureVisited.append(p.page)
            if p.page.value == failNumber then Future.failed(CodebergException(error))
            else Future.successful(fixture.pageAt(p))
          } { (acc, page) =>
            foldErrFutureStepped.append(page.params.page)
            acc ++ page.items
          }
        )
        val foldErrAttemptVisited = ListBuffer.empty[PageNumber]
        val foldErrAttemptStepped = ListBuffer.empty[PageNumber]
        val foldErrAttempt        = settled(
          PageWalk.attempt.fold(fixture.start, Vector.empty[Int]) { p =>
            foldErrAttemptVisited.append(p.page)
            if p.page.value == failNumber then Future.successful(Left(error))
            else Future.successful(Right(fixture.pageAt(p)))
          } { (acc, page) =>
            foldErrAttemptStepped.append(page.params.page)
            acc ++ page.items
          }
        )

        val foreachErrFutureVisited  = ListBuffer.empty[PageNumber]
        val foreachErrFutureSeen     = ListBuffer.empty[PageNumber]
        val foreachErrFuture         = settled(
          PageWalk.foreach(fixture.start) { p =>
            foreachErrFutureVisited.append(p.page)
            if p.page.value == failNumber then Future.failed(CodebergException(error))
            else Future.successful(fixture.pageAt(p))
          }(page => foreachErrFutureSeen.append(page.params.page))
        )
        val foreachErrAttemptVisited = ListBuffer.empty[PageNumber]
        val foreachErrAttemptSeen    = ListBuffer.empty[PageNumber]
        val foreachErrAttempt        = settled(
          PageWalk.attempt.foreach(fixture.start) { p =>
            foreachErrAttemptVisited.append(p.page)
            if p.page.value == failNumber then Future.successful(Left(error))
            else Future.successful(Right(fixture.pageAt(p)))
          }(page => foreachErrAttemptSeen.append(page.params.page))
        )

        val expectedPrefix    = fixture.pages.take(failAt + 1).map(_.number)
        val expectedCallbacks = fixture.pages.take(failAt).map(_.number)
        val expectedItems     = fixture.pages.flatMap(_.items)

        Prop.propBoolean(okFuture.equals(Success(expectedItems))).label("ok future") &&
        Prop.propBoolean(okAttempt.equals(Success(Right(expectedItems)))).label("ok attempt") &&
        Prop.propBoolean(okFutureVisited.toVector.equals(okAttemptVisited.toVector)).label("ok visited parity") &&
        Prop.propBoolean(errFuture.equals(Failure(CodebergException(error)))).label(s"err future: $errFuture") &&
        Prop.propBoolean(errAttempt.equals(Success(Left(error)))).label(s"err attempt: $errAttempt") &&
        Prop.propBoolean(errFutureVisited.toVector.equals(expectedPrefix)).label("err future prefix") &&
        Prop.propBoolean(errAttemptVisited.toVector.equals(expectedPrefix)).label("err attempt prefix") &&
        Prop
          .propBoolean(foldErrFuture.equals(Failure(CodebergException(error))))
          .label(s"fold err future: $foldErrFuture") &&
        Prop.propBoolean(foldErrAttempt.equals(Success(Left(error)))).label(s"fold err attempt: $foldErrAttempt") &&
        Prop.propBoolean(foldErrFutureVisited.toVector.equals(expectedPrefix)).label("fold err future prefix") &&
        Prop.propBoolean(foldErrAttemptVisited.toVector.equals(expectedPrefix)).label("fold err attempt prefix") &&
        Prop.propBoolean(foldErrFutureStepped.toVector.equals(expectedCallbacks)).label("fold err future callbacks") &&
        Prop
          .propBoolean(foldErrAttemptStepped.toVector.equals(expectedCallbacks))
          .label("fold err attempt callbacks") &&
        Prop
          .propBoolean(foreachErrFuture.equals(Failure(CodebergException(error))))
          .label(s"foreach err future: $foreachErrFuture") &&
        Prop
          .propBoolean(foreachErrAttempt.equals(Success(Left(error))))
          .label(s"foreach err attempt: $foreachErrAttempt") &&
        Prop.propBoolean(foreachErrFutureVisited.toVector.equals(expectedPrefix)).label("foreach err future prefix") &&
        Prop
          .propBoolean(foreachErrAttemptVisited.toVector.equals(expectedPrefix))
          .label("foreach err attempt prefix") &&
        Prop
          .propBoolean(foreachErrFutureSeen.toVector.equals(expectedCallbacks))
          .label("foreach err future callbacks") &&
        Prop
          .propBoolean(foreachErrAttemptSeen.toVector.equals(expectedCallbacks))
          .label("foreach err attempt callbacks")
    }

  property(
    "Future and Attempt rails both fail with the exact defect and stop on sync/async fetch, step, or onPage throws"
  ):
    val gen =
      for
        fixture    <- chainGen
        failAt     <- Gen.choose(0, fixture.pages.size - 1)
        defectKind <- Gen.oneOf("sync-fetch", "async-fetch", "step", "onPage")
      yield (fixture, failAt, defectKind)

    forAll(gen) {
      case (fixture, failAt, defectKind) =>
        val boom       = IllegalStateException(s"defect $defectKind at $failAt")
        val failNumber = fixture.pages(failAt).number.value

        val futureVisited    = ListBuffer.empty[PageNumber]
        val attemptVisited   = ListBuffer.empty[PageNumber]
        val futureCallbacks  = ListBuffer.empty[PageNumber]
        val attemptCallbacks = ListBuffer.empty[PageNumber]

        val futureOutcome =
          if defectKind.equals("step") then
            settled(
              PageWalk.fold(fixture.start, 0) { p =>
                futureVisited.append(p.page)
                Future.successful(fixture.pageAt(p))
              } { (acc, page) =>
                futureCallbacks.append(page.params.page)
                if page.params.page.value == failNumber then throw boom
                else acc + page.items.size
              }
            )
          else if defectKind.equals("onPage") then
            settled(
              PageWalk.foreach(fixture.start) { p =>
                futureVisited.append(p.page)
                Future.successful(fixture.pageAt(p))
              } { page =>
                futureCallbacks.append(page.params.page)
                if page.params.page.value == failNumber then throw boom
              }
            )
          else
            settled(PageWalk.all(fixture.start) { p =>
              futureVisited.append(p.page)
              if p.page.value == failNumber then
                if defectKind.equals("sync-fetch") then throw boom else Future.failed(boom)
              else Future.successful(fixture.pageAt(p))
            })

        val attemptOutcome =
          if defectKind.equals("step") then
            settled(
              PageWalk.attempt.fold(fixture.start, 0) { p =>
                attemptVisited.append(p.page)
                Future.successful(Right(fixture.pageAt(p)))
              } { (acc, page) =>
                attemptCallbacks.append(page.params.page)
                if page.params.page.value == failNumber then throw boom
                else acc + page.items.size
              }
            )
          else if defectKind.equals("onPage") then
            settled(
              PageWalk.attempt.foreach(fixture.start) { p =>
                attemptVisited.append(p.page)
                Future.successful(Right(fixture.pageAt(p)))
              } { page =>
                attemptCallbacks.append(page.params.page)
                if page.params.page.value == failNumber then throw boom
              }
            )
          else
            settled(PageWalk.attempt.all(fixture.start) { p =>
              attemptVisited.append(p.page)
              if p.page.value == failNumber then
                if defectKind.equals("sync-fetch") then throw boom else Future.failed(boom)
              else Future.successful(Right(fixture.pageAt(p)))
            })

        val expectedPrefix    = fixture.pages.take(failAt + 1).map(_.number)
        val expectedCallbacks =
          if defectKind.equals("step") || defectKind.equals("onPage") then expectedPrefix else Vector.empty[PageNumber]
        val futureMatched     = futureOutcome match
          case Failure(err) => err.eq(boom)
          case Success(_)   => false
        val attemptMatched    = attemptOutcome match
          case Failure(err) => err.eq(boom)
          case Success(_)   => false

        Prop.propBoolean(futureMatched).label(s"future defect mismatch: $futureOutcome") &&
        Prop.propBoolean(attemptMatched).label(s"attempt defect mismatch: $attemptOutcome") &&
        Prop.propBoolean(futureVisited.toVector.equals(expectedPrefix)).label("future defect prefix") &&
        Prop.propBoolean(attemptVisited.toVector.equals(expectedPrefix)).label("attempt defect prefix") &&
        Prop.propBoolean(futureCallbacks.toVector.equals(expectedCallbacks)).label("future defect callbacks") &&
        Prop.propBoolean(attemptCallbacks.toVector.equals(expectedCallbacks)).label("attempt defect callbacks")
    }

  property(
    "PageWalk.all and attempt.all composed with Pages.from over X-Total-Count gather every item even under server clamping"
  ):
    forAll(Gen.choose(0, 500), Gen.choose(1, 50), pageSizeGen) { (total, served, requestedSize) =>
      val start    = PageParams(PageNumber.First, requestedSize)
      val response = CodebergResponse(200, Map("X-Total-Count" -> List(total.toString)), ResponseBody.utf8("[]"))

      def buildPage(params: PageParams): Page[Int] =
        val from  = (params.page.value - 1) * served
        val until = math.min(from + served, total)
        val items = if from >= total then Vector.empty[Int] else Vector.range(from, until)
        Pages.from(response, params, items)

      val futureVisited = ListBuffer.empty[PageParams]
      val futureOutcome = settled(PageWalk.all(start) { params =>
        futureVisited.append(params)
        Future.successful(buildPage(params))
      })

      val attemptVisited = ListBuffer.empty[PageParams]
      val attemptOutcome = settled(PageWalk.attempt.all(start) { params =>
        attemptVisited.append(params)
        Future.successful(Right(buildPage(params)))
      })

      val needed    = if total == 0 then 1 else (total + served - 1) / served
      val requested = futureVisited.toVector

      Prop
        .propBoolean(futureOutcome.equals(Success(Vector.range(0, total))))
        .label(s"future items mismatch for total=$total") &&
      Prop
        .propBoolean(attemptOutcome.equals(Success(Right(Vector.range(0, total)))))
        .label(s"attempt items mismatch for total=$total") &&
      Prop.propBoolean(requested.equals(attemptVisited.toVector)).label("future/attempt visited parity") &&
      Prop.propBoolean(requested.size <= needed + 1).label(s"${requested.size} requests for $needed pages") &&
      Prop.propBoolean(requested.map(_.page.value).equals(Vector.range(
        1,
        requested.size + 1
      ))).label("sequential pages") &&
      Prop.propBoolean(requested.forall(_.size.equals(requestedSize))).label("page size preserved")
    }

  private enum RelParamStyle:
    case QuotedLower
    case UnquotedLower
    case QuotedMixedCase
    case UnquotedMixedCase

  private val relParamStyleGen: Gen[RelParamStyle] =
    Gen.oneOf(
      RelParamStyle.QuotedLower,
      RelParamStyle.UnquotedLower,
      RelParamStyle.QuotedMixedCase,
      RelParamStyle.UnquotedMixedCase,
    )

  private final case class ClampedLinkScenario(
      total: Int,
      served: Int,
      requestedSize: PageSize,
      relStyle: RelParamStyle,
      usePreviousSynonym: Boolean,
      finalRelMask: Int,
      includeTotalCount: Boolean,
      splitLinkHeaders: Boolean,
  )

  private val clampedLinkScenarioGen: Gen[ClampedLinkScenario] =
    for
      total              <- Gen.choose(0, 500)
      requestedSize      <- Gen.choose(2, PageSize.Max.value).map(pageSize)
      served             <- Gen.choose(1, requestedSize.value - 1)
      relStyle           <- relParamStyleGen
      usePreviousSynonym <- Gen.oneOf(false, true)
      finalRelMask       <- Gen.choose(1, 7)
      includeTotalCount  <- Gen.frequency(3 -> Gen.const(true), 1 -> Gen.const(false))
      splitLinkHeaders   <- Gen.oneOf(false, true)
    yield ClampedLinkScenario(
      total              = total,
      served             = served,
      requestedSize      = requestedSize,
      relStyle           = relStyle,
      usePreviousSynonym = usePreviousSynonym,
      finalRelMask       = finalRelMask,
      includeTotalCount  = includeTotalCount,
      splitLinkHeaders   = splitLinkHeaders,
    )

  private def formatRelParam(rel: String, style: RelParamStyle): String =
    def mixed(value: String): String =
      value.zipWithIndex.map { case (c, i) => if i % 2 == 0 then c.toUpper else c.toLower }.mkString

    style match
      case RelParamStyle.QuotedLower       => s"""rel="$rel""""
      case RelParamStyle.UnquotedLower     => s"rel=$rel"
      case RelParamStyle.QuotedMixedCase   => s"""ReL="${mixed(rel)}""""
      case RelParamStyle.UnquotedMixedCase => s"REL=${mixed(rel)}"

  property(
    "PageWalk.all and attempt.all composed with Pages.from over finite Link headers terminate without extra tail requests under server clamping"
  ):
    forAll(clampedLinkScenarioGen) { scenario =>
      val total         = scenario.total
      val served        = scenario.served
      val requestedSize = scenario.requestedSize
      val lastPage      = if total == 0 then 1 else (total + served - 1) / served
      val start         = PageParams(PageNumber.First, requestedSize)
      val prevRel       = if scenario.usePreviousSynonym then "previous" else "prev"

      def linkElement(pageNum: Int, rel: String): String =
        s"<https://forge.example/api/v1/items?page=$pageNum&limit=${requestedSize.value}>; ${formatRelParam(rel, scenario.relStyle)}"

      def linkValuesFor(currentPage: Int): List[String] =
        val elements =
          if currentPage < lastPage then
            val nextEl  = List(linkElement(currentPage + 1, "next"))
            val lastEl  = List(linkElement(lastPage, "last"))
            val firstEl = List(linkElement(1, "first"))
            val prevEl  = if currentPage > 1 then List(linkElement(currentPage - 1, prevRel)) else Nil
            nextEl ++ lastEl ++ prevEl ++ firstEl
          else
            val hasPrev  = currentPage > 1 && (scenario.finalRelMask & 1) != 0
            val hasFirst = (scenario.finalRelMask & 2) != 0
            val hasLast  = (scenario.finalRelMask & 4) != 0
            val chosen   =
              (if hasPrev then List(linkElement(currentPage - 1, prevRel)) else Nil) ++
                (if hasFirst then List(linkElement(1, "first")) else Nil) ++
                (if hasLast then List(linkElement(lastPage, "last")) else Nil)
            if chosen.nonEmpty then chosen else List(linkElement(lastPage, "last"))
        if scenario.splitLinkHeaders then elements else List(elements.mkString(", "))

      def buildPage(params: PageParams): Page[Int] =
        val pageNum = params.page.value
        val from    = (pageNum - 1) * served
        val until   = math.min(from + served, total)
        val items   = if from >= total then Vector.empty[Int] else Vector.range(from, until)
        val headers = Map("Link" -> linkValuesFor(pageNum)) ++
          (if scenario.includeTotalCount then Map("X-Total-Count" -> List(total.toString)) else Map.empty)
        val resp    = CodebergResponse(200, headers, ResponseBody.utf8("[]"))
        Pages.from(resp, params, items)

      val futureVisited = ListBuffer.empty[PageParams]
      val futureTotals  = ListBuffer.empty[Option[Int]]
      val futureOutcome = settled(PageWalk.all(start) { params =>
        futureVisited.append(params)
        val page = buildPage(params)
        futureTotals.append(page.totalCount)
        Future.successful(page)
      })

      val attemptVisited = ListBuffer.empty[PageParams]
      val attemptTotals  = ListBuffer.empty[Option[Int]]
      val attemptOutcome = settled(PageWalk.attempt.all(start) { params =>
        attemptVisited.append(params)
        val page = buildPage(params)
        attemptTotals.append(page.totalCount)
        Future.successful(Right(page))
      })

      val expectedItems = Vector.range(0, total)
      val expectedTotal = if scenario.includeTotalCount then Some(total) else None
      val requested     = futureVisited.toVector

      Prop
        .propBoolean(futureOutcome.equals(Success(expectedItems)))
        .label(s"future items mismatch for $scenario") &&
      Prop
        .propBoolean(attemptOutcome.equals(Success(Right(expectedItems))))
        .label(s"attempt items mismatch for $scenario") &&
      Prop
        .propBoolean(requested.size == lastPage)
        .label(s"expected exact $lastPage requests, got ${requested.size} for $scenario") &&
      Prop
        .propBoolean(requested.map(_.page.value).equals(Vector.range(1, lastPage + 1)))
        .label("sequential pages") &&
      Prop.propBoolean(requested.forall(_.size.equals(requestedSize))).label("page size preserved") &&
      Prop.propBoolean(requested.equals(attemptVisited.toVector)).label("future/attempt visited parity") &&
      Prop.propBoolean(futureTotals.toVector.forall(_.equals(expectedTotal))).label("future totalCount metadata") &&
      Prop.propBoolean(attemptTotals.toVector.forall(_.equals(expectedTotal))).label("attempt totalCount metadata")
    }

  private enum EnvelopeTotalMode:
    case EnvelopeOnly
    case HeaderOnly
    case HeaderAndMatchingEnvelope
    case HeaderOverridesEnvelope(envelopeTotal: Int)
    case BothAbsent

  private val envelopeTotalModeGen: Gen[EnvelopeTotalMode] =
    Gen.oneOf(
      Gen.const(EnvelopeTotalMode.EnvelopeOnly),
      Gen.const(EnvelopeTotalMode.HeaderOnly),
      Gen.const(EnvelopeTotalMode.HeaderAndMatchingEnvelope),
      Gen.choose(0, 500).map(EnvelopeTotalMode.HeaderOverridesEnvelope.apply),
      Gen.const(EnvelopeTotalMode.BothAbsent),
    )

  property(
    "PageWalk.all and attempt.all composed with Pages.fromEnvelope honour X-Total-Count and envelope total_count"
  ):
    forAll(Gen.choose(0, 500), Gen.choose(1, 50), pageSizeGen, envelopeTotalModeGen) {
      (total, served, requestedSize, mode) =>
        val headers: Map[String, List[String]] = mode match
          case EnvelopeTotalMode.EnvelopeOnly | EnvelopeTotalMode.BothAbsent => Map.empty
          case EnvelopeTotalMode.HeaderOnly   | EnvelopeTotalMode.HeaderAndMatchingEnvelope |
              EnvelopeTotalMode.HeaderOverridesEnvelope(_) =>
            Map("X-Total-Count" -> List(total.toString))

        val envelopeTotal: Option[Int] = mode match
          case EnvelopeTotalMode.EnvelopeOnly | EnvelopeTotalMode.HeaderAndMatchingEnvelope => Some(total)
          case EnvelopeTotalMode.HeaderOnly   | EnvelopeTotalMode.BothAbsent                => None
          case EnvelopeTotalMode.HeaderOverridesEnvelope(alt) => Some(alt)

        val expectedTotal: Option[Int] = mode match
          case EnvelopeTotalMode.BothAbsent => None
          case _                            => Some(total)

        val start    = PageParams(PageNumber.First, requestedSize)
        val response = CodebergResponse(200, headers, ResponseBody.utf8("{}"))

        def buildPage(params: PageParams): Page[Int] =
          val from  = (params.page.value - 1) * served
          val until = math.min(from + served, total)
          val items = if from >= total then Vector.empty[Int] else Vector.range(from, until)
          Pages.fromEnvelope(response, params, ListEnvelope(items, envelopeTotal))

        val futureVisited = ListBuffer.empty[PageParams]
        val futureTotals  = ListBuffer.empty[Option[Int]]
        val futureOutcome = settled(PageWalk.all(start) { params =>
          futureVisited.append(params)
          val page = buildPage(params)
          futureTotals.append(page.totalCount)
          Future.successful(page)
        })

        val attemptVisited = ListBuffer.empty[PageParams]
        val attemptTotals  = ListBuffer.empty[Option[Int]]
        val attemptOutcome = settled(PageWalk.attempt.all(start) { params =>
          attemptVisited.append(params)
          val page = buildPage(params)
          attemptTotals.append(page.totalCount)
          Future.successful(Right(page))
        })

        val expectedItems = mode match
          case EnvelopeTotalMode.BothAbsent => Vector.range(0, math.min(served, total))
          case _                            => Vector.range(0, total)
        val needed        = if total == 0 then 1 else (total + served - 1) / served
        val maxRequests   = mode match
          case EnvelopeTotalMode.BothAbsent => 1
          case _                            => needed + 1
        val requested     = futureVisited.toVector

        Prop
          .propBoolean(futureOutcome.equals(Success(expectedItems)))
          .label(s"future items mismatch for mode=$mode total=$total served=$served") &&
        Prop
          .propBoolean(attemptOutcome.equals(Success(Right(expectedItems))))
          .label(s"attempt items mismatch for mode=$mode total=$total served=$served") &&
        Prop.propBoolean(requested.equals(attemptVisited.toVector)).label("future/attempt visited parity") &&
        Prop.propBoolean(requested.size <= maxRequests).label(s"${requested.size} requests for limit $maxRequests") &&
        Prop
          .propBoolean(requested.map(_.page.value).equals(Vector.range(1, requested.size + 1)))
          .label("sequential pages") &&
        Prop.propBoolean(requested.forall(_.size.equals(requestedSize))).label("page size preserved") &&
        Prop.propBoolean(futureTotals.toVector.forall(_.equals(expectedTotal))).label("future totalCount metadata") &&
        Prop.propBoolean(attemptTotals.toVector.forall(_.equals(expectedTotal))).label("attempt totalCount metadata")
    }

  property("deferred-async walks under QueuedExecutionContext fetch strictly sequentially and match sync walks"):
    forAll(chainGen) { fixture =>
      val syncVisited = ListBuffer.empty[PageNumber]
      val syncOutcome = settled(PageWalk.all(fixture.start) { params =>
        syncVisited.append(params.page)
        Future.successful(fixture.pageAt(params))
      })

      val ec          = QueuedExecutionContext()
      val asyncVisits = ListBuffer.empty[PageNumber]
      val inFlight    = AtomicInteger(0)
      val maxInFlight = AtomicInteger(0)
      val asyncFuture = PageWalk.all(fixture.start) { params =>
        val active  = inFlight.incrementAndGet()
        maxInFlight.accumulateAndGet(active, math.max).discard
        asyncVisits.append(params.page)
        val promise = Promise[Page[Int]]()
        ec.execute: () =>
          inFlight.decrementAndGet().discard
          promise.success(fixture.pageAt(params)).discard
        promise.future
      }(using ec)

      val zeroBeforeDrain = asyncVisits.isEmpty && inFlight.get() == 0 && asyncFuture.value.isEmpty
      ec.runAll()

      val attemptEc       = QueuedExecutionContext()
      val attemptVisits   = ListBuffer.empty[PageNumber]
      val attemptInFlight = AtomicInteger(0)
      val attemptMax      = AtomicInteger(0)
      val attemptFuture   = PageWalk.attempt.all(fixture.start) { params =>
        val active  = attemptInFlight.incrementAndGet()
        attemptMax.accumulateAndGet(active, math.max).discard
        attemptVisits.append(params.page)
        val promise = Promise[Either[CodebergError, Page[Int]]]()
        attemptEc.execute: () =>
          attemptInFlight.decrementAndGet().discard
          promise.success(Right(fixture.pageAt(params))).discard
        promise.future
      }(using attemptEc)

      val attemptZeroBeforeDrain =
        attemptVisits.isEmpty && attemptInFlight.get() == 0 && attemptFuture.value.isEmpty
      attemptEc.runAll()

      val expectedAttempt = syncOutcome.map(Right(_))

      Prop.propBoolean(zeroBeforeDrain).label("Future rail fetched eagerly before EC drain") &&
      Prop.propBoolean(attemptZeroBeforeDrain).label("Attempt rail fetched eagerly before EC drain") &&
      Prop.propBoolean(maxInFlight.get() == 1).label(s"Future rail overlapped fetches: max=${maxInFlight.get()}") &&
      Prop.propBoolean(attemptMax.get() == 1).label(s"Attempt rail overlapped fetches: max=${attemptMax.get()}") &&
      Prop.propBoolean(inFlight.get() == 0 && attemptInFlight.get() == 0).label("in-flight fetches leaked") &&
      Prop.propBoolean(
        asyncFuture.value.contains(syncOutcome)
      ).label(s"Future parity: ${asyncFuture.value} != $syncOutcome") &&
      Prop.propBoolean(attemptFuture.value.contains(expectedAttempt))
        .label(s"Attempt parity: ${attemptFuture.value} != $expectedAttempt") &&
      Prop.propBoolean(asyncVisits.toVector.equals(syncVisited.toVector)).label("Future visit order parity") &&
      Prop.propBoolean(attemptVisits.toVector.equals(syncVisited.toVector)).label("Attempt visit order parity")
    }

  private enum UnboundedPattern:
    case Linear
    case Step(delta: Int)
    case SelfCycle
    case ShortCycle(length: Int)

  private val unboundedGen: Gen[(Int, PageSize, UnboundedPattern)] =
    for
      startNum <- Gen.choose(1, 50)
      size     <- pageSizeGen
      pattern  <- Gen.oneOf(
                    Gen.const(UnboundedPattern.Linear),
                    Gen.choose(2, 5).map(UnboundedPattern.Step.apply),
                    Gen.const(UnboundedPattern.SelfCycle),
                    Gen.choose(2, 7).map(UnboundedPattern.ShortCycle.apply),
                  )
    yield (startNum, size, pattern)

  test("unbounded and cyclic rel=next links stop at PageWalk.MaxPages with WalkTruncated on both rails"):
    val prop = forAll(unboundedGen) {
      case (startNum, size, pattern) =>
        def nextPageOf(current: Int): Int = pattern match
          case UnboundedPattern.Linear          => current + 1
          case UnboundedPattern.Step(delta)     => current + delta
          case UnboundedPattern.SelfCycle       => current
          case UnboundedPattern.ShortCycle(len) => startNum + ((current - startNum + 1) % len)

        val expectedRefused: Int = pattern match
          case UnboundedPattern.Linear          => startNum + PageWalk.MaxPages
          case UnboundedPattern.Step(delta)     => startNum + delta * PageWalk.MaxPages
          case UnboundedPattern.SelfCycle       => startNum
          case UnboundedPattern.ShortCycle(len) => startNum + (PageWalk.MaxPages % len)

        def pageFor(params: PageParams): Page[Int] =
          val nextNum = nextPageOf(params.page.value)
          pattern match
            case UnboundedPattern.Linear    | UnboundedPattern.Step(_)       =>
              val link     =
                s"""<https://forge.example/api/v1/items?page=$nextNum&limit=${params.size.value}>; rel="next""""
              val response = CodebergResponse(200, Map("Link" -> List(link)), ResponseBody.utf8("[]"))
              Pages.from(response, params, Vector.empty[Int])
            case UnboundedPattern.SelfCycle | UnboundedPattern.ShortCycle(_) =>
              // Pages.from rejects non-increasing rel="next" links; pass cyclic Page values directly to verify
              // PageWalk's own MaxPages truncation guard independently of Pages.from.
              Page(Vector.empty[Int], params, None, Some(pageNumber(nextNum)), None)

        val start        = PageParams(pageNumber(startNum), size)
        val futureCalls  = AtomicInteger(0)
        val attemptCalls = AtomicInteger(0)

        val futureOutcome  = settled(PageWalk.fold(start, 0) { params =>
          futureCalls.incrementAndGet().discard
          Future.successful(pageFor(params))
        }((count, _) => count + 1))
        val attemptOutcome = settled(PageWalk.attempt.fold(start, 0) { params =>
          attemptCalls.incrementAndGet().discard
          Future.successful(Right(pageFor(params)))
        }((count, _) => count + 1))

        val expectedError = CodebergError.WalkTruncated(PageWalk.MaxPages, PageParams(pageNumber(expectedRefused), size))

        Prop.propBoolean(futureCalls.get() == PageWalk.MaxPages)
          .label(s"Future calls: ${futureCalls.get()} != ${PageWalk.MaxPages}") &&
        Prop.propBoolean(attemptCalls.get() == PageWalk.MaxPages)
          .label(s"Attempt calls: ${attemptCalls.get()} != ${PageWalk.MaxPages}") &&
        Prop.propBoolean(futureOutcome.equals(Failure(CodebergException(expectedError))))
          .label(s"Future outcome: $futureOutcome != $expectedError") &&
        Prop.propBoolean(attemptOutcome.equals(Success(Left(expectedError))))
          .label(s"Attempt outcome: $attemptOutcome != $expectedError")
    }

    val params = scalaCheckTestParameters
      .withMinSuccessfulTests(16)
      .withInitialSeed(Seed(PropertyBase.SeedValue))
    val result = Test.check(params, prop)
    assert(result.passed, Pretty.pretty(result))
