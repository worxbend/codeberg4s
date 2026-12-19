package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.syntax.discard

import scala.annotation.tailrec
import scala.collection.immutable.TreeMap

/** A total, read-only view over the fields of one decoded JSON object.
  *
  * Every accessor answers `None` (or an empty collection) instead of failing, which is the only workable reading of the
  * Forgejo response contract: `docs/HAZARDS.md` §1 measures that **no** response definition in the pinned spec declares
  * `required` and that live payloads send JSON `null` for fields the spec types as arrays and objects. An accessor
  * therefore treats these three wire shapes as one and the same:
  *
  *   - the key is absent,
  *   - the key is present with the value `null`,
  *   - the key is present with a value of the wrong JSON kind.
  *
  * The third case is deliberate leniency, not an oversight. A single field that Forgejo starts sending as a string
  * instead of a number must not cost the caller the other sixty fields of the same object. What it must not do is
  * silently invent data: a field the domain genuinely needs is reported by the DTO's `toDomain`, which returns
  * [[com.worxbend.codeberg4s.core.DecodeFailure]] naming the field. Structural failures — a body that is not JSON at
  * all, or an array where an object was expected — are still failures, and are reported by [[JsonDecoder.objectOf]]
  * before this view is ever built.
  *
  * ==Why this is the parser's own vector and not a map==
  *
  * [[JsonValue.Obj]] already holds an object's fields as a `Vector[(String, JsonValue)]` in document order, because a
  * request body is rendered from one of these and a stable field order makes a recorded request assertable. This view
  * used to copy that vector into a `Map` — once per object, at every level of every response — and then look fields up
  * by hash.
  *
  * Building the map was the single largest allocation in the decode path. Measured with `scripts/alloc-bench.sh` on a
  * page of fifty repositories: 1,944,816 bytes to decode the page, of which the `toMap` calls were 819,600 — 42% of the
  * whole decode, spent copying a list the parser had already built into a structure thrown away one object later.
  *
  * So the vector is kept and a field is found by looking through it. How it is looked through depends on how wide the
  * object is, and the split is the one [[JsonValue]] already makes for its repeated-key check, at the same width and
  * for the same reason:
  *
  *   - a narrow object has its names compared one after another. That allocates nothing and beats a hash lookup
  *     outright at this width, and most of the objects a Forgejo response nests are this narrow — a repository's
  *     `permissions` has three fields and its `internal_tracker` three.
  *   - a wide object has its field positions indexed by name hash once, at construction, and a lookup probes that index
  *     instead. This is what keeps a wide object off the quadratic path: `RepositoryDto` reads 63 fields out of a
  *     64-key object, and scanning for each of them would compare about two thousand names to assemble one repository.
  *     The original index's small `Array[Int]` added 35,200 bytes on that fifty-repository page, leaving a historical
  *     saving of 785,200 bytes. The bounded collision index also carries private metadata; compare the current normal
  *     workload benchmark rather than treating that older allocation measurement as a current guarantee.
  *
  * '''No field can be shadowed by another.''' Both strategies answer with the *first* field of a given name — a scan
  * because it stops there, the index because a repeated name retains its earlier position — and [[JsonValue.field]]
  * answers the same way. The question does not arise in a parsed document at all: [[Json.parse]] rejects one that names
  * a field twice, for the reasons set out on [[JsonValue.Obj]].
  *
  * Wide indexes cap linear probing and switch hostile collision clusters to ordered positions; see [[FieldIndex]].
  * Instances are immutable and safe to share.
  *
  * @param entries
  *   the object's fields in document order, named as they were on the wire (snake_case)
  */
final case class JsonFields(entries: Vector[(String, JsonValue)]):

  /** Bounded name index for a wide object, absent for a narrow one; see `JsonFields.index`. */
  private val index: Option[FieldIndex] = JsonFields.index(entries)

  private[codec] def firstDuplicate: Int =
    index match
      case Some(built) => built.firstDuplicate
      case None        => JsonFields.firstDuplicatePrefix(entries)

  /** The raw value at `name`, absent when the key is missing or explicitly `null`. */
  def value(name: String): Option[JsonValue] =
    val at = entryIndex(name)
    if at < 0 then None
    else
      entries(at)._2 match
        case JsonValue.Null => None
        case found          => Some(found)

  /** The position of the first field named `name`, or `-1` when the object has no such field. */
  private def entryIndex(name: String): Int =
    index match
      case None        => scanFor(name, 0)
      case Some(built) => built.lookup(entries, name)

  /** The position of the first field named `name` at or after `index`, or `-1`.
    *
    * An indexed loop rather than `entries.indexWhere`, because this runs once per field of every object of every
    * response and the closure `indexWhere` takes would be allocated at each of those call sites.
    */
  @tailrec
  private def scanFor(name: String, index: Int): Int =
    if index >= entries.length then -1
    else if entries(index)._1.contentEquals(name) then index
    else scanFor(name, index + 1)

  /** The string at `name`, verbatim — the empty string is preserved. Use [[text]] to fold Forgejo's `""`-for-absent
    * convention away.
    */
  def rawText(name: String): Option[String] =
    val at = entryIndex(name)
    if at < 0 then None
    else
      entries(at)._2 match
        case JsonValue.Str(value) => Some(value)
        case _                    => None

  /** The string at `name`, with blank treated as absent.
    *
    * Forgejo returns `""` rather than `null` for unset text — `login_name`, `language`, `location`, `website` and
    * `description` are all `""` on `golden/user/user-single.json`. Collapsing the two spellings here keeps the
    * distinction out of the domain.
    */
  def text(name: String): Option[String] =
    val at = entryIndex(name)
    if at < 0 then None
    else
      entries(at)._2 match
        case JsonValue.Str(value) if JsonFields.hasVisibleText(value, 0) => Some(value)
        case _                                                           => None

  /** The number at `name`, truncated to a `Long`; absent when it does not fit one.
    *
    * An identifier beyond 2^53 keeps its precision on the way through: the document model reads a whole number straight
    * into a `Long` and anything else into a `BigDecimal`, neither of which rounds. The model before it parsed every
    * number as a `Double` and would have lost the identifier silently. A whole number past `Long.MaxValue` is treated
    * like a value of the wrong kind rather than wrapped — see [[JsonValue.longOpt]] — so a field the domain needs then
    * fails at its own name in `toDomain` instead of arriving as a different identifier.
    */
  def number(name: String): Option[Long] =
    val at = entryIndex(name)
    if at < 0 then None
    else
      entries(at)._2 match
        case JsonValue.Int64(value)   => Some(value)
        case JsonValue.Decimal(value) => JsonValue.wholePartAsLong(value)
        case _                        => None

  /** The boolean at `name`. */
  def boolean(name: String): Option[Boolean] =
    val at = entryIndex(name)
    if at < 0 then None
    else
      entries(at)._2 match
        case JsonValue.Bool(true)  => JsonValue.SomeTrue
        case JsonValue.Bool(false) => JsonValue.SomeFalse
        case _                     => None

  /** The nested object at `name`, as another view. */
  def nested(name: String): Option[JsonFields] =
    val at = entryIndex(name)
    if at < 0 then None
    else
      entries(at)._2 match
        case obj: JsonValue.Obj => Some(obj.cachedFields)
        case _                  => None

  /** The elements of the array at `name`; empty when the key is absent, `null`, or not an array. */
  def values(name: String): Vector[JsonValue] =
    val at = entryIndex(name)
    if at < 0 then Vector.empty
    else
      entries(at)._2 match
        case JsonValue.Arr(elements) => elements
        case _                       => Vector.empty

  /** The elements of the array at `name` that are strings; non-strings are dropped rather than failing. */
  def texts(name: String): Vector[String] =
    val raw = values(name)
    if raw.isEmpty then Vector.empty
    else
      val builder = Vector.newBuilder[String]
      builder.sizeHint(raw.size)

      @tailrec def loop(at: Int): Vector[String] =
        if at >= raw.size then builder.result()
        else
          raw(at) match
            case JsonValue.Str(value) => builder.addOne(value)
            case _                    => ()
          loop(at + 1)

      loop(0)

  /** The elements of the array at `name` that are objects, each as another view. */
  def nestedAll(name: String): Vector[JsonFields] =
    mapObjects(name)(identity)

  /** Projects each object element of the array at `name` in a single pass, dropping non-objects. */
  private[codeberg4s] def mapObjects[A](name: String)(build: JsonFields => A): Vector[A] =
    val raw = values(name)
    if raw.isEmpty then Vector.empty
    else
      val builder = Vector.newBuilder[A]
      builder.sizeHint(raw.size)

      @tailrec def loop(at: Int): Vector[A] =
        if at >= raw.size then builder.result()
        else
          raw(at) match
            case obj: JsonValue.Obj => builder.addOne(build(obj.cachedFields))
            case _                  => ()
          loop(at + 1)

      loop(0)

  /** The nested object at `name` projected to its string-valued entries, dropping any non-string values. */
  private[codeberg4s] def stringMap(name: String): Map[String, String] =
    val at = entryIndex(name)
    if at < 0 then TreeMap.empty[String, String]
    else
      entries(at)._2 match
        case JsonValue.Obj(nestedEntries) =>
          val builder                                      = TreeMap.newBuilder[String, String]
          @tailrec def loop(pos: Int): Map[String, String] =
            if pos >= nestedEntries.size then builder.result()
            else
              nestedEntries(pos) match
                case (key, JsonValue.Str(text)) => builder.addOne(key -> text)
                case _                          => ()
              loop(pos + 1)
          loop(0)
        case _                            => TreeMap.empty[String, String]

  /** The fields as a map, for the few payloads whose keys are data rather than a schema.
    *
    * An EditorConfig response, a hook's `config` and a language breakdown all have keys the caller has never heard of
    * and must enumerate, and a map is the shape their DTO exposes. Everything else reads named fields through the
    * accessors above and must not call this: it copies the vector, which is the cost this type exists to avoid.
    *
    * A repeated key cannot reach here — [[Json.parse]] rejects the document first — so nothing is dropped by the copy.
    */
  def toMap: Map[String, JsonValue] =
    JsonFields.orderedMap(entries)

object JsonFields:

  /** An empty view — every accessor answers as though the object had no keys. */
  val Empty: JsonFields = JsonFields(Vector.empty)

  /** Returns the cached view for a parsed object without rebuilding its field index. */
  private[codeberg4s] def from(obj: JsonValue.Obj): JsonFields =
    obj.cachedFields

  /** Returns the index of the first repeated key in `entries` by pairwise comparison, or `-1` if all keys are distinct. */
  private[codec] def firstDuplicatePrefix(entries: Vector[(String, JsonValue)]): Int =
    val size                                                = entries.size
    @tailrec def scanDuplicate(pos: Int, earlier: Int): Int =
      if pos >= size then -1
      else if earlier >= pos then scanDuplicate(pos + 1, 0)
      else if entries(earlier)._1.contentEquals(entries(pos)._1) then pos
      else scanDuplicate(pos, earlier + 1)

    scanDuplicate(1, 0)

  /** Narrow views keep the allocation-free scan; wider views share the parser's bounded collision fallback.
    *
    * The split is [[JsonValue.MaxComparedFields]], the width the parser's repeated-key check splits at: below it
    * comparing names is cheaper than building and probing a table, and above it the comparisons grow with the square of
    * the width, because a DTO reads about as many fields as the object has. It is a cost split and not a limit.
    */
  private def index(entries: Vector[(String, JsonValue)]): Option[FieldIndex] =
    if entries.size <= JsonValue.MaxComparedFields then None else Some(FieldIndex.build(entries))

  /** Mirrors `String#trim.nonEmpty` (trims chars <= `' '`) without allocating a trimmed `String`. */
  @tailrec
  private def hasVisibleText(text: String, index: Int): Boolean =
    if index >= text.length then false
    else if text.charAt(index) > ' ' then true
    else hasVisibleText(text, index + 1)

  /** Builds a collision-safe `Map` from `entries` in O(n log n) time, avoiding `HashMap` hash-collision DoS. */
  private[codeberg4s] def orderedMap[V](entries: IterableOnce[(String, V)]): Map[String, V] =
    TreeMap.from(entries)

  /** Projects `entries` through `extract`, collecting present values into a collision-safe `Map`. */
  private[codeberg4s] def projectMap[A, V](entries: Vector[(String, A)])(extract: A => Option[V]): Map[String, V] =
    if entries.isEmpty then TreeMap.empty[String, V]
    else
      val builder = TreeMap.newBuilder[String, V]

      @tailrec def loop(at: Int): Map[String, V] =
        if at >= entries.size then builder.result()
        else
          entries(at) match
            case (key, value) =>
              extract(value) match
                case Some(projected) => builder.addOne(key -> projected).discard
                case None            => ()
          loop(at + 1)

      loop(0)

  /** Builds a decoder for a type assembled field by field from one JSON object.
    *
    * `build` must be total; every accessor above answers rather than fails, so it can be. The "is this even an object?"
    * question belongs to [[JsonDecoder.objectOf]], which rejects an array, a number, or the bare literal `null` with a
    * message naming what was found. A `null` in a field position is a different matter and is absence, per the
    * accessors above.
    *
    * @param build
    *   assembles the value from the object's fields
    */
  def reader[A](build: JsonFields => A): JsonDecoder[A] =
    JsonDecoder.objectOf(build)
