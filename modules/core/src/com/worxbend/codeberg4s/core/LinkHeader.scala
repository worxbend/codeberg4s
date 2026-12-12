package com.worxbend.codeberg4s.core

import scala.annotation.tailrec

import java.util.Locale
import java.util.regex.Pattern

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

  // Compiled once, at class-initialisation time. Passing the pattern as a String to String#split would
  // make java.util.regex recompile it on every element of every header.
  private val Whitespace: Pattern = Pattern.compile("\\s+")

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
    elementsOf(value)
      .flatMap(entriesOf)
      .foldLeft(Map.empty[String, String]):
        case (found, (rel, target)) => if found.contains(rel) then found else found.updated(rel, target)

  /** The first value of the query parameter `name` in `target`, when it carries one.
    *
    * The value is returned exactly as it appears in the URI: nothing is percent-decoded, because the only parameter
    * this library reads out of a link is `page`, whose value is a decimal integer. A target with no query string, or
    * without the parameter, yields `None` rather than an error.
    */
  def queryParameter(target: String, name: String): Option[String] =
    val withoutFragment = stripFragment(target)
    val start           = withoutFragment.indexOf('?')
    if start < 0 then None
    else
      withoutFragment
        .substring(start + 1)
        .split('&')
        .iterator
        .flatMap(pairOf)
        .collectFirst { case (key, value) if key.equalsIgnoreCase(name) => value }

  private def stripFragment(uri: String): String =
    val fragment = uri.indexOf('#')
    if fragment < 0 then uri else uri.substring(0, fragment)

  private def pairOf(part: String): Option[(String, String)] =
    val separator = part.indexOf('=')
    if separator < 0 then None else Some((part.substring(0, separator).trim, part.substring(separator + 1).trim))

  /** Splits on the commas that separate elements, ignoring any comma inside an angle-bracketed target URI or inside a
    * quoted parameter value.
    */
  private def elementsOf(value: String): List[String] =
    outsideQuotes(value, ',', trackTarget = true)

  /** `value` split at every `separator` that stands outside a `<…>` target (when `trackTarget` is true) and outside a
    * `"…"` quoted string, trimmed, with empty pieces dropped.
    *
    * One splitter serves both the comma between elements and the semicolon between an element's parameters, so the
    * quoting rule cannot be honoured by one and forgotten by the other. A backslash inside a quoted string escapes the
    * character after it, as RFC 9110 §5.6.4's `quoted-pair` allows, so an escaped quote does not end the string.
    */
  private def outsideQuotes(value: String, separator: Char, trackTarget: Boolean): List[String] =
    split(value, separator, trackTarget, 0, 0, Scan.Plain, Nil).reverse.map(_.trim).filter(_.nonEmpty)

  /** The pieces of `value`, '''in reverse order''' — [[outsideQuotes]] puts them back.
    *
    * Prepending onto a list costs the same however long the list is, whereas appending walks it to the end, so a loop
    * that appends `k` times does work proportional to `k²`. Collecting in reverse and turning the result around once at
    * the end keeps the whole split proportional to the length of the header.
    */
  @tailrec
  private def split(
      value: String,
      separator: Char,
      trackTarget: Boolean,
      from: Int,
      at: Int,
      scan: Scan,
      reversed: List[String],
  ): List[String] =
    if at >= value.length then value.substring(from) :: reversed
    else
      (value.charAt(at), scan) match
        case ('\\', Scan.InQuotes) => split(value, separator, trackTarget, from, at + 2, scan, reversed)
        case ('"', Scan.Plain)     => split(value, separator, trackTarget, from, at + 1, Scan.InQuotes, reversed)
        case ('"', Scan.InQuotes)  => split(value, separator, trackTarget, from, at + 1, Scan.Plain, reversed)
        case ('<', Scan.Plain) if trackTarget =>
          split(value, separator, trackTarget, from, at + 1, Scan.InTarget, reversed)
        case ('>', Scan.InTarget) => split(value, separator, trackTarget, from, at + 1, Scan.Plain, reversed)
        case (found, Scan.Plain) if found.equals(separator) =>
          split(value, separator, trackTarget, at + 1, at + 1, Scan.Plain, value.substring(from, at) :: reversed)
        case _ => split(value, separator, trackTarget, from, at + 1, scan, reversed)

  /** Where [[split]] stands: outside both, inside a `<…>` target, or inside a `"…"` quoted string — never both. */
  private enum Scan:
    case Plain, InTarget, InQuotes

  private def entriesOf(element: String): List[(String, String)] =
    val found =
      for
        (target, paramsRaw) <- targetAndParamsOf(element)
        rels                <- relsOf(paramsRaw)
      yield rels.map(rel => (rel, target))
    found.getOrElse(Nil)

  private def targetAndParamsOf(element: String): Option[(String, String)] =
    val start = element.indexOf('<')
    val end   = if start < 0 then -1 else element.indexOf('>', start + 1)
    if start < 0 || end < 0 then None
    else
      val target = element.substring(start + 1, end).trim
      Option.when(target.nonEmpty)((target, element.substring(end + 1)))

  private def relsOf(paramsRaw: String): Option[List[String]] =
    parametersOf(paramsRaw)
      // equalsIgnoreCase rather than ==, because RFC 5988 parameter names are
      // case-insensitive and .scalafix.conf bans universal equality.
      .collectFirst { case (name, value) if name.equalsIgnoreCase(RelParameter) => unquote(value) }
      .map(declared => Whitespace.split(declared).toList.map(_.toLowerCase(Locale.ROOT)).filter(_.nonEmpty))
      .filter(_.nonEmpty)

  /** The `name=value` parameters after the target, split on the semicolons that stand outside quoted values. */
  private def parametersOf(paramsRaw: String): List[(String, String)] =
    outsideQuotes(paramsRaw, ';', trackTarget = false).flatMap(part => pairOf(part).toList)

  private def unquote(value: String): String =
    if value.length >= 2 && value.startsWith("\"") && value.endsWith("\"") then value.substring(1, value.length - 1)
    else value
