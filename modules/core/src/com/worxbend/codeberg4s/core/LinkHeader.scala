package com.worxbend.codeberg4s.core

import scala.annotation.tailrec
import scala.collection.immutable.TreeMap

import java.util.Locale

/** RFC 5988 `Link` header parsing.
  *
  * `Link` is the authoritative pagination signal when it carries a readable paging relation; when it does not, the
  * `x-total-count` total takes over (see [[Pages]]). The page size is never a signal: the instance silently clamps
  * `limit` to its `max_response_items` setting — 50 on codeberg.org — while echoing the limit that was asked for back
  * in the `Link` header, so `items.size < requestedLimit` is a broken end-of-collection test: a caller asking for 100
  * gets 50 items on every page and would stop after the first.
  *
  * '''Failure contract.''' Parsing never fails. A header this object cannot read yields an empty map, and a single
  * unreadable element is skipped while its neighbours are still returned. A header is metadata about a response that
  * already succeeded; failing the call because a proxy rewrote it would turn a cosmetic problem into an outage.
  */
object LinkHeader:

  /** The header name, lowercased to match the keys a transport adapter normalises response headers to. */
  val Name: String = "link"

  /** The relation type of the following page. */
  val Next: String = "next"

  /** The relation type of the preceding page, as Forgejo spells it. */
  val Prev: String = "prev"

  /** The relation type of the preceding page as some proxies spell it; accepted as a synonym for [[Prev]]. */
  val Previous: String = "previous"

  /** The relation type of the first page. */
  val First: String = "first"

  /** The relation type of the final page. */
  val Last: String = "last"

  private val RelParameter: String = "rel"

  /** Parses a raw `Link` header value into a map from relation type to target URI.
    *
    * Relation types are lowercased, because RFC 8288 defines them case-insensitively. An element declaring several
    * space-separated relation types contributes one entry per type. When a relation type appears twice the first
    * occurrence wins, which is what a client following the header in document order would do.
    *
    * Both quoted and unquoted `rel` values are accepted — the quotes are optional per the RFC and Forgejo happens to
    * send them — and elements may be separated by a comma with or without surrounding space. A comma inside the
    * angle-bracketed target does not split an element, and neither a comma nor a semicolon inside a quoted parameter
    * value does: `title="a, b; c"` is one parameter of one element, as RFC 8288 §3 requires, so a proxy that decorates
    * the header with such a title cannot make this parser lose the `rel` that follows it.
    *
    * @param value
    *   the raw header value, possibly several headers already joined with commas
    * @return
    *   the readable links, empty when nothing in `value` could be read
    */
  def parse(value: String): Map[String, String] =
    if value.isBlank then Map.empty
    else parseInto(value, TreeMap.empty)

  /** Parses multiple `Link` header field-lines into a single map, preserving first-occurrence-wins across lines without
    * comma concatenation so a malformed line cannot swallow its neighbours.
    */
  private[core] def parseAll(values: List[String]): Map[String, String] =
    @tailrec def parseLines(remaining: List[String], acc: TreeMap[String, String]): Map[String, String] =
      remaining match
        case Nil           => acc
        case value :: rest => parseLines(rest, if value.isBlank then acc else parseInto(value, acc))

    parseLines(values, TreeMap.empty)

  private def parseInto(value: String, initial: TreeMap[String, String]): TreeMap[String, String] =
    @tailrec def parseElements(elements: List[String], acc: TreeMap[String, String]): TreeMap[String, String] =
      elements match
        case Nil             => acc
        case element :: rest => parseElements(rest, addElement(element, acc))

    parseElements(HeaderParameters.splitElements(value), initial)

  /** The first value of the query parameter `name` in `target`, when it carries one.
    *
    * The value is returned exactly as it appears in the URI: nothing is percent-decoded, because the only parameter
    * this library reads out of a link is `page`, whose value is a decimal integer. A target with no query string, or
    * without the parameter, yields `None` rather than an error.
    */
  def queryParameter(target: String, name: String): Option[String] =
    val fragment   = target.indexOf('#')
    val queryLimit = if fragment < 0 then target.length else fragment
    val start      = target.indexOf('?')
    if start < 0 || start >= queryLimit then None
    else
      @tailrec def scanQuery(at: Int): Option[String] =
        if at >= queryLimit then None
        else
          val amp = target.indexOf('&', at)
          val end = if amp < 0 || amp > queryLimit then queryLimit else amp
          val eq  = target.indexOf('=', at)
          if eq >= at && eq < end && HeaderParameters.keyEqualsIgnoreCase(target, at, eq, name) then
            Some(HeaderParameters.trimmedSubstring(target, eq + 1, end))
          else if amp < 0 || end >= queryLimit then None
          else scanQuery(amp + 1)

      scanQuery(start + 1)

  private def addElement(element: String, acc: TreeMap[String, String]): TreeMap[String, String] =
    val start = element.indexOf('<')
    val end   = if start < 0 then -1 else element.indexOf('>', start + 1)
    if start < 0 || end < 0 then acc
    else
      val target = HeaderParameters.trimmedSubstring(element, start + 1, end)
      if target.isEmpty then acc
      else
        HeaderParameters.findParameterFrom(element, end + 1, RelParameter) match
          case None           => acc
          case Some(declared) => addTokens(declared, target, acc)

  private def addTokens(declared: String, target: String, initial: TreeMap[String, String]): TreeMap[String, String] =
    val length = declared.length

    @tailrec def skipWhitespace(index: Int): Int =
      if index >= length || !declared.charAt(index).isWhitespace then index
      else skipWhitespace(index + 1)

    @tailrec def scanToken(index: Int): Int =
      if index >= length || declared.charAt(index).isWhitespace then index
      else scanToken(index + 1)

    @tailrec def scanRelations(index: Int, acc: TreeMap[String, String]): TreeMap[String, String] =
      val start = skipWhitespace(index)
      if start >= length then acc
      else
        val end     = scanToken(start)
        val rel     = declared.substring(start, end).toLowerCase(Locale.ROOT)
        val nextAcc = if acc.contains(rel) then acc else acc.updated(rel, target)
        scanRelations(end, nextAcc)

    scanRelations(0, initial)
