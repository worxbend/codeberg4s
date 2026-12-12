package com.worxbend.codeberg4s.transport

import com.worxbend.codeberg4s.TransportCause
import com.worxbend.codeberg4s.core.{FailureCauses, TransportFailure}

import scala.annotation.tailrec
import scala.util.control.NonFatal

import java.io.{ByteArrayOutputStream, InputStream}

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
      case Left(primary) =>
        if isFatal(primary) then
          try stream.close()
          catch case _: Throwable => ()
            // Foreign throwable identity, including fatal identity, is the contract.
          throw primary // scalafix:ok DisableSyntax
        else
          try stream.close()
          catch
            case secondary: Throwable if secondary.eq(primary)                  => ()
            case NonFatal(secondary) if !FailureCauses.mustPropagate(secondary) => primary.addSuppressed(secondary)
            case secondary: Throwable if shouldKeepPrimary(primary, secondary)  => ()
            case secondary: Throwable                                           =>
              throw secondary // scalafix:ok DisableSyntax
          // Foreign throwable identity, including fatal identity, is the contract.
          throw primary // scalafix:ok DisableSyntax
      case Right(result) =>
        result match
          case Left(_)  =>
            // A structured refusal has no throwable to suppress onto. Discard
            // only nonfatal cleanup failures; raw fatal cleanup always escapes.
            try stream.close()
            catch case NonFatal(secondary) if !FailureCauses.mustPropagate(secondary) => ()
          case Right(_) => stream.close()
        result

  private def isFatal(error: Throwable): Boolean =
    error match
      case _: InterruptedException => false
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
      // ByteArrayOutputStream cannot grow past MaxArrayBytes even if the caller's
      // Long limit is larger. Small bodies under such limits still work.
      val effectiveLimit = math.min(limit, MaxArrayBytes)
      if effectiveLimit <= 0L then readAtLimit(stream, effectiveLimit, Array.emptyByteArray)
      else
        val output = ByteArrayOutputStream()
        val buffer = new Array[Byte](math.min(effectiveLimit, BufferSize.toLong).toInt)
        @tailrec
        def readLoop(remaining: Long): Either[TransportFailure, Array[Byte]] =
          if remaining <= 0L then readAtLimit(stream, effectiveLimit, output.toByteArray)
          else
            val requested = math.min(remaining, buffer.length.toLong).toInt
            val count     = stream.read(buffer, 0, requested)
            if count < 0 then Right(output.toByteArray)
            else if count > requested then
              Left(
                TransportFailure(
                  TransportCause.Unknown(s"decoded stream returned $count bytes for a $requested-byte read")
                )
              )
            else if count > 0 then
              output.write(buffer, 0, count)
              readLoop(remaining - count.toLong)
            else if readSingleByte(stream, output) then readLoop(remaining - 1L)
            else Right(output.toByteArray)
        readLoop(effectiveLimit)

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

  private def readSingleByte(stream: InputStream, output: ByteArrayOutputStream): Boolean =
    // Defensive progress for foreign streams returning zero on a read.
    val byte = stream.read()
    if byte < 0 then false
    else
      output.write(byte)
      true
