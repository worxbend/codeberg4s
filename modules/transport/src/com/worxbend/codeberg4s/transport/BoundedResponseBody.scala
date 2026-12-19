package com.worxbend.codeberg4s.transport

import com.worxbend.codeberg4s.TransportCause
import com.worxbend.codeberg4s.core.{FailureCauses, TransportFailure}

import scala.annotation.tailrec
import scala.util.control.NonFatal

import java.io.InputStream
import java.util.Arrays

/** The adapter's incremental decoded-byte allocation boundary. */
private[transport] object BoundedResponseBody:

  /** The largest array the JDK grows a buffer to (the `ArraysSupport` soft maximum), not `Int.MaxValue`. */
  private[transport] val MaxArrayBytes: Long = Int.MaxValue.toLong - 8L

  /** The detail reported for a negative byte limit. The port refuses one before dialling; [[read]] refuses it too. */
  private[transport] val NegativeLimit: String = "response byte limit must not be negative"

  /** Reads decoded bytes incrementally, including one probe byte at the bound. The remaining Long is narrowed only
    * after capping it to the fixed buffer. Never allocate from a peer Content-Length or from the configured limit.
    * Closure is on reader exit (also with BackendStub), not at logical timeout; native sttp additionally owns
    * acquisition/decompression-failure cleanup. Nonfatal close failures cannot replace an established refusal or read
    * throwable (secondary exceptions are suppressed onto a nonfatal primary throwable, with self-suppression avoided).
    * Fatal primary read throwables take precedence over secondary close/interrupt failures without mutating either
    * throwable. Close failure after successful bytes is a failure. Fatal/interrupt cleanup causes, including boxed
    * causes, escape unmodified over nonfatal primary read throwables and structured refusals; an over-budget cause
    * chain is preserved rather than discarded.
    */
  def read(stream: InputStream, limit: Long): Either[TransportFailure, Array[Byte]] =
    // Capture even raw fatal read failures solely to attempt cleanup and rethrow;
    // never turn them into an ordinary transport refusal. Cleanup is outside this
    // try, so a failed close after success is not mistaken for a read failure.
    val outcome: Either[Throwable, Either[TransportFailure, Array[Byte]]] =
      try Right(readOpen(stream, limit))
      catch case primary: Throwable => Left(primary)
    outcome match
      case Left(primary) if isFatal(primary) => closeAfterFatal(stream, primary)
      case Left(primary)                     => closeAfterNonFatal(stream, primary)
      case Right(result)                     => closeAfterOutcome(stream, result)

  private def closeAfterFatal(stream: InputStream, primary: Throwable): Nothing =
    try stream.close()
    catch
      case _: InterruptedException => Thread.currentThread().interrupt()
      case _: Throwable            => ()
    // Foreign throwable identity, including fatal identity, is the contract.
    throw primary // scalafix:ok DisableSyntax

  private def closeAfterNonFatal(stream: InputStream, primary: Throwable): Nothing =
    try stream.close()
    catch
      case secondary: Throwable if secondary.eq(primary)                  => ()
      case NonFatal(secondary) if !FailureCauses.mustPropagate(secondary) => primary.addSuppressed(secondary)
      case secondary: Throwable if shouldKeepPrimary(primary, secondary)  =>
        secondary match
          case _: InterruptedException => Thread.currentThread().interrupt()
          case _                       => ()
      case secondary: Throwable                                           =>
        throw secondary // scalafix:ok DisableSyntax
    // Foreign throwable identity, including fatal identity, is the contract.
    throw primary // scalafix:ok DisableSyntax

  private def closeAfterOutcome(
      stream: InputStream,
      result: Either[TransportFailure, Array[Byte]],
  ): Either[TransportFailure, Array[Byte]] =
    result match
      case Left(_)  =>
        // A structured refusal has no throwable to suppress onto. Discard
        // only nonfatal cleanup failures; raw fatal cleanup always escapes.
        try stream.close()
        catch case NonFatal(secondary) if !FailureCauses.mustPropagate(secondary) => ()
      case Right(_) => stream.close()
    result

  /** Whether `error` is a fatal VM throwable rather than a transport or interrupt failure. */
  private[transport] def isFatal(error: Throwable): Boolean =
    error match
      case _: InterruptedException => false // intentional transport classification, not VM failure
      case other                   => !NonFatal(other)

  private def hasFatalCause(error: Throwable): Boolean =
    isFatal(error) || FailureCauses.inspect(error).fold(true)(_.all.exists(isFatal))

  private def shouldKeepPrimary(primary: Throwable, secondary: Throwable): Boolean =
    !isFatal(secondary) && (
      hasFatalCause(primary) || (FailureCauses.mustPropagate(primary) && !hasFatalCause(secondary))
    )

  private val BufferSize: Int = 8192

  private def readOpen(stream: InputStream, limit: Long): Either[TransportFailure, Array[Byte]] =
    if limit < 0L then Left(TransportFailure(TransportCause.Unknown(NegativeLimit)))
    else
      // Arrays cannot grow past MaxArrayBytes even if the caller's Long limit
      // is larger. Small bodies under such limits still work.
      val effectiveLimit = math.min(limit, MaxArrayBytes)
      if effectiveLimit <= 0L then readAtLimit(stream, effectiveLimit, Array.emptyByteArray)
      else
        val initial = new Array[Byte](math.min(effectiveLimit, BufferSize.toLong).toInt)
        readLoop(stream, initial, 0, effectiveLimit)

  @tailrec
  private def readLoop(
      stream: InputStream,
      buf: Array[Byte],
      filled: Int,
      effectiveLimit: Long,
  ): Either[TransportFailure, Array[Byte]] =
    if filled >= buf.length then
      if buf.length.toLong >= effectiveLimit then readAtLimit(stream, effectiveLimit, buf)
      else
        growBuffer(stream, buf, effectiveLimit) match
          case Some(grown) => readLoop(stream, grown, filled + 1, effectiveLimit)
          case None        => Right(buf)
    else
      val requested = buf.length - filled
      val count     = readChunk(stream, buf, filled, requested)
      if count < 0 then Right(exactSlice(buf, filled))
      else if count > requested then unexpectedReadCount(count, requested)
      else readLoop(stream, buf, filled + count, effectiveLimit)

  private def growBuffer(stream: InputStream, buf: Array[Byte], effectiveLimit: Long): Option[Array[Byte]] =
    val next = stream.read()
    if next < 0 then None
    else
      val nextCap = math.min(effectiveLimit, buf.length.toLong * 2L).toInt
      val grown   = Arrays.copyOf(buf, nextCap)
      grown(buf.length) = next.toByte
      Some(grown)

  private def readChunk(stream: InputStream, buf: Array[Byte], filled: Int, requested: Int): Int =
    val count = stream.read(buf, filled, requested)
    if count < 0 || count > 0 then count
    else
      // Defensive progress for foreign streams returning zero on a read.
      val byte = stream.read()
      if byte < 0 then -1
      else
        buf(filled) = byte.toByte
        1

  private def exactSlice(buffer: Array[Byte], total: Int): Array[Byte] =
    if total <= 0 then Array.emptyByteArray
    else Arrays.copyOf(buffer, total)

  private def unexpectedReadCount(count: Int, requested: Int): Either[TransportFailure, Array[Byte]] =
    Left(TransportFailure(TransportCause.Unknown(s"decoded stream returned $count bytes for a $requested-byte read")))

  private def readAtLimit(
      stream: InputStream,
      effectiveLimit: Long,
      bytes: => Array[Byte],
  ): Either[TransportFailure, Array[Byte]] =
    if stream.read() < 0 then Right(bytes)
    else
      Left(
        TransportFailure(
          TransportCause.ResponseTooLarge(s"decoded stream length limit of $effectiveLimit bytes exceeded")
        )
      )
