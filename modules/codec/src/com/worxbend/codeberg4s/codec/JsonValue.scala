package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.DiagnosticText
import com.worxbend.codeberg4s.syntax.discard

import com.github.plokhotnyuk.jsoniter_scala.core.{JsonReader, JsonValueCodec, JsonWriter}

import scala.annotation.tailrec

/** A parsed JSON document.
  *
  * jsoniter-scala derives a codec per target type and has no document model of its own, which is exactly right for a
  * schema you control — and exactly wrong for this one. `docs/HAZARDS.md` §1 measures that no response definition in
  * the pinned spec declares `required`, that `nullable` never appears, and that live payloads send JSON `null` for
  * fields the spec types as arrays and objects. A derived codec answers that by failing; a document model answers it by
  * letting [[JsonFields]] treat absent, `null` and wrong-kind as one and the same, and letting the DTO decide which
  * fields the domain actually needs.
  *
  * So the boundary is two steps rather than one: parse into this model, then assemble the DTO from it. The parse is
  * jsoniter's, through the hand-written [[JsonValue.codec]] below.
  *
  * ==Numbers come in two cases, and neither of them is a `Double`==
  *
  * The model before this one parsed every number as a `Double`, which silently loses precision above 2^53 — fine for
  * Forgejo's row ids today, but a latent defect rather than a decision. What replaced it made every number a
  * `BigDecimal`, which is exact and costs: measured with `scripts/alloc-bench.sh`, parsing a thousand small integers
  * allocated 88.5 bytes an element against 26.6 for the same array of booleans, so roughly sixty of those bytes were
  * the `BigDecimal` and the `java.math.BigDecimal` inside it. A response is mostly numbers, and every row id, count and
  * timestamp offset in it was paying that.
  *
  * So a number is now one of two cases:
  *
  *   - [[JsonValue.Int64]] holds a `Long`, and is what every scale-zero number in the 64-bit signed range becomes —
  *     every identifier, count and offset a Forgejo response carries, as well as exponent forms such as `1.2e1` whose
  *     exact `BigDecimal` has scale zero and fits in 64 bits;
  *   - [[JsonValue.Decimal]] holds a `BigDecimal`, and is what everything else becomes: any number with a non-zero
  *     scale (`12.0`, `2.5`, `7e2`) or a whole number outside the `Long` range. Still exact, still never a `Double`.
  *
  * Both [[Json.parse]] and [[JsonValue.Num]] apply this same scale-zero `Long`-range split, so rendering and parsing a
  * number agree on which case it lands in. [[JsonValue.Num]] builds and reads either one without a caller having to
  * know which.
  */
sealed trait JsonValue:

  /** Whether this is the JSON literal `null`. */
  def isNull: Boolean = this match
    case JsonValue.Null => true
    case _              => false

  /** The string, when this is one. */
  def strOpt: Option[String] = this match
    case JsonValue.Str(value) => Some(value)
    case _                    => None

  /** The number, when this is one, as an exact decimal.
    *
    * This builds a `BigDecimal` for an [[JsonValue.Int64]], which is the case almost every number a response carries
    * lands in — so it undoes, at this one call, the saving the two cases exist for. Reach for [[longOpt]] instead
    * whenever a `Long` is what the caller wanted anyway, which in this library it always is.
    */
  def numOpt: Option[BigDecimal] = this match
    case JsonValue.Int64(value)   => Some(BigDecimal(value))
    case JsonValue.Decimal(value) => Some(value)
    case _                        => None

  /** The number, when this is one and its whole part fits an `int64`, truncated toward zero.
    *
    * Truncation is what a wire `int64` field wants and what the previous accessor did — `numOpt.map(_.toLong)` — so a
    * fractional value still answers with its whole part rather than with `None`. What it does not do any more is wrap:
    * `BigDecimal.toLong` keeps the low 64 bits, so `9223372036854775808` — one past `Long.MaxValue` — used to read as
    * `Long.MinValue` and `1e30` as whatever its low bits happened to be, which is the quiet corruption of an identifier
    * this model exists to rule out. A whole part outside the `Long` range answers `None`, like a value of the wrong
    * kind. Nothing is allocated for an [[JsonValue.Int64]] beyond the `Option` itself.
    */
  def longOpt: Option[Long] = this match
    case JsonValue.Int64(value)   => Some(value)
    case JsonValue.Decimal(value) => JsonValue.wholePartAsLong(value)
    case _                        => None

  /** Whether this is a number, of either case. */
  def isNum: Boolean = this match
    case JsonValue.Int64(_) | JsonValue.Decimal(_) => true
    case _ => false

  /** The boolean, when this is one. */
  def boolOpt: Option[Boolean] = this match
    case JsonValue.Bool(true)  => JsonValue.SomeTrue
    case JsonValue.Bool(false) => JsonValue.SomeFalse
    case _                     => None

  /** The object's fields in document order, when this is an object. */
  def objOpt: Option[Vector[(String, JsonValue)]] = this match
    case JsonValue.Obj(fields) => Some(fields)
    case _                     => None

  /** The array's elements, when this is an array. */
  def arrOpt: Option[Vector[JsonValue]] = this match
    case JsonValue.Arr(values) => Some(values)
    case _                     => None

  /** The value at `name`, when this is an object that has it.
    *
    * Total, like every accessor here: an absent key, a non-object receiver and an explicit `null` are all `None`. There
    * is deliberately no throwing `apply`; a JSON document is remote input and this library has no accessor that can
    * fail on it.
    *
    * This takes the first field named `name`, which in a parsed document is also the only one: [[JsonValue.Obj]]
    * explains why a document that names a field twice is rejected instead of being read.
    */
  def field(name: String): Option[JsonValue] = this match
    case obj: JsonValue.Obj => obj.cachedFields.value(name)
    case _                  => None

  /** The object's field names in document order; empty when this is not an object. */
  def keys: Vector[String] = this match
    case JsonValue.Obj(fields) => fields.map((name, _) => name)
    case _                     => Vector.empty

  /** The JSON kind, for a failure message that says what was found rather than only what was wanted. */
  def kind: String = this match
    case JsonValue.Null    => "null"
    case JsonValue.Bool(_) => "a boolean"
    case JsonValue.Int64(_) | JsonValue.Decimal(_) => "a number"
    case JsonValue.Str(_) => "a string"
    case JsonValue.Arr(_) => "an array"
    case JsonValue.Obj(_) => "an object"

object JsonValue:

  /** The JSON literal `null`. Distinct from a Scala `null`, which this library never produces. */
  case object Null extends JsonValue

  final case class Bool(value: Boolean) extends JsonValue

  /** A scale-zero whole number that fits in 64 bits — the case nearly every number in a Forgejo response lands in.
    *
    * Both [[Json.parse]] and [[Num.apply]] place every `BigDecimal` of scale zero whose unscaled value fits in a `Long`
    * here. Plain integers such as `12` and scale-zero exponent forms such as `1.2e1` (whose `BigDecimal` has scale zero
    * and renders as `12`) become [[Int64]]; non-zero scales such as `12.0`, `2.5` and `7e2`, and scale-zero numbers
    * outside the `Long` range, stay [[Decimal]].
    *
    * '''Build one through [[Num]] rather than directly.''' [[Num.apply]] is what decides which of the two cases a value
    * belongs in, and the two are only ever distinguishable if that decision is made in one place:
    * `Decimal(BigDecimal(5))` renders as `5`, exactly as `Int64(5)` does, yet is a different value from it. This is the
    * same unpoliced invariant [[Obj]] carries about a repeated key, and it is unpoliced for the same reason — a
    * constructor cannot refuse a value that is perfectly well formed on its own.
    */
  final case class Int64(value: Long) extends JsonValue

  /** Every number that is not an [[Int64]]: any non-zero scale (`12.0`, `2.5`, `7e2`) or a scale-zero value outside the
    * `Long` range.
    *
    * Exact, and deliberately not a `Double` — the model this replaced parsed `9007199254740993` into a `Double` and
    * gave back `9007199254740992` without saying so.
    *
    * The note on [[Int64]] about building through [[Num]] applies here too, and matters more: handing this constructor
    * a scale-zero value inside the `Long` range produces a document that does not compare equal to the one
    * [[Json.parse]] reads back from its own rendering.
    */
  final case class Decimal(value: BigDecimal) extends JsonValue

  final case class Str(value: String) extends JsonValue

  final case class Arr(values: Vector[JsonValue]) extends JsonValue

  private[codec] val True: Bool                 = Bool(true)
  private[codec] val False: Bool                = Bool(false)
  private[codec] val EmptyStr: Str              = Str("")
  private[codec] val EmptyArr: Arr              = Arr(Vector.empty)
  private[codec] val EmptyObj: Obj              = Obj(Vector.empty)
  private[codec] val SomeTrue: Option[Boolean]  = Some(true)
  private[codec] val SomeFalse: Option[Boolean] = Some(false)

  private val Int64CacheMin: Long = -128L
  private val Int64CacheMax: Long = 127L

  private val Int64Cache: Array[Int64] =
    Array.tabulate(256)(offset => Int64(Int64CacheMin + offset.toLong))

  /** Returns a cached [[Int64]] singleton for values in `-128L..127L`, or a fresh instance otherwise. */
  private[codec] def int64(value: Long): Int64 =
    if value >= Int64CacheMin && value <= Int64CacheMax then Int64Cache((value - Int64CacheMin).toInt)
    else Int64(value)

  /** An object, keeping its fields in document order.
    *
    * Order is preserved because a request body is rendered from one of these, and a stable field order makes a recorded
    * request assertable.
    *
    * '''A repeated key is a rejected document, not a resolved one.''' JSON does not forbid `{"id":1,"id":2}`, and the
    * three ways of reading this type had drifted into three different answers for it: [[JsonValue.field]] scans and
    * finds the first, `fields.toMap` keeps the last, and [[Json.render]] writes both back out. Rather than pick a
    * winner, [[Json.parse]] refuses the document and says `duplicated field "id"`, so no value parsed by this library
    * ever carries a repeated key and the three readings cannot disagree.
    *
    * Refusing is the narrower promise, and it is the one this library can keep. Choosing a winner would mean silently
    * dropping a value the sender wrote, with no way for a caller to learn that it happened — the same trade
    * [[JsonDecoder.arrayOf]] already refuses when it fails a page rather than skip an element it cannot read. It is
    * also not the leniency `docs/HAZARDS.md` §1 argues for: that leniency is for wire shapes measured coming out of a
    * real Forgejo — `null` for an array, `""` for absent — whereas Forgejo serialises from Go structs and maps and
    * cannot emit a repeated key at all. A response that has one was rewritten between the server and here, which is
    * worth a failure rather than a guess.
    *
    * The one thing this does not police is an object built in code: the constructor takes the vector as given, and
    * [[Json.render]] writes whatever it is handed. Handing it a repeated key produces a request body this library would
    * refuse to read back, so do not.
    */
  final case class Obj(fields: Vector[(String, JsonValue)]) extends JsonValue:
    private[codec] lazy val cachedFields: JsonFields = JsonFields(fields)

  /** Builds and reads a number of either case, so that a caller who has one does not have to know which.
    *
    * This is the only constructor that keeps [[Int64]] and [[Decimal]] apart correctly, and it is why they were split
    * without every call site in the library having to change: `JsonValue.Num(7)` still builds a number and
    * `case JsonValue.Num(value)` still matches one.
    *
    * '''There is deliberately no overload from a `Double`.''' `NaN` and the two infinities are `Double`s with no JSON
    * spelling, so a constructor taking one could only refuse them by throwing — `BigDecimal(Double.NaN)` does exactly
    * that — and every constructor on this type is total. Nothing in the library holds a `Double` to begin with: every
    * number a request body carries is an identifier, a count or a duration, and all of them are already a `Long`. A
    * caller who genuinely starts from one goes through `BigDecimal.exact(value)` and the overload below, having first
    * decided what a non-finite value should become.
    */
  object Num:

    /** A whole number. */
    def apply(value: Long): JsonValue = int64(value)

    /** A whole number. */
    def apply(value: Int): JsonValue = int64(value.toLong)

    /** A number from an exact decimal, put into whichever case renders the same text back.
      *
      * A `BigDecimal` of scale zero that fits a `Long` writes itself as plain digits — `BigDecimal(5)` renders `5` — so
      * it becomes an [[Int64]] and parsing that rendering returns the same value. Everything else keeps its scale and
      * stays a [[Decimal]]: `BigDecimal("1.0")` renders `1.0`, `BigDecimal("1E+3")` renders `1E+3`, and both read back
      * as themselves.
      */
    def apply(value: BigDecimal): JsonValue =
      value.scale match
        case 0 =>
          val unscaled = value.bigDecimal.unscaledValue
          if unscaled.bitLength <= 63 then int64(unscaled.longValue)
          else Decimal(value)
        case _ => Decimal(value)

    /** The number, whichever case it is, as an exact decimal.
      *
      * Present so that `case JsonValue.Num(value)` keeps meaning what it meant when `Num` was a single case class
      * holding a `BigDecimal`. It allocates one for an [[Int64]], so a match that only wants a `Long` should say
      * [[JsonValue.longOpt]] or name the two cases instead.
      */
    def unapply(value: JsonValue): Option[BigDecimal] = value.numOpt

  object Arr:
    /** An array from any collection of values. */
    def from(values: IterableOnce[JsonValue]): Arr = Arr(Vector.from(values))

    /** An array written out element by element. */
    def apply(first: JsonValue, rest: JsonValue*): Arr = Arr(prependVector(first, rest))

  object Obj:
    /** An object from any collection of fields, keeping their order. */
    def from(fields: IterableOnce[(String, JsonValue)]): Obj = Obj(Vector.from(fields))

    /** An object written out field by field. */
    def apply(first: (String, JsonValue), rest: (String, JsonValue)*): Obj = Obj(prependVector(first, rest))

  private def prependVector[A](first: A, rest: Seq[A]): Vector[A] =
    if rest.isEmpty then Vector(first)
    else
      val builder = Vector.newBuilder[A]
      builder.sizeHint(rest, 1)
      builder.addOne(first)
      builder.addAll(rest)
      builder.result()

  private val MaxLongDigits: Long   = 19L
  private val MaxFastLongScale: Int = 18

  /** Converts an integer-valued `java.math.BigDecimal` to `Some(long)` when it fits a signed 64-bit `Long`, without
    * throwing `ArithmeticException` on out-of-range values.
    */
  private def exactLong(bd: java.math.BigDecimal): Option[Long] =
    val unscaled = bd.scale match
      case 0 => bd.unscaledValue
      case _ => bd.toBigInteger
    if unscaled.bitLength <= 63 then Some(unscaled.longValue)
    else None

  /** The whole part of `value` as a `Long`, or `None` when it does not fit one.
    *
    * Truncation first, then the range check, in that order: `9223372036854775807.5` has a whole part that fits and
    * answers `Long.MaxValue`, while `9223372036854775808` does not and answers `None`. Checking `bitLength <= 63` via
    * [[exactLong]] stops `toLong` keeping the low 64 bits of an out-of-range value without raising
    * `ArithmeticException`.
    *
    * Scale <= 0 is already whole, scales `1..18` use `java.math.BigDecimal`'s precomputed `long` powers of ten, and
    * larger positive scales slice the <= 19 integer digits directly from `unscaledValue` so inputs like `1.` + 500,000
    * zeros + `1` never compute `10^scale`. Shared by [[JsonValue.longOpt]] and [[JsonDecoder.long]], so the two readers
    * of a wire `int64` cannot disagree about what fits.
    */
  private[codec] def wholePartAsLong(value: BigDecimal): Option[Long] =
    val intDigits = value.precision.toLong - value.scale.toLong
    value.signum match
      case 0                                    => Some(0L)
      case _ if intDigits <= 0L                 => Some(0L)
      case _ if intDigits > MaxLongDigits       => None
      case _ if value.scale <= 0                => exactLong(value.bigDecimal)
      case _ if value.scale <= MaxFastLongScale =>
        exactLong(value.bigDecimal.setScale(0, java.math.RoundingMode.DOWN))
      case sign                                 =>
        val digits = value.bigDecimal.unscaledValue.abs.toString.substring(0, intDigits.toInt)
        if sign < 0 then s"-$digits".toLongOption else digits.toLongOption

  /** How many slots the hash index over an object of `fields` fields gets, for `fields` of at least one.
    *
    * The smallest power of two at least twice the field count, capped at `0x40000000`, so that a probe wraps with a
    * mask and the table stays at or under 50% load without over-allocating at exact power-of-two widths (16 fields get
    * 32 slots, 32 get 64, 64 get 128). Used by [[FieldIndex]], the one index behind both DTO field lookup and the
    * parser's repeated-key check.
    */
  private[codec] def indexSize(fields: Int): Int =
    if fields <= 1 then 2
    else if fields >= 0x20000000 then 0x40000000
    else Integer.highestOneBit((fields * 2) - 1) << 1

  /** How deep a document may nest before it is rejected.
    *
    * The reader below is recursive, so an adversarially nested body would otherwise exhaust the stack — a response is
    * remote input, and this library's whole failure contract is that a remote party cannot crash a caller. Forgejo's
    * deepest real payload is a pull request carrying two repositories carrying their owners, nowhere near this.
    */
  val MaxDepth: Int = 128

  /** How many fields an object may have before the repeated-key check stops comparing names and starts hashing them.
    *
    * Both strategies give the same answer; they cost differently. Comparing every pair allocates nothing and is the
    * cheaper of the two while an object is narrow, which the objects nested inside a response mostly are — a
    * repository's `permissions` has three fields and its `internal_tracker` three. The comparisons grow with the square
    * of the width, so a wide object gets a table instead, at the price of one array.
    *
    * Eight is where the pair count (28) stops being obviously smaller than the work of allocating and filling a table.
    * It is a cost split, not a limit: an object of any width is checked, and none is rejected for being wide.
    * [[JsonFields]] splits its field lookup at this same width, for the same reason.
    *
    * `inline` so that it is a compile-time constant rather than a field of this object. [[JsonFields.Empty]] builds a
    * view, which reads this threshold while objects are still initialising, and a plain `val` could read as zero.
    */
  private[codec] inline val MaxComparedFields = 8

  /** The jsoniter codec for the document model.
    *
    * Hand-written rather than derived: [[JsonValue]] is a recursive sum type whose `Obj` case is an ordered field list,
    * which no derivation config expresses.
    */
  given codec: JsonValueCodec[JsonValue] with

    override def nullValue: JsonValue = JsonValue.Null

    override def decodeValue(in: JsonReader, default: JsonValue): JsonValue = read(in, 0)

    override def encodeValue(value: JsonValue, out: JsonWriter): Unit = write(value, out)

  /** Returned by jsoniter only for a JSON null, which [[read]] intercepts first. Never observed. */
  private val UnreachableString: String = ""

  /** As [[UnreachableString]], for the number reader. */
  private val UnreachableNumber: java.lang.Number = java.lang.Long.valueOf(0L)

  private def read(in: JsonReader, depth: Int): JsonValue =
    if depth > MaxDepth then in.decodeError(s"the document nests deeper than $MaxDepth levels")
    else
      // `null`, `[` and `{` stay consumed: readNullOrError reads the remaining
      // "ull", and readArray/readObject start after the opening delimiter.
      // Strings, booleans and numbers re-read the leading token via jsoniter
      // and so roll it back first.
      in.nextToken() match
        case 'n' => in.readNullOrError(Null, "expected the literal null")
        // The argument to readString and readNumber is what jsoniter returns
        // for a JSON null. Generated codecs pass null there; these defaults are
        // unreachable instead, because the 'n' branch above has already taken
        // every null — which keeps a null literal out of the codebase.
        case '"' =>
          in.rollbackToken()
          val text = in.readString(UnreachableString)
          if text.isEmpty then EmptyStr else Str(text)
        case 't' | 'f' =>
          in.rollbackToken()
          if in.readBoolean() then True else False
        case '[' => readArray(in, depth)
        case '{' => readObject(in, depth)
        case _   => in.rollbackToken(); readNumber(in)

  /** Reads a number into whichever of the two number cases matches the canonical scale-zero `Long`-range split.
    *
    * `readNumber` is jsoniter's own answer to fast number parsing: it returns a `java.lang.Long` for a number written
    * without a fractional part or an exponent that fits in 64 bits, a `java.math.BigInteger` for one that does not, and
    * a `java.math.BigDecimal` for everything else. Reading a `BigDecimal` unconditionally, which is what this used to
    * do, is what made every row id cost one. A `java.math.BigDecimal` whose scale is zero and whose unscaled value fits
    * a signed 64-bit `Long` (for example `1.2e1`) is normalised to [[Int64]] so parsing agrees with [[Num.apply]] and
    * round-trips identically through [[Json.render]].
    *
    * Those three classes are the whole of what 2.45.0 returns — checked against the library rather than recalled. The
    * fourth branch is there because `java.lang.Number` is a plain abstract class that anyone may extend, so the match
    * has to be total; reaching it would mean jsoniter had grown a return type this reader does not know how to keep
    * exactly, and answering with an approximation is the one thing this type must not do.
    *
    * `readNumber` is called with `java.math.MathContext.UNLIMITED` together with jsoniter's default scale and digit
    * limits so fractional decimals wider than 34 digits keep exact precision instead of silently rounding under
    * `DECIMAL128`, while adversarial precision/scale inputs remain bounded.
    *
    * One allocation is left on this path and is jsoniter's rather than this reader's: the `java.lang.Long` it boxes to
    * return, which dies immediately. Avoiding it needs a look-ahead the reader interface does not offer — the only way
    * to it is to try `readLong` behind a mark and catch the failure, which hands a remote party a document that throws
    * once per fractional number.
    */
  private def readNumber(in: JsonReader): JsonValue =
    in.readNumber(
      UnreachableNumber,
      java.math.MathContext.UNLIMITED,
      JsonReader.bigDecimalScaleLimit,
      JsonReader.bigDecimalDigitsLimit,
    ) match
      case whole: java.lang.Long       => int64(whole.longValue)
      case exact: java.math.BigDecimal =>
        exact.scale match
          case 0 =>
            val unscaled = exact.unscaledValue
            if unscaled.bitLength <= 63 then int64(unscaled.longValue)
            else Decimal(BigDecimal(exact))
          case _ => Decimal(BigDecimal(exact))
      case big: java.math.BigInteger   => Decimal(BigDecimal(new java.math.BigDecimal(big)))
      case other                       => in.decodeError(s"read a number as an unsupported ${other.getClass.getName}")

  private def readArray(in: JsonReader, depth: Int): JsonValue =
    if in.isNextToken(']') then EmptyArr
    else
      in.rollbackToken()
      val values = Vector.newBuilder[JsonValue]

      @tailrec def loop(): Unit =
        values.addOne(read(in, depth + 1))
        if in.isNextToken(',') then loop()
        else if !in.isCurrentToken(']') then in.arrayEndOrCommaError()

      loop()
      Arr(values.result())

  private def readObject(in: JsonReader, depth: Int): JsonValue =
    if in.isNextToken('}') then EmptyObj
    else
      in.rollbackToken()
      val fields = Vector.newBuilder[(String, JsonValue)]

      @tailrec def loop(): Unit =
        val name = in.readKeyAsString()
        fields.addOne(name -> read(in, depth + 1))
        if in.isNextToken(',') then loop()
        else if !in.isCurrentToken('}') then in.objectEndOrCommaError()

      loop()
      val entries = fields.result()
      if entries.size <= MaxComparedFields then
        val duplicate = JsonFields.firstDuplicatePrefix(entries)
        if duplicate >= 0 then repeatedKeyError(in, entries(duplicate)._1)
        Obj(entries)
      else
        // Build cachedFields once so duplicate detection and downstream DTO projection share one FieldIndex.
        val obj       = Obj(entries)
        val duplicate = obj.cachedFields.firstDuplicate
        if duplicate >= 0 then repeatedKeyError(in, entries(duplicate)._1)
        obj

  private val HexDigits: String = "0123456789abcdef"

  private def needsKeyEscaping(c: Char): Boolean =
    c match
      case '"' | '\\' | '\u007F' => true
      case other => other < 0x20

  @tailrec
  private def firstEscapedKeyChar(text: String, index: Int): Int =
    if index >= text.length then -1
    else if needsKeyEscaping(text.charAt(index)) then index
    else firstEscapedKeyChar(text, index + 1)

  /** Bounds `name` to `Json.MaxReasonLength` and escapes control characters, quotes, and backslashes so repeated-key
    * diagnostics stay single-line and log-safe. Returns the bounded prefix unchanged (zero allocation) when all
    * characters are printable non-control characters other than `"` and `\`.
    */
  private def sanitizeKeyForError(name: String): String =
    val bounded = DiagnosticText.prefix(name, Json.MaxReasonLength)
    val first   = firstEscapedKeyChar(bounded, 0)
    if first < 0 then bounded
    else
      val escaped = new java.lang.StringBuilder(bounded.length + 8)
      escaped.append(bounded, 0, first).discard

      @tailrec def appendRest(index: Int): String =
        if index >= bounded.length || escaped.length >= Json.MaxReasonLength then escaped.toString
        else
          (bounded.charAt(index) match
            case '\n'                     => escaped.append("\\n")
            case '\r'                     => escaped.append("\\r")
            case '\t'                     => escaped.append("\\t")
            case '"'                      => escaped.append("\\\"")
            case '\\'                     => escaped.append("\\\\")
            case c if needsKeyEscaping(c) =>
              val code = c.toInt
              escaped
                .append("\\u00")
                .append(HexDigits.charAt((code >>> 4) & 0xF))
                .append(HexDigits.charAt(code & 0xF))
            case c                        =>
              escaped.append(c)
          ).discard
          appendRest(index + 1)

      DiagnosticText.prefix(appendRest(first), Json.MaxReasonLength)

  /** The failure a repeated field produces, worded as jsoniter's own `duplicatedKeyError` words it.
    *
    * That method is not called here because it formats the name out of the reader's character buffer, which by the time
    * an object is complete holds the last string the reader saw rather than the offending key. `name` is pre-bounded at
    * `Json.MaxReasonLength` and control-character escaped before building the message so an oversized or
    * control-bearing repeated key never allocates an unbounded exception string or breaks single-line diagnostics.
    */
  private def repeatedKeyError(in: JsonReader, name: String): Nothing =
    val sanitized = sanitizeKeyForError(name)
    in.decodeError(s"""duplicated field "$sanitized"""")

  /** `text` with every unpaired UTF-16 surrogate replaced by U+FFFD, which is what Go's `encoding/json` writes for
    * invalid text; jsoniter instead throws. Returns `text` itself, unallocated, when it is already well formed.
    */
  private def wellFormed(text: String): String =
    val first = firstUnpaired(text, 0)
    if first < 0 then text
    else
      val repaired                                        = new java.lang.StringBuilder(text.length)
      @tailrec def copy(from: Int, unpaired: Int): String =
        if unpaired < 0 then repaired.append(text, from, text.length).toString
        else
          repaired.append(text, from, unpaired).append('\uFFFD')
          copy(unpaired + 1, firstUnpaired(text, unpaired + 1))
      copy(0, first)

  /** The index of the first unpaired surrogate at or after `from`, or `-1`. Assumes `from` does not split a pair. */
  @tailrec private def firstUnpaired(text: String, from: Int): Int =
    if from >= text.length then -1
    else
      val unit = text.charAt(from)
      if Character.isHighSurrogate(unit) then
        if from + 1 < text.length && Character.isLowSurrogate(text.charAt(from + 1)) then firstUnpaired(text, from + 2)
        else from
      else if Character.isLowSurrogate(unit) then from
      else firstUnpaired(text, from + 1)

  private enum WriteFrame:
    case ArrayRest(values: Vector[JsonValue], index: Int)
    case ObjectRest(fields: Vector[(String, JsonValue)], index: Int)

  private def writeAtom(value: JsonValue, out: JsonWriter): Unit =
    value match
      case Null            => out.writeNull()
      case Bool(flag)      => out.writeVal(flag)
      case Int64(whole)    => out.writeVal(whole)
      case Decimal(number) => out.writeVal(number)
      case Str(text)       => out.writeVal(wellFormed(text))
      case Arr(_)          =>
        out.writeArrayStart()
        out.writeArrayEnd()
      case Obj(_)          =>
        out.writeObjectStart()
        out.writeObjectEnd()

  private def write(value: JsonValue, out: JsonWriter): Unit =
    @tailrec def writeArray(values: Vector[JsonValue], index: Int, tail: List[WriteFrame]): List[WriteFrame] =
      if index >= values.size then
        out.writeArrayEnd()
        tail
      else
        values(index) match
          case Arr(nested) if nested.nonEmpty =>
            out.writeArrayStart()
            writeArray(nested, 0, WriteFrame.ArrayRest(values, index + 1) :: tail)
          case Obj(nested) if nested.nonEmpty =>
            out.writeObjectStart()
            WriteFrame.ObjectRest(nested, 0) :: WriteFrame.ArrayRest(values, index + 1) :: tail
          case atom                           =>
            writeAtom(atom, out)
            writeArray(values, index + 1, tail)

    @tailrec def writeObject(
        fields: Vector[(String, JsonValue)],
        index: Int,
        tail: List[WriteFrame],
    ): List[WriteFrame] =
      if index >= fields.size then
        out.writeObjectEnd()
        tail
      else
        val (name, field) = fields(index)
        out.writeKey(wellFormed(name))
        field match
          case Arr(nested) if nested.nonEmpty =>
            out.writeArrayStart()
            WriteFrame.ArrayRest(nested, 0) :: WriteFrame.ObjectRest(fields, index + 1) :: tail
          case Obj(nested) if nested.nonEmpty =>
            out.writeObjectStart()
            writeObject(nested, 0, WriteFrame.ObjectRest(fields, index + 1) :: tail)
          case atom                           =>
            writeAtom(atom, out)
            writeObject(fields, index + 1, tail)

    @tailrec def loop(stack: List[WriteFrame]): Unit =
      stack match
        case Nil                                          => ()
        case WriteFrame.ArrayRest(values, index) :: tail  => loop(writeArray(values, index, tail))
        case WriteFrame.ObjectRest(fields, index) :: tail => loop(writeObject(fields, index, tail))

    value match
      case Arr(nested) if nested.nonEmpty =>
        out.writeArrayStart()
        loop(writeArray(nested, 0, Nil))
      case Obj(nested) if nested.nonEmpty =>
        out.writeObjectStart()
        loop(writeObject(nested, 0, Nil))
      case atom                           =>
        writeAtom(atom, out)
