package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.SecretHash
import com.worxbend.codeberg4s.syntax.discard

import scala.annotation.tailrec
import scala.collection.immutable.VectorBuilder
import scala.util.hashing.MurmurHash3

/** Builds the JSON scalars and arrays a request body is made of.
  *
  * [[JsonValue.Num]] puts a whole number into the document model's `Long` case, so an `int64` identifier reaches the
  * wire exactly — a document model that held a `Double`, as an earlier one did, represents integers exactly only up to
  * 2^53. Building the scalars here rather than at each call site means the conversion happens once.
  *
  * The `domain → wire` counterpart of [[Wire]], which reads the other way. Every endpoint group that sends a body uses
  * it, so the spelling of an `int64` field is decided here rather than once per group.
  */
private[codeberg4s] object WireValues:

  /** One identifier as a JSON number. */
  def identifier(value: Long): JsonValue =
    JsonValue.Num(value)

  /** One whole number as a JSON number, for an `int64` wire field that is not an identifier — a duration in seconds,
    * say. Kept distinct from [[identifier]] so a reader of a request builder can tell which is which; the exactness
    * above applies to both.
    */
  def whole(value: Long): JsonValue =
    JsonValue.Num(value)

  /** A JSON array of identifiers, in the order given. */
  def identifiers(values: Vector[Long]): JsonValue =
    identifiersOf(values)(identity)

  /** A JSON array of identifiers extracted from `values`, in the order given, without intermediate vector allocation. */
  def identifiersOf[A](values: Vector[A])(extract: A => Long): JsonValue =
    arrayOf(values)(value => identifier(extract(value)))

  /** A JSON array of strings, in the order given. */
  def strings(values: Vector[String]): JsonValue =
    stringsOf(values)(identity)

  /** A JSON array of strings extracted from `values`, in the order given, without intermediate vector allocation. */
  def stringsOf[A](values: Vector[A])(extract: A => String): JsonValue =
    arrayOf(values)(value => str(extract(value)))

  /** Appends `key -> JsonValue.Str(value)` to `builder` when `value` is present. */
  def appendStr(builder: VectorBuilder[(String, JsonValue)], key: String, value: Option[String]): Unit =
    appendValue(builder, key, value)(str)

  /** Appends `key -> JsonValue.Str(extract(value))` to `builder` when `value` is present. */
  def appendStrOf[A](builder: VectorBuilder[(String, JsonValue)], key: String, value: Option[A])(
      extract: A => String
  ): Unit =
    value match
      case Some(present) => builder.addOne(key -> str(extract(present))).discard
      case None          => ()

  /** The cached JSON boolean singleton for `value`, avoiding per-field `JsonValue.Bool` allocation. */
  def bool(value: Boolean): JsonValue =
    if value then JsonValue.True else JsonValue.False

  /** The cached empty JSON object singleton. */
  val EmptyObj: JsonValue.Obj = JsonValue.EmptyObj

  /** The compact wire rendering of an empty JSON object. */
  val EmptyObjJson: String = "{}"

  /** Appends `key -> JsonValue.Bool(value)` to `builder` when `value` is present. */
  def appendBool(builder: VectorBuilder[(String, JsonValue)], key: String, value: Option[Boolean]): Unit =
    value match
      case Some(true)  => builder.addOne(key -> JsonValue.True).discard
      case Some(false) => builder.addOne(key -> JsonValue.False).discard
      case None        => ()

  /** Appends `key -> JsonValue.Bool(true)` to `builder` when `flag` is `true`. */
  def appendTrue(builder: VectorBuilder[(String, JsonValue)], key: String, flag: Boolean): Unit =
    if flag then builder.addOne(key -> JsonValue.True).discard

  /** Appends `key -> WireValues.whole(value)` to `builder` when `value` is present. */
  def appendWhole(builder: VectorBuilder[(String, JsonValue)], key: String, value: Option[Long]): Unit =
    appendValue(builder, key, value)(whole)

  /** Appends `key -> WireValues.strings(values)` to `builder` when `values` is present. */
  def appendStrings(builder: VectorBuilder[(String, JsonValue)], key: String, values: Option[Vector[String]]): Unit =
    appendStringsOf(builder, key, values)(identity)

  /** Appends `key -> WireValues.stringsOf(values)(extract)` to `builder` when `values` is present. */
  def appendStringsOf[A](builder: VectorBuilder[(String, JsonValue)], key: String, values: Option[Vector[A]])(
      extract: A => String
  ): Unit =
    values match
      case Some(items) => builder.addOne(key -> stringsOf(items)(extract)).discard
      case None        => ()

  /** Appends `key -> WireValues.strings(values)` to `builder` when `values` is non-empty. */
  def appendNonEmptyStrings(builder: VectorBuilder[(String, JsonValue)], key: String, values: Vector[String]): Unit =
    appendNonEmptyStringsOf(builder, key, values)(identity)

  /** Appends `key -> WireValues.stringsOf(values)(extract)` to `builder` when `values` is non-empty. */
  def appendNonEmptyStringsOf[A](builder: VectorBuilder[(String, JsonValue)], key: String, values: Vector[A])(
      extract: A => String
  ): Unit =
    if values.nonEmpty then builder.addOne(key -> stringsOf(values)(extract)).discard

  /** Appends `key -> encode(value)` to `builder` when `value` is present. */
  def appendValue[A](
      builder: VectorBuilder[(String, JsonValue)],
      key: String,
      value: Option[A],
  )(encode: A => JsonValue): Unit =
    value match
      case Some(present) => builder.addOne(key -> encode(present)).discard
      case None          => ()

  private val SomeProductPrefixHash: Int = "Some".hashCode

  /** Hashes a case class `product`, routing the optional secret field at `secretFieldIndex` through
    * [[com.worxbend.codeberg4s.SecretHash.of]] instead of raw `String.hashCode`, without boxing `Some(Int)`.
    */
  def hashProductWithSecret(product: Product, secretFieldIndex: Int, secret: Option[String]): Int =
    val arity = product.productArity
    val seed  = MurmurHash3.mix(MurmurHash3.productSeed, product.productPrefix.hashCode)

    @tailrec
    def loop(index: Int, acc: Int): Int =
      if index >= arity then MurmurHash3.finalizeHash(acc, arity)
      else
        val elementHash =
          if index < secretFieldIndex || index > secretFieldIndex then product.productElement(index).##
          else
            secret match
              case Some(material) =>
                MurmurHash3.finalizeHash(
                  MurmurHash3.mix(
                    MurmurHash3.mix(MurmurHash3.productSeed, SomeProductPrefixHash),
                    SecretHash.of(material),
                  ),
                  1,
                )
              case None           => None.##
        loop(index + 1, MurmurHash3.mix(acc, elementHash))

    loop(0, seed)

  private def str(value: String): JsonValue =
    if value.isEmpty then JsonValue.EmptyStr else JsonValue.Str(value)

  private inline def arrayOf[A](values: Vector[A])(inline render: A => JsonValue): JsonValue =
    if values.isEmpty then JsonValue.EmptyArr
    else
      val builder                         = Vector.newBuilder[JsonValue]
      builder.sizeHint(values.size)
      @tailrec def loop(index: Int): Unit =
        if index < values.size then
          builder.addOne(render(values(index))).discard
          loop(index + 1)
      loop(0)
      JsonValue.Arr(builder.result())
