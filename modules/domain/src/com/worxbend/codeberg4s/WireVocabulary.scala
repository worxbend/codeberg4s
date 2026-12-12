package com.worxbend.codeberg4s

import com.worxbend.codeberg4s.syntax.discard

import scala.annotation.tailrec

import java.lang.StringBuilder as JStringBuilder

/** A closed set whose members each know the exact word Forgejo puts on the wire for them.
  *
  * Several of this library's enums are round-trippable: the same value is both decoded from a JSON field and written
  * back into a request. Before this trait existed each of them spelled that out twice — once as a `parse` matching wire
  * words to cases, once as a renderer matching cases back to wire words — and the two lists could drift apart without
  * the compiler noticing. Worse, the renderer was not even called the same thing everywhere: most enums named it
  * `wireName` and one named it `wireValue`.
  *
  * Extending this trait moves the wire word onto the case itself, so there is exactly one place where "this case is
  * spelled `dir`" is written down:
  *
  * ```scala
  * enum ContentKind(val wireName: String) extends WireVocabulary:
  *   case File      extends ContentKind("file")
  *   case Directory extends ContentKind("dir")
  *
  * object ContentKind:
  *   def parse(value: String): Option[ContentKind] = WireVocabulary.parse(values, value)
  * ```
  *
  * Only the enums that genuinely render '''and''' parse extend it. An enum this library merely decodes has no second
  * spelling to drift from, and giving it a renderer would mean inventing a word the API never asks for.
  */
trait WireVocabulary:

  /** The exact spelling Forgejo uses on the wire for this value. */
  def wireName: String

object WireVocabulary:

  /** Finds the member of `values` whose [[WireVocabulary.wireName]] matches `value`, or `None` if there is no match.
    *
    * The incoming string is trimmed and its ASCII letters lowercased before the comparison, so a field that arrives as
    * `" Public "` still resolves. Folding touches `A`-`Z` only, through [[asciiLowerCase]], which makes it independent
    * of the JVM's default locale: under a Turkish default locale `"PRIVATE".toLowerCase` yields `"prıvate"` with a
    * dotless `ı`, which would match nothing and turn a perfectly good response into a silent `None` on one machine and
    * not another. It also never maps a non-ASCII character onto an ASCII wire word, as `toLowerCase` does when it turns
    * the Kelvin sign `U+212A` into `k`.
    *
    * Answering `None` rather than failing is deliberate for every enum that uses this: a value Forgejo adds later must
    * cost the caller one field, not the whole payload it arrived in. Callers that cannot proceed without the value —
    * [[com.worxbend.codeberg4s.repositories.ContentKind]] is the example — turn that `None` into a decoding failure at
    * their own boundary.
    *
    * @param values
    *   every member of the enum, which is what its generated `values` gives you
    * @param value
    *   the raw string read off the wire
    */
  def parse[A <: WireVocabulary](values: Array[A], value: String): Option[A] =
    parseBy(values, value)(_.wireName)

  /** The rule of [[parse]], for enums that spell themselves through `spelling` rather than a `wireName` member. */
  private[codeberg4s] def parseBy[A](values: Array[A], value: String)(spelling: A => String): Option[A] =
    val trimmed                           = value.trim
    @tailrec def loop(at: Int): Option[A] =
      if at >= values.length then None
      else
        val member = values(at)
        if asciiEqualsIgnoreCase(spelling(member), trimmed) then Some(member)
        else loop(at + 1)
    loop(0)

  /** Builds a closed-set parser that captures `values` and each member's `spelling` once.
    *
    * Each lookup trims `value` and folds ASCII case only, returning a pre-allocated `Some(member)` or `None` without
    * cloning `values` or allocating per-call closures.
    */
  private[codeberg4s] def closedParser[A](values: Array[A])(spelling: A => String): String => Option[A] =
    val spellings = Array.tabulate(values.length)(at => spelling(values(at)))
    val options   = Array.tabulate[Option[A]](values.length)(at => Some(values(at)))
    value =>
      val trimmed                           = value.trim
      @tailrec def loop(at: Int): Option[A] =
        if at >= spellings.length then None
        else if asciiEqualsIgnoreCase(spellings(at), trimmed) then options(at)
        else loop(at + 1)
      loop(0)

  /** [[closedParser]] specialized for [[WireVocabulary]] members. */
  private[codeberg4s] def closedVocabularyParser[A <: WireVocabulary](values: Array[A]): String => Option[A] =
    closedParser(values)(_.wireName)

  /** Builds a total parser for an open enum whose unknown values are preserved verbatim (trimmed) in `other`.
    *
    * Known spellings are normalized with [[asciiLowerCase]] once when the parser is built, so incoming values only need
    * trimming and ASCII-lowercasing before a single map lookup.
    */
  private[codeberg4s] def openParser[A](known: IterableOnce[A])(spelling: A => String)(other: String => A)
      : String => A =
    val byWire = known.iterator.map(member => asciiLowerCase(spelling(member)) -> member).toMap
    value =>
      val trimmed = value.trim
      byWire.get(asciiLowerCase(trimmed)) match
        case Some(member) => member
        case None         => other(trimmed)

  /** Lowercases the ASCII letters `A`-`Z` of `value` and leaves every other character unchanged.
    *
    * Unlike `String.toLowerCase`, this cannot fold a non-ASCII lookalike such as the Kelvin sign `U+212A` onto an ASCII
    * wire word, and it does not depend on any locale.
    */
  private[codeberg4s] def asciiLowerCase(value: String): String =
    val length                            = value.length
    @tailrec def firstUpper(at: Int): Int =
      if at >= length then -1
      else
        val char = value.charAt(at)
        if char >= 'A' && char <= 'Z' then at
        else firstUpper(at + 1)

    val upperAt = firstUpper(0)
    if upperAt < 0 then value
    else
      val builder                         = JStringBuilder(length)
      builder.append(value, 0, upperAt).discard
      @tailrec def lower(at: Int): String =
        if at >= length then builder.toString
        else
          builder.append(asciiLowerChar(value.charAt(at))).discard
          lower(at + 1)
      lower(upperAt)

  /** Whether `char` is one of `0`-`9`, `a`-`f` or `A`-`F`.
    *
    * Spelled out as range comparisons rather than delegating to `Character.digit`, which also accepts non-ASCII decimal
    * digits of other Unicode scripts.
    */
  private[codeberg4s] def isAsciiHexDigit(char: Char): Boolean =
    (char >= '0' && char <= '9') ||
    (char >= 'a' && char <= 'f') ||
    (char >= 'A' && char <= 'F')

  /** Whether `left` and `right` have equal length and match when ASCII letters `A`-`Z` are folded to `a`-`z`. */
  private[codeberg4s] def asciiEqualsIgnoreCase(left: String, right: String): Boolean =
    val length = left.length
    if right.length < length || right.length > length then false
    else
      @tailrec def loop(at: Int): Boolean =
        if at >= length then true
        else
          val lc = asciiLowerChar(left.charAt(at))
          val rc = asciiLowerChar(right.charAt(at))
          if lc < rc || lc > rc then false
          else loop(at + 1)
      loop(0)

  private def asciiLowerChar(char: Char): Char =
    if char >= 'A' && char <= 'Z' then (char + ('a' - 'A')).toChar else char
