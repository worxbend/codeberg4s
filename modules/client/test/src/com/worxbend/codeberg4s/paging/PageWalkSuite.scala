package com.worxbend.codeberg4s.paging

import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.CodebergException
import com.worxbend.codeberg4s.client.QueuedExecutionContext
import com.worxbend.codeberg4s.core.CodebergResponse
import com.worxbend.codeberg4s.core.Pages
import com.worxbend.codeberg4s.core.ResponseBody
import com.worxbend.codeberg4s.syntax.discard

import munit.FunSuite

import scala.collection.mutable.ListBuffer
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Success

import java.util.concurrent.atomic.AtomicInteger

/** [[PageWalk]] — the generic walk every paged listing shares.
  *
  * The behaviour worth pinning is the termination rule. Forgejo clamps `limit` to 50 while echoing the requested value
  * in `Link`, so a walk that stopped when a page came back short would stop after the first page of a listing the
  * caller asked 100 items for. Several tests below would pass under that broken rule, and several would not; the ones
  * that would not are the point.
  */
final class PageWalkSuite extends FunSuite:

  private given ExecutionContext = ExecutionContext.parasitic

  /** Serves pages `1..count`, each carrying `size` items, offering a next page until the last. */
  private final class Listing(count: Int, size: Int):
    private val seen = ListBuffer.empty[Int]

    def fetch(params: PageParams): Future[Page[Int]] =
      val number = params.page.value
      seen.append(number)
      val start  = (number - 1) * size
      val items  = Vector.range(start, start + size)
      val next   = if number < count then PageNumber.from(number + 1).toOption else None
      Future.successful(Page(items, params, Some(count * size), next, None))

    def requested: List[Int] = seen.toList

  private def await[A](future: Future[A]): A =
    future.value match
      case Some(result) => result.get
      case None         => fail("the future had not completed under the parasitic execution context")

  test("all gathers every item across every page, in order"):
    val listing = Listing(count = 3, size = 4)

    val items = await(PageWalk.all(PageParams.First)(listing.fetch))

    assertEquals(items, Vector.range(0, 12))

  test("all visits each page exactly once, in order"):
    val listing = Listing(count = 4, size = 2)

    await(PageWalk.all(PageParams.First)(listing.fetch)).discard

    assertEquals(listing.requested, List(1, 2, 3, 4))

  test("a single page terminates without asking for a second"):
    val listing = Listing(count = 1, size = 5)

    val items = await(PageWalk.all(PageParams.First)(listing.fetch))

    assertEquals(items, Vector.range(0, 5))
    assertEquals(listing.requested, List(1))

  test("an empty listing yields nothing and asks once"):
    val listing = Listing(count = 1, size = 0)

    val items = await(PageWalk.all(PageParams.First)(listing.fetch))

    assertEquals(items, Vector.empty)
    assertEquals(listing.requested, List(1))

  test("the walk continues while a next page is offered, even when a page is short"):
    // This is the regression the whole helper exists for. Page one carries two
    // items where the caller asked for a larger window, because Forgejo clamps
    // limit; a walk that stopped on a short page would return four items here.
    def fetch(params: PageParams): Future[Page[Int]] =
      val number = params.page.value
      val next   = if number < 3 then PageNumber.from(number + 1).toOption else None
      Future.successful(Page(Vector(number * 10, number * 10 + 1), params, None, next, None))

    val items = await(PageWalk.all(PageParams.First)(fetch))

    assertEquals(items, Vector(10, 11, 20, 21, 30, 31))

  test("the walk stops when no next page is offered, however full the last page is"):
    def fetch(params: PageParams): Future[Page[Int]] =
      Future.successful(Page(Vector.fill(50)(1), params, None, None, None))

    val items = await(PageWalk.all(PageParams.First)(fetch))

    assertEquals(items.size, 50)

  test("the walk terminates on pages whose next page was synthesised from X-Total-Count, gathering everything"):
    // Seven items, served three at a time by an endpoint that sets X-Total-Count
    // and never Link. Page three serves the last one; the arithmetic cannot tell
    // it from a clamped middle page, so a fourth page is asked for, comes back
    // empty, and ends the walk. The cost is one spare request; the alternative
    // was stopping after page one.
    val visited = ListBuffer.empty[Int]

    def fetch(params: PageParams): Future[Page[Int]] =
      val number   = params.page.value
      visited.append(number)
      val items    = Vector.range((number - 1) * 3, math.min(number * 3, 7))
      val response = CodebergResponse(200, Map("X-Total-Count" -> List("7")), ResponseBody.utf8("[]"))
      Future.successful(Pages.from(response, params, items))

    val items = await(PageWalk.all(PageParams.First)(fetch))

    assertEquals(items, Vector.range(0, 7))
    assertEquals(visited.toList, List(1, 2, 3, 4))

  test("a fetch that throws instead of returning a Future fails the walk rather than escaping it"):
    val boom = IllegalStateException("client has been closed")

    val result = PageWalk.all(PageParams.First)((_: PageParams) => throw boom)

    assertEquals(result.value.flatMap(_.failed.toOption), Some(boom))

  test("a fetch that throws on a later page fails the walk the same way"):
    val boom = IllegalStateException("client has been closed")

    def fetch(params: PageParams): Future[Page[Int]] =
      if params.page.value >= 2 then throw boom
      else Future.successful(Page(Vector(1), params, None, PageNumber.from(2).toOption, None))

    val result = PageWalk.all(PageParams.First)(fetch)

    assertEquals(result.value.flatMap(_.failed.toOption), Some(boom))

  // A defect in the caller's step or onPage is not a failure of the listing, so
  // neither rail launders it into a CodebergError nobody can act on.
  for (entryPoint, walk) <- List[(String, (Listing, Throwable) => Future[?])](
                              "PageWalk.fold"    ->
                                ((listing, boom) =>
                                  PageWalk.fold(PageParams.First, 0)(listing.fetch)((_, _) => throw boom)
                                ),
                              "PageWalk.foreach" ->
                                ((listing, boom) => PageWalk.foreach(PageParams.First)(listing.fetch)(_ => throw boom)),
                              "attempt.fold"     ->
                                ((listing, boom) =>
                                  PageWalk.attempt.fold(PageParams.First, 0)(rightFetch(listing))((_, _) => throw boom)
                                ),
                              "attempt.foreach"  ->
                                ((listing, boom) =>
                                  PageWalk.attempt.foreach(PageParams.First)(rightFetch(listing))(_ => throw boom)
                                )
                            )
  do
    test(s"$entryPoint: a step that throws fails the Future and requests no further page"):
      val listing = Listing(count = 3, size = 2)
      val boom    = IllegalStateException("the fold cannot cope")

      val result = walk(listing, boom)

      assertEquals(result.value.flatMap(_.failed.toOption), Some(boom))
      assertEquals(listing.requested, List(1), "no further page is requested once the step has failed")

  for (variant, fetch) <- List[(String, Throwable => PageParams => Future[Either[CodebergError, Page[Int]]])](
                            "throws"                              -> (boom => _ => throw boom),
                            "returns a failed Future on page two" ->
                              (boom =>
                                params =>
                                  if params.page.value >= 2 then Future.failed(boom)
                                  else
                                    Future.successful(Right(Page(
                                      Vector(1),
                                      params,
                                      None,
                                      PageNumber.from(2).toOption,
                                      None
                                    )))
                              )
                          )
  do
    test(s"attempt.all: a fetch that $variant fails the Future rather than yielding a Left"):
      val boom = IllegalStateException("client has been closed")

      val result = PageWalk.attempt.all(PageParams.First)(fetch(boom))

      assertEquals(result.value.flatMap(_.failed.toOption), Some(boom))

  test("the page size the caller chose is carried to every page"):
    val requested = ListBuffer.empty[PageParams]

    def fetch(params: PageParams): Future[Page[Int]] =
      requested.append(params)
      val next = if params.page.value < 3 then PageNumber.from(params.page.value + 1).toOption else None
      Future.successful(Page(Vector.empty, params, None, next, None))

    val size  = pageSize(7)
    val start = PageParams(PageNumber.First, size)

    await(PageWalk.all(start)(fetch)).discard

    assertEquals(requested.toList.map(_.size), List(size, size, size))

  test("fold threads state through every page"):
    val listing = Listing(count = 3, size = 2)

    val total = await(PageWalk.fold(PageParams.First, 0)(listing.fetch)((sum, page) => sum + page.items.size))

    assertEquals(total, 6)

  test("fold sees whole pages, so it can read the reported total"):
    val listing = Listing(count = 2, size = 3)

    val totals = await(
      PageWalk.fold(PageParams.First, Vector.empty[Option[Int]])(listing.fetch)((seen, page) =>
        seen :+ page.totalCount
      )
    )

    assertEquals(totals, Vector(Some(6), Some(6)))

  test("fold does not accumulate items, so a large walk stays bounded"):
    val listing = Listing(count = 100, size = 50)

    val counted = await(PageWalk.fold(PageParams.First, 0)(listing.fetch)((count, page) => count + page.items.size))

    assertEquals(counted, 5000)

  test("foreach runs the effect once per page"):
    val listing = Listing(count = 3, size = 2)
    val sizes   = ListBuffer.empty[Int]

    await(PageWalk.foreach(PageParams.First)(listing.fetch)(page => sizes.append(page.items.size).discard))

    assertEquals(sizes.toList, List(2, 2, 2))

  test("a failing page fails the whole walk"):
    val boom = RuntimeException("page two is unavailable")

    def fetch(params: PageParams): Future[Page[Int]] =
      if params.page.value >= 2 then Future.failed(boom)
      else Future.successful(Page(Vector(1), params, None, PageNumber.from(2).toOption, None))

    val result = PageWalk.all(PageParams.First)(fetch)

    assertEquals(result.value.flatMap(_.failed.toOption), Some(boom))

  test("hitting the page cap fails rather than returning the pages gathered so far"):
    // Bounded rather than trusted: a misbehaving or misconfigured instance that
    // never stops offering rel="next" must not hang the caller's process. The
    // defect this replaced: the cap returned the accumulated state, which is the
    // same shape a complete walk returns. A caller could not tell a listing of
    // ten thousand pages from one of ten thousand and one.
    val visited = ListBuffer.empty[Int]

    def fetch(params: PageParams): Future[Page[Int]] =
      visited.append(params.page.value)
      Future.successful(Page(Vector(1), params, None, PageNumber.from(params.page.value + 1).toOption, None))

    val result              = PageWalk.fold(PageParams.First, 0)(fetch)((count, page) => count + page.items.size)
    val expected: Throwable =
      CodebergException(CodebergError.WalkTruncated(PageWalk.MaxPages, PageParams(cappedPage, PageSize.Default)))

    assertEquals(visited.size, PageWalk.MaxPages)
    assertEquals(result.value.flatMap(_.failed.toOption), Some(expected))

  test("the truncation error resumes at the page the walk refused, keeping the caller's page size"):
    val size  = pageSize(7)
    val start = PageParams(PageNumber.First, size)

    def fetch(params: PageParams): Future[Page[Int]] =
      Future.successful(Page(Vector.empty, params, None, PageNumber.from(params.page.value + 1).toOption, None))

    val result = PageWalk.fold(start, 0)(fetch)((count, _) => count)

    result.value.flatMap(_.failed.toOption) match
      case Some(CodebergException(CodebergError.WalkTruncated(pagesVisited, resumeFrom))) =>
        assertEquals(pagesVisited, PageWalk.MaxPages)
        assertEquals(resumeFrom.page, cappedPage)
        assertEquals(resumeFrom.size, size)
      case other                                                                          =>
        fail(s"expected a truncated walk, got $other")

  test("a listing that ends on the last page the cap allows is complete, not truncated"):
    // The boundary the cap must not get wrong. Exactly MaxPages pages arrive and
    // the last one offers nothing further, so the walk saw the whole collection
    // and there is nothing to report.
    def fetch(params: PageParams): Future[Page[Int]] =
      val next = if params.page.value < PageWalk.MaxPages then PageNumber.from(params.page.value + 1).toOption else None
      Future.successful(Page(Vector(1), params, None, next, None))

    val counted = await(PageWalk.fold(PageParams.First, 0)(fetch)((count, page) => count + page.items.size))

    assertEquals(counted, PageWalk.MaxPages)

  test("the attempt rail gathers every item across every page, in order"):
    val listing = Listing(count = 3, size = 4)

    val items = await(PageWalk.attempt.all(PageParams.First)(params => listing.fetch(params).map(Right(_))))

    assertEquals(items, Right(Vector.range(0, 12)))

  test("an error page yields a Left and stops the walk there"):
    // The mirror of "a failing page fails the whole walk". The rails differ in
    // how the failure is spelled, never in which pages are visited.
    val visited = ListBuffer.empty[Int]
    val denied  = CodebergError.Validation("page", "the listing went away mid-walk")

    def fetch(params: PageParams): Future[Either[CodebergError, Page[Int]]] =
      visited.append(params.page.value)
      if params.page.value >= 2 then Future.successful(Left(denied))
      else Future.successful(Right(Page(Vector(1), params, None, PageNumber.from(2).toOption, None)))

    val result = await(PageWalk.attempt.fold(PageParams.First, 0)(fetch)((count, page) => count + page.items.size))

    assertEquals(result, Left(denied))
    assertEquals(visited.toList, List(1, 2))

  test("hitting the page cap yields Left(WalkTruncated) carrying the window to resume from"):
    val size  = pageSize(7)
    val start = PageParams(PageNumber.First, size)

    def fetch(params: PageParams): Future[Either[CodebergError, Page[Int]]] =
      Future.successful(Right(Page(Vector(1), params, None, PageNumber.from(params.page.value + 1).toOption, None)))

    val result = await(PageWalk.attempt.fold(start, 0)(fetch)((count, page) => count + page.items.size))

    assertEquals(result, Left(CodebergError.WalkTruncated(PageWalk.MaxPages, PageParams(cappedPage, size))))

  test("both rails follow the page the server offers, not the one after the page just fetched"):
    // Page one offers page three. A walk that stepped to page + 1 would ask for
    // page two here, which this listing never offered.
    val visited = ListBuffer.empty[Int]

    def fetch(params: PageParams): Future[Page[Int]] =
      val number = params.page.value
      visited.append(number)
      val next   = if number < 3 then PageNumber.from(3).toOption else None
      Future.successful(Page(Vector(number * 10, number * 10 + 1), params, None, next, None))

    val items = await(PageWalk.all(PageParams.First)(fetch))
    assertEquals(visited.toList, List(1, 3))
    assertEquals(items, Vector(10, 11, 30, 31))

    visited.clear()
    val typed = await(PageWalk.attempt.all(PageParams.First)(params => fetch(params).map(Right(_))))
    assertEquals(visited.toList, List(1, 3))
    assertEquals(typed, Right(Vector(10, 11, 30, 31)))

  test("the truncation window resumes at the page the last fetched page offered"):
    // Every page offers page + 2, so the last of MaxPages fetches is page
    // 2 * MaxPages - 1 and the refused offer is 2 * MaxPages + 1, not MaxPages + 1.
    def fetch(params: PageParams): Future[Either[CodebergError, Page[Int]]] =
      Future.successful(Right(Page(Vector(1), params, None, PageNumber.from(params.page.value + 2).toOption, None)))

    val result = await(PageWalk.attempt.fold(PageParams.First, 0)(fetch)((count, page) => count + page.items.size))

    result match
      case Left(CodebergError.WalkTruncated(pagesVisited, resumeFrom)) =>
        assertEquals(pagesVisited, PageWalk.MaxPages)
        assertEquals(resumeFrom.page.value, 2 * PageWalk.MaxPages + 1)
      case other                                                       => fail(s"expected a truncated walk, got $other")

  test("the attempt rail runs the effect once per page and reports success"):
    val listing = Listing(count = 3, size = 2)
    val sizes   = ListBuffer.empty[Int]

    val result = await(
      PageWalk.attempt.foreach(PageParams.First)(params => listing.fetch(params).map(Right(_)))(page =>
        sizes.append(page.items.size).discard
      )
    )

    assertEquals(result, Right(()))
    assertEquals(sizes.toList, List(2, 2, 2))

  test("convenience rail and attempt.all queue no extra per-page tasks vs attempt.fold and preserve deferred entry"):
    def measure[A](run: ExecutionContext => (Listing, Future[A])): (Int, A) =
      val queued            = QueuedExecutionContext()
      val dispatches        = AtomicInteger(0)
      val countingEc        = new ExecutionContext:
        override def execute(runnable: Runnable): Unit     =
          dispatches.incrementAndGet().discard
          queued.execute(runnable)
        override def reportFailure(cause: Throwable): Unit = queued.reportFailure(cause)
      val (listing, future) = run(countingEc)
      assertEquals(listing.requested, Nil, "first page fetch must remain deferred until the caller's EC runs")
      assertEquals(queued.queued, 1, "entry must defer via exactly one task on the caller's EC")
      queued.runAll()
      future.value match
        case Some(Success(value)) => (dispatches.get(), value)
        case other                => fail(s"walk did not succeed after draining QueuedExecutionContext: $other")

    val (baselineDispatches, baseline) = measure: ec =>
      val listing = Listing(count = 4, size = 2)
      val walk    = PageWalk.attempt.fold(PageParams.First, Vector.empty[Int])(params =>
        listing.fetch(params).map(Right(_))(using ExecutionContext.parasitic)
      )((acc, page) => acc ++ page.items)(using ec)
      (listing, walk)

    val (attemptAllDispatches, attemptAll) = measure: ec =>
      val listing = Listing(count = 4, size = 2)
      val walk    = PageWalk.attempt.all(PageParams.First)(params =>
        listing.fetch(params).map(Right(_))(using ExecutionContext.parasitic)
      )(using ec)
      (listing, walk)

    val (allDispatches, allItems) = measure: ec =>
      val listing = Listing(count = 4, size = 2)
      (listing, PageWalk.all(PageParams.First)(listing.fetch)(using ec))

    val (foldDispatches, folded) = measure: ec =>
      val listing = Listing(count = 4, size = 2)
      (listing, PageWalk.fold(PageParams.First, 0)(listing.fetch)((sum, page) => sum + page.items.size)(using ec))

    val (foreachDispatches, _) = measure: ec =>
      val listing = Listing(count = 4, size = 2)
      (listing, PageWalk.foreach(PageParams.First)(listing.fetch)(_ => ())(using ec))

    assertEquals(baseline, Right(Vector.range(0, 8)))
    assertEquals(attemptAll, Right(Vector.range(0, 8)))
    assertEquals(allItems, Vector.range(0, 8))
    assertEquals(folded, 8)
    assertEquals(attemptAllDispatches, baselineDispatches, "attempt.all queued extra tasks beyond attempt.fold")
    assertEquals(allDispatches, baselineDispatches, "PageWalk.all queued extra tasks beyond attempt.fold")
    assertEquals(foldDispatches, baselineDispatches, "PageWalk.fold queued extra tasks beyond attempt.fold")
    assertEquals(foreachDispatches, baselineDispatches, "PageWalk.foreach queued extra tasks beyond attempt.fold")

  /** `listing` served on the `.attempt` rail, every page a `Right`. */
  private def rightFetch(listing: Listing)(params: PageParams): Future[Either[CodebergError, Page[Int]]] =
    listing.fetch(params).map(Right(_))

  private def pageSize(value: Int): PageSize =
    PageSize.from(value).fold(error => fail(s"invalid PageSize fixture $value: $error"), identity)

  private def pageNumber(value: Int): PageNumber =
    PageNumber.from(value).fold(error => fail(s"invalid PageNumber fixture $value: $error"), identity)

  /** The page a capped walk is offered and declines: one past the last it fetched. */
  private val cappedPage: PageNumber =
    pageNumber(PageWalk.MaxPages + 1)
