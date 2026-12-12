package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.WireVocabulary
import com.worxbend.codeberg4s.paging.PageNumber
import com.worxbend.codeberg4s.syntax.discard

import scala.annotation.tailrec
import scala.collection.immutable.TreeMap
import scala.collection.mutable
import scala.concurrent.duration.{DurationInt, FiniteDuration}

import java.util.Locale

/** One HTTP response, described independently of any HTTP library.
  *
  * Every accessor on this type parses defensively. Forgejo omits `x-total-count` on several list endpoints, some
  * reverse proxies rewrite `Retry-After` into a date, and a self-hosted instance behind a gateway may send neither: a
  * missing or malformed header is always `None` and never an error, because a client that fails a repository listing
  * because a header was unparseable is worse than one that paginates without a total.
  *
  * @param status
  *   the HTTP status code, including `5xx` — a status is never a transport failure
  * @param headers
  *   response headers keyed by '''lowercased''' name; a key maps to every value the server sent for it, in order.
  *   [[CodebergResponse.apply]] lowercases whatever keys it is given, so an adapter may hand over names as they arrived
  *   on the wire and every accessor here still matches case-insensitively. Only `CodebergResponse(...)` (that is,
  *   [[CodebergResponse.apply]]) normalises; `new CodebergResponse(...)` and `copy` keep keys exactly as given, so a
  *   caller using either must pass lowercase names
  * @param body
  *   the response body as the bytes that arrived, with the charset the response declared for them; empty for a `204`.
  *   See [[ResponseBody]] for why this is not a `String`
  */
final case class CodebergResponse(status: Int, headers: Map[String, List[String]], body: ResponseBody):

  /** The first value of `name`, matched case-insensitively.
    *
    * Both sides are lowercased before the lookup — the keys by [[CodebergResponse.apply]] when the response was built,
    * the name here — so `header("X-Total-Count")` finds a header the adapter stored as `x-total-count` or as
    * `X-Total-Count`. A header present but blank counts as absent, since that is what a gateway that strips a value
    * leaves behind. The returned value is trimmed.
    */
  def header(name: String): Option[String] =
    rawHeader(name).map(_.trim).filter(_.nonEmpty)

  private def rawHeader(name: String): Option[String] =
    headers.get(CodebergResponse.normalizeHeaderName(name)).flatMap(_.headOption)

  /** How many items the whole collection holds, from `x-total-count`.
    *
    * `None` means the instance did not say — never zero, and never an error. A value that is not a non-negative decimal
    * integer is treated as absent.
    */
  def totalCount: Option[Int] =
    header(CodebergResponse.TotalCountHeader).flatMap(CodebergResponse.nonNegativeInt)

  /** How long the server asked the client to wait, from `Retry-After`.
    *
    * Only the delta-seconds form is understood; the HTTP-date form is treated as absent, because honouring it needs a
    * trustworthy clock on both ends and Forgejo sends seconds. What the retry engine does with the value depends on the
    * policy's maximum delay — see [[RetryEngine]]: a hint within it is waited for exactly, and a hint beyond it ends
    * the call so the caller can schedule the wait themselves. A delta-seconds too large for an `Int` is read as
    * `Int.MaxValue` seconds, as RFC 9111 §1.2.2 requires, so it lands beyond any maximum delay and ends the call.
    */
  def retryAfter: Option[FiniteDuration] =
    header(CodebergResponse.RetryAfterHeader).flatMap(CodebergResponse.delaySeconds).map(_.seconds)

  /** The instance's correlation id, from `x-request-id`, when it sent one. Copied into every failure's call context. */
  def requestId: Option[String] =
    header(CodebergResponse.RequestIdHeader)

  /** The unnormalized first value, so diagnostic scrubbing precedes whitespace normalization. */
  private[core] def rawRequestId: Option[String] = rawHeader(CodebergResponse.RequestIdHeader)

  /** Every RFC 5988 link the response carried, keyed by lowercased relation type.
    *
    * All values of the `Link` header are considered, not just the first: a proxy is allowed to split one header into
    * several, and the RFC says the result is the same as if they had been joined with commas. An unreadable header
    * yields an empty map — see [[LinkHeader]] for why that is never an error.
    *
    * The header is parsed the first time this is read and the result is kept, because [[nextPage]], [[prevPage]] and
    * [[lastPage]] all go through it and page one alone would otherwise parse the same string three times.
    */
  lazy val links: Map[String, String] =
    headers.get(LinkHeader.Name) match
      case None | Some(Nil) => Map.empty
      case Some(raw :: Nil) => LinkHeader.parse(raw)
      case Some(values)     => LinkHeader.parse(values.mkString(","))

  /** The page number of `rel="next"`, and nothing else.
    *
    * This reports the `Link` relation only. `None` means the response offered no readable `rel="next"`, not that the
    * collection ended: several Forgejo listings send `x-total-count` and no `Link` header at all. The full
    * end-of-collection rule, which falls back to the total, is [[Pages.from]] and [[Pages.fromEnvelope]]. Never infer
    * the end from the page size either: the instance clamps `limit` to its own maximum while still echoing the
    * requested limit in the `Link` header, so a short page does not mean the last page, and a page past the end comes
    * back as `200` with `[]` rather than `404`.
    */
  def nextPage: Option[PageNumber] =
    pageOfRel(LinkHeader.Next)

  /** The page number of `rel="prev"`, accepting `rel="previous"` as a synonym. `None` when the response offered none. */
  def prevPage: Option[PageNumber] =
    pageOfRel(LinkHeader.Prev).orElse(pageOfRel(LinkHeader.Previous))

  /** The page number of `rel="last"`, when the instance advertised one.
    *
    * Useful for reporting progress, never for deciding when to stop: an instance behind a proxy that drops the header
    * still paginates correctly, and the two-signal rule in [[Pages]] decides that.
    */
  def lastPage: Option[PageNumber] =
    pageOfRel(LinkHeader.Last)

  /** Masks sensitive header values so credentials such as `Set-Cookie` never reach diagnostic strings through
    * `toString`.
    */
  override def toString: String =
    val safeHeaders = Redaction.headerMap(headers)
    s"CodebergResponse($status,$safeHeaders,$body)"

  private def pageOfRel(rel: String): Option[PageNumber] =
    links.get(rel).flatMap(CodebergResponse.pageIn)

object CodebergResponse:

  /** Builds a response, lowercasing every header name so that lookups are case-insensitive whatever the adapter did.
    *
    * HTTP header names are case-insensitive, and the two wire formats disagree about the case they arrive in: HTTP/2
    * lowercases everything, HTTP/1.1 keeps whatever the server wrote. Normalising here rather than trusting each
    * [[HttpPort]] to do it means a port — or a test — can pass names exactly as they arrived and
    * [[CodebergResponse.header]] still finds them. Two names differing only in case are one header, so their values are
    * joined; a map whose keys are already lowercase is used as it is.
    *
    * @param status
    *   the HTTP status code
    * @param headers
    *   the response headers, keyed by name in any case, each mapped to every value sent for it in order
    * @param body
    *   the response body
    */
  def apply(status: Int, headers: Map[String, List[String]], body: ResponseBody): CodebergResponse =
    new CodebergResponse(status, lowercased(headers), body)

  /** The header carrying the size of the whole collection. */
  val TotalCountHeader: String = "x-total-count"

  /** The header carrying the server-requested backoff. */
  val RetryAfterHeader: String = "retry-after"

  /** The header carrying the instance's correlation id. */
  val RequestIdHeader: String = "x-request-id"

  /** The query parameter Forgejo takes the one-based page index from. */
  val PageParameter: String = "page"

  /** True when `value` is one or more ASCII digits: no sign, and no other Unicode decimal digits. */
  private def asciiDigits(value: String): Boolean =
    value.nonEmpty && value.forall(c => c >= '0' && c <= '9')

  private def nonNegativeInt(value: String): Option[Int] =
    Option.when(asciiDigits(value))(value).flatMap(_.toIntOption)

  /** Delta-seconds per RFC 9111 §1.2.2: an all-digit value too large for an `Int` saturates rather than vanishing. */
  private def delaySeconds(value: String): Option[Int] =
    Option.when(asciiDigits(value))(value.toIntOption.getOrElse(Int.MaxValue))

  /** `headers` with every key lowercased, merging keys that differed only in case. Left untouched when nothing needs
    * lowercasing, which is the common case and costs one pass over the keys rather than a rebuilt map.
    */
  private def lowercased(headers: Map[String, List[String]]): Map[String, List[String]] =
    if headers.isEmpty || allLowercase(headers.keysIterator) then headers
    else buildLowercased(headers.iterator)

  @tailrec
  private def allLowercase(keys: Iterator[String]): Boolean =
    if !keys.hasNext then true
    else
      val key = keys.next()
      if key.equals(normalizeHeaderName(key)) then allLowercase(keys)
      else false

  private def buildLowercased(entries: Iterator[(String, List[String])]): TreeMap[String, List[String]] =
    groupHeaders(entries)(_._1, (entry, existing) => existing.reverse_:::(entry._2))

  /** Lowercases an HTTP header name with ASCII folding, falling back to `Locale.ROOT` only when non-ASCII characters
    * appear.
    */
  private[codeberg4s] def normalizeHeaderName(name: String): String =
    @tailrec
    def loop(index: Int, hasAsciiUpper: Boolean): String =
      if index >= name.length then
        if hasAsciiUpper then WireVocabulary.asciiLowerCase(name)
        else name
      else
        val char = name.charAt(index)
        if char > 0x7F then name.toLowerCase(Locale.ROOT)
        else loop(index + 1, hasAsciiUpper || (char >= 'A' && char <= 'Z'))
    loop(0, false)

  /** Accumulates header entries into a collision-safe, lowercased `TreeMap`, reversing multi-value lists once when
    * freezing so repeated values preserve wire order without O(k^2) appends or repeated immutable map updates.
    */
  private[codeberg4s] def groupHeaders[A](
      entries: Iterator[A],
  )(
      name: A => String,
      prepend: (A, List[String]) => List[String],
  ): TreeMap[String, List[String]] =
    if !entries.hasNext then TreeMap.empty[String, List[String]]
    else
      val acc                         = mutable.TreeMap.empty[String, List[String]]
      @tailrec def accumulate(): Unit =
        if entries.hasNext then
          val entry    = entries.next()
          val key      = normalizeHeaderName(name(entry))
          val existing = acc.getOrElse(key, Nil)
          acc.update(key, prepend(entry, existing))
          accumulate()
      accumulate()
      val builder                     = TreeMap.newBuilder[String, List[String]]
      acc.foreach: (key, reversed) =>
        val ordered = reversed match
          case _ :: Nil => reversed
          case _        => reversed.reverse
        builder.addOne(key -> ordered).discard
      builder.result()

  /** The `page` parameter of a link target as a validated page number, absent when the target carries none or carries
    * something that is not a page index.
    */
  private def pageIn(target: String): Option[PageNumber] =
    LinkHeader
      .queryParameter(target, PageParameter)
      .flatMap(nonNegativeInt)
      .flatMap(number => PageNumber.from(number).toOption)
