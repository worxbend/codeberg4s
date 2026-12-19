package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.core.{Decode, DecodeFailure, ResponseBody}
import com.worxbend.codeberg4s.{CodebergConfig, DiagnosticText, JsonPath, TrimmedText}

import com.github.plokhotnyuk.jsoniter_scala.core.{ReaderConfig, readFromArray, readFromString, writeToString}

import scala.annotation.tailrec
import scala.util.control.NonFatal

/** The single door between a response body and a wire DTO.
  *
  * Nothing else in this library asks jsoniter to read anything. Keeping the call in one place is what lets the module
  * promise that a decoding failure is always a [[com.worxbend.codeberg4s.core.DecodeFailure]] value and never an
  * escaping `JsonReaderException` — the promise ADR-0003 makes and `SCALA_CODE_STYLE.md` restates as "malformed and
  * unexpected JSON produces a failure value, never an exception".
  *
  * '''Bytes are the primary input shape.''' A response arrives as bytes and jsoniter reads bytes, so the pair of entry
  * points that take an `Array[Byte]` is the one the request pipeline uses; the `String` overloads exist for the callers
  * that genuinely start from text and pay a UTF-8 encoding to join the same path.
  *
  * '''Where a path comes from.''' Decoding is two steps: jsoniter parses the body into [[JsonValue]], then the DTO
  * assembles itself from that document. Only the first step can fail structurally, and when it does the problem is the
  * document as a whole, so the failure carries [[com.worxbend.codeberg4s.JsonPath.Root]]. A field the domain genuinely
  * needs is reported by the DTO's own `toDomain`, which names it — `$.owner.login`, `$[2].sha` — because the DTO knows
  * which field it wanted and the parser does not. That is a better division than the previous one, where a path was
  * reverse-engineered from a tracing visitor's rendered string.
  *
  * The failure carries no body text: the request pipeline owns the body and adds the bounded snippet when it lifts the
  * failure into [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]].
  */
object Json:

  /** Upper bound, in characters, on the reason text taken from a parser exception.
    *
    * jsoniter's messages embed a hex dump of the bytes around the failure, which is exactly the sort of thing that must
    * not become a payload dump in a log line.
    */
  val MaxReasonLength: Int = 200

  /** How large a body, and how long a single string inside it, the parser accepts: twice
    * [[com.worxbend.codeberg4s.CodebergConfig.DefaultMaxResponseBodyBytes]].
    *
    * '''This is coupled to `maxResponseBodyBytes`, and the coupling runs one way.''' The transport refuses a response
    * past that bound before any of it reaches this parser, so under the default configuration nothing this size is ever
    * parsed and the parser's own bound never fires. It exists because jsoniter has its own, smaller default —
    * `maxCharBufSize` is 4,194,304 characters in 2.45.0 — and a body well inside the transport's bound could carry one
    * string past it: a `contents` or `blob` response holds a whole file as one base64 string, so a file of about three
    * mebibytes was answered with a `DecodeFailure` that said nothing about size. A string can never hold more
    * characters than the body held bytes, so a character bound equal to the byte bound covers every string the
    * transport lets through.
    *
    * The factor of two is headroom for a consumer who raises `maxResponseBodyBytes` moderately. One who raises it past
    * this figure gets the old failure back — `too long string exceeded 'maxCharBufSize'` — for a body between the two
    * bounds, which is why the two are stated next to each other here rather than tuned independently.
    */
  val MaxParsedBytes: Int = (2L * CodebergConfig.DefaultMaxResponseBodyBytes).toInt

  /** Parsing is configured to keep the message short and free of payload, and to accept what the transport accepts.
    *
    * `appendHexDumpToParseException` is off because a hex dump of a response body is payload, and this library's
    * failures are logged. [[JsonValue.MaxDepth]], checked in `JsonValue.read`, is the only nesting guard; jsoniter's
    * `ReaderConfig` has no depth setting.
    *
    * `maxCharBufSize` is the bound that matters for size — see [[MaxParsedBytes]]. `maxBufSize` is set to the same
    * figure for the record rather than for effect: it bounds the byte buffer jsoniter '''grows''' while reading from an
    * `InputStream`, and both entry points below hand it a complete array — `readFromString` encodes to one first —
    * which it adopts as the buffer without consulting the bound at all. Checked against the 2.45.0 bytecode: the only
    * caller of `maxBufSize` is the reader's private `growBuf`, which the array path never reaches.
    */
  private val Config: ReaderConfig =
    ReaderConfig
      .withAppendHexDumpToParseException(false)
      .withMaxBufSize(MaxParsedBytes)
      .withMaxCharBufSize(MaxParsedBytes)
      .withPreferredBufSize(1 << 14)

  /** Decodes a body into `A`, from the bytes that arrived.
    *
    * This is the shape the request pipeline uses. jsoniter — like every JSON parser worth using — reads bytes, so
    * handing it the bytes is the direct route; handing it a `String` makes it encode that `String` back into a `byte[]`
    * before it can start, which is a full copy of the payload for nothing.
    *
    * '''Never throws.''' Everything jsoniter can raise — a body that is not JSON, a truncated body, an empty body, a
    * document nested past [[JsonValue.MaxDepth]] — is caught and returned as a
    * [[com.worxbend.codeberg4s.core.DecodeFailure]] whose `message` is the parser's own explanation trimmed to
    * [[MaxReasonLength]].
    *
    * @param body
    *   the raw response body as UTF-8 bytes, exactly as received
    */
  def decode[A](body: Array[Byte])(using decoder: JsonDecoder[A]): Either[DecodeFailure, A] =
    parse(body).flatMap(decoder.decode)

  /** Decodes a body given as text.
    *
    * Kept for the callers that genuinely hold a `String` and not bytes — the error-payload parser, which is handed
    * already-decoded text, and tests written against a literal. It encodes to UTF-8 and then parses, so prefer the
    * `Array[Byte]` overload wherever the bytes are still available.
    *
    * @param body
    *   the raw response body as text, exactly as received
    */
  def decode[A](body: String)(using decoder: JsonDecoder[A]): Either[DecodeFailure, A] =
    parse(body).flatMap(decoder.decode)

  /** The same decoding, as the [[com.worxbend.codeberg4s.core.Decode]] port core consumes.
    *
    * Use this to hand a DTO to a use case without core learning that jsoniter exists. Instances are stateless and safe
    * to share between threads.
    *
    * Reads [[com.worxbend.codeberg4s.core.ResponseBody.utf8Bytes]] rather than the raw bytes, because JSON is UTF-8 by
    * RFC 8259 §8.1 and jsoniter reads UTF-8 and nothing else. For every response Forgejo has ever sent, that is the
    * array the socket produced and no work happens at all; for a server that declared something else, it is a
    * transcoding, which is still right and merely slow.
    */
  def decoder[A](using JsonDecoder[A]): Decode[A] =
    (body: ResponseBody) => decode[A](body.utf8Bytes)

  /** Parses UTF-8 bytes into the document model, without interpreting it.
    *
    * The bare literal `null` is a successful parse producing [[JsonValue.Null]], not a `null` reference — which is the
    * whole reason this library models JSON rather than mapping it onto Scala types at the parser. Whether `null` is an
    * acceptable document is the decoder's question, and [[JsonDecoder.objectOf]] answers no.
    */
  def parse(body: Array[Byte]): Either[DecodeFailure, JsonValue] =
    read(readFromArray[JsonValue](body, Config)(using JsonValue.codec))

  /** [[parse]] for a body already held as text; it is encoded to UTF-8 and parsed. */
  def parse(body: String): Either[DecodeFailure, JsonValue] =
    read(readFromString[JsonValue](body, Config)(using JsonValue.codec))

  /** Renders a document to its compact wire form. The only place this library serialises JSON.
    *
    * An unpaired UTF-16 surrogate in a string or key is written as U+FFFD, which is what Forgejo's Go `encoding/json`
    * produces for invalid text, so render never throws.
    */
  def render(value: JsonValue): String =
    writeToString(value)(using JsonValue.codec)

  /** The promise that no `JsonReaderException` escapes, made once for both entry points.
    *
    * `parsed` is by-name so that the parse happens inside the `try` rather than at the call site, which is the whole
    * point of routing both overloads through here.
    */
  private inline def read(parsed: => JsonValue): Either[DecodeFailure, JsonValue] =
    try Right(parsed)
    catch case NonFatal(error) => Left(DecodeFailure(JsonPath.Root, reasonOf(error)))

  /** The one line a failure quotes from a parser exception: the first line of its message, bounded at
    * [[MaxReasonLength]], or the exception's class name when there is no message to quote.
    *
    * "No message to quote" covers a `null` message and an empty or blank one alike. The blank case matters because this
    * runs inside the `catch` in [[read]]: an earlier version took `linesIterator.next()` of the trimmed message, which
    * on an empty message throws `NoSuchElementException` from the very handler that exists to stop exceptions escaping.
    *
    * Package-visible so that case can be tested — nothing `parse` reads from bytes makes jsoniter raise a blank
    * message, so the guarantee has to be proved on the method itself.
    */
  private[codec] def reasonOf(error: Throwable): String =
    Option(error.getMessage) match
      case None      => bound(error.getClass.getName)
      case Some(raw) =>
        val lineStart  = skipLeadingPadding(raw, 0)
        val lineEnd    = firstLineTerminator(raw, lineStart)
        val trimmedEnd = skipTrailingPadding(raw, lineEnd, lineStart)
        if lineStart < trimmedEnd then
          val line =
            if lineStart <= 0 && trimmedEnd >= raw.length then raw
            else raw.substring(lineStart, trimmedEnd)
          bound(line)
        else bound(error.getClass.getName)

  private def isReasonPadding(char: Char): Boolean =
    char <= ' ' || TrimmedText.isUnicodeWhitespace(char) ||
    (char match
      case '\u0085' => true
      case _        => false)

  @tailrec
  private def skipLeadingPadding(text: String, index: Int): Int =
    if index >= text.length then text.length
    else if isReasonPadding(text.charAt(index)) then skipLeadingPadding(text, index + 1)
    else index

  @tailrec
  private def skipTrailingPadding(text: String, end: Int, start: Int): Int =
    if end <= start then start
    else if isReasonPadding(text.charAt(end - 1)) then skipTrailingPadding(text, end - 1, start)
    else end

  @tailrec
  private def firstLineTerminator(text: String, index: Int): Int =
    if index >= text.length then text.length
    else
      text.charAt(index) match
        case '\n' | '\r' | '\u0085' | '\u2028' | '\u2029' => index
        case _ => firstLineTerminator(text, index + 1)

  private[codec] def bound(line: String): String =
    DiagnosticText.bound(line, MaxReasonLength)
