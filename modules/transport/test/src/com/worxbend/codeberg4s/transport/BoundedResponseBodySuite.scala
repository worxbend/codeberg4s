package com.worxbend.codeberg4s.transport

import com.worxbend.codeberg4s.TransportCause
import com.worxbend.codeberg4s.core.TransportFailure
import com.worxbend.codeberg4s.syntax.discard

import munit.FunSuite

import scala.util.{Failure, Try}

import java.io.{ByteArrayInputStream, FilterInputStream, IOException, InputStream}
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}

/** Small deterministic controls for the decoded response reader. Native decompression/acquisition cleanup stays in
  * TransportStreamRegressionSuite.
  */
final class BoundedResponseBodySuite extends FunSuite:

  override def beforeEach(context: BeforeEach): Unit = Thread.interrupted().discard

  override def afterEach(context: AfterEach): Unit = Thread.interrupted().discard

  private val bytes = Array[Byte](0, 1, -1, 2)

  for limit <- List(3L, 4L, 5L) do
    test(s"decoded read under limit $limit preserves bytes or rejects before consuming more than limit plus one"):
      val stream = Probe(ByteArrayInputStream(bytes))
      val result = BoundedResponseBody.read(stream, limit)
      if limit < bytes.length.toLong then assertTooLarge(result)
      else assertEquals(result.map(_.toList), Right(bytes.toList))
      assert(stream.closed.get())
      assert(stream.consumed.get().toLong <= limit + 1L)

  test("an empty response at a zero bound succeeds and closes"):
    val stream = Probe(ByteArrayInputStream(Array.emptyByteArray))
    assertEquals(BoundedResponseBody.read(stream, 0L).map(_.toList), Right(Nil))
    assert(stream.closed.get())
    assertEquals(stream.consumed.get(), 0)

  test("a nonempty response at a zero bound reads only its rejecting probe and closes"):
    val stream = Probe(ByteArrayInputStream(bytes))
    assertTooLarge(BoundedResponseBody.read(stream, 0L))
    assert(stream.closed.get())
    assertEquals(stream.consumed.get(), 1)

  test("Long.MaxValue is not narrowed into a negative read or allocation size"):
    val stream = Probe(ByteArrayInputStream(bytes))
    assertEquals(BoundedResponseBody.read(stream, Long.MaxValue).map(_.toList), Right(bytes.toList))
    assert(stream.closed.get())

  test("an empty response under a positive bound returns emptyByteArray and closes"):
    val stream = Probe(ByteArrayInputStream(Array.emptyByteArray))
    BoundedResponseBody.read(stream, 8192L) match
      case Right(result) => assert(result.eq(Array.emptyByteArray))
      case other         => fail(s"expected empty byte array, got $other")
    assert(stream.closed.get())
    assertEquals(stream.consumed.get(), 0)

  test("a foreign stream returning zero from bulk reads on an empty body returns emptyByteArray"):
    val zeroEmpty = new ByteArrayInputStream(Array.emptyByteArray):
      override def read(buffer: Array[Byte], offset: Int, length: Int): Int = 0
    val stream    = Probe(zeroEmpty)
    BoundedResponseBody.read(stream, 8L) match
      case Right(result) => assert(result.eq(Array.emptyByteArray))
      case other         => fail(s"expected empty byte array, got $other")
    assert(stream.closed.get())
    assertEquals(stream.consumed.get(), 0)

  test("a foreign stream returning zero from bulk reads still makes bounded progress"):
    val zeroBulk = new ByteArrayInputStream(bytes):
      override def read(buffer: Array[Byte], offset: Int, length: Int): Int = 0
    val stream   = Probe(zeroBulk)
    assertEquals(BoundedResponseBody.read(stream, 4L).map(_.toList), Right(bytes.toList))
    assertEquals(stream.consumed.get(), 4)
    assert(stream.closed.get())

  test("a foreign stream returning zero from bulk reads stops cleanly at EOF before limit"):
    val zeroBulk = new ByteArrayInputStream(bytes):
      override def read(buffer: Array[Byte], offset: Int, length: Int): Int = 0
    val stream   = Probe(zeroBulk)
    assertEquals(BoundedResponseBody.read(stream, 5L).map(_.toList), Right(bytes.toList))
    assertEquals(stream.consumed.get(), 4)
    assert(stream.closed.get())

  test("a foreign stream larger than BufferSize returning zero from bulk reads makes progress through readRemaining"):
    val body   = Array.tabulate[Byte](8200)(_.toByte)
    val stream = zeroBulkProbe(body)
    assertEquals(BoundedResponseBody.read(stream, 8200L).map(_.toList), Right(body.toList))
    assertEquals(stream.consumed.get(), 8200)
    assert(stream.closed.get())

  test(
    "a foreign stream larger than BufferSize returning zero from bulk reads stops cleanly at EOF during readRemaining"
  ):
    val body   = Array.tabulate[Byte](8200)(_.toByte)
    val stream = zeroBulkProbe(body)
    assertEquals(BoundedResponseBody.read(stream, 8205L).map(_.toList), Right(body.toList))
    assertEquals(stream.consumed.get(), 8200)
    assert(stream.closed.get())

  private def zeroBulkProbe(body: Array[Byte]): Probe =
    val zeroBulk = new ByteArrayInputStream(body):
      override def read(buffer: Array[Byte], offset: Int, length: Int): Int = 0
    Probe(zeroBulk)

  test("a negative internal limit is refused without reading and still closes"):
    val stream = Probe(ByteArrayInputStream(bytes))
    val result = BoundedResponseBody.read(stream, -1L)
    assertEquals(result, Left(TransportFailure(TransportCause.Unknown("response byte limit must not be negative"))))
    assertEquals(stream.consumed.get(), 0)
    assert(stream.closed.get())

  test("a foreign read failure closes the stream and retains its throwable"):
    val error  = IOException("synthetic reader failure")
    val stream = Probe(new InputStream:
      override def read(): Int                                              = throw error
      override def read(buffer: Array[Byte], offset: Int, length: Int): Int = throw error)
    assertEquals(Try(BoundedResponseBody.read(stream, 4L)), Failure(error))
    assert(stream.closed.get())

  test("a decoded limit refusal remains primary when closing throws I/O"):
    val stream = ClosingFailureStream(ByteArrayInputStream(bytes), IOException("secondary close failure"))
    val result = BoundedResponseBody.read(stream, 3L)
    assertTooLarge(result)
    assertEquals(stream.closes.get(), 1)

  test("a negative-limit refusal remains primary when closing throws I/O"):
    val stream = ClosingFailureStream(ByteArrayInputStream(bytes), IOException("secondary close failure"))
    val result = BoundedResponseBody.read(stream, -1L)
    assertEquals(result, Left(TransportFailure(TransportCause.Unknown("response byte limit must not be negative"))))
    assertEquals(stream.reads.get(), 0)
    assertEquals(stream.closes.get(), 1)

  test("a primary read IOException retains identity despite a secondary close IOException"):
    val primary = IOException("primary read failure")
    val closing = IOException("secondary close failure")
    val stream  = ClosingFailureStream(failingRead(primary), closing)
    val result  = Try(BoundedResponseBody.read(stream, 4L))
    result match
      case Failure(error) => assert(error eq primary, "secondary close replaced the primary read throwable")
      case other          => fail(s"read failure was accepted: $other")
    assertEquals(stream.closes.get(), 1)
    assert(primary.getSuppressed.exists(_ eq closing), "secondary close failure was not retained")

  test("a synthetic fatal primary retains identity despite a nonfatal close failure"):
    // No VM error and no fatal Future worker: catch only this synthetic linkage
    // sentinel at the direct helper boundary.
    val primary = LinkageError("synthetic primary read failure")
    val stream  = ClosingFailureStream(failingRead(primary), IOException("secondary close failure"))
    val caught  =
      try
        BoundedResponseBody.read(stream, 4L).discard
        None
      catch
        case error: LinkageError => Some(error)
    assert(caught.exists(_ eq primary), "synthetic fatal primary was lost")
    assertEquals(primary.getSuppressed.toList, Nil)
    assertEquals(stream.closes.get(), 1)

  test("a close IOException after otherwise successful bytes is a legitimate failure"):
    val closing = IOException("successful read could not close")
    val stream  = ClosingFailureStream(ByteArrayInputStream(bytes), closing)
    assertEquals(Try(BoundedResponseBody.read(stream, 4L)), Failure(closing))
    assertEquals(stream.closes.get(), 1)

  test("the same throwable from read and close cannot self-suppress or replace itself"):
    val primary = IOException("same foreign read and close failure")
    val stream  = ClosingFailureStream(failingRead(primary), primary)
    Try(BoundedResponseBody.read(stream, 4L)) match
      case Failure(error) => assert(error eq primary)
      case other          => fail(s"read failure was accepted: $other")
    assertEquals(primary.getSuppressed.toList, Nil)
    assertEquals(stream.closes.get(), 1)

  for outcome <- List("success", "refusal", "read failure") do
    test(s"raw fatal close escapes rather than becoming an ordinary $outcome outcome"):
      val fatal    = LinkageError("synthetic fatal close failure")
      val primary  = IOException("primary read failure")
      val delegate = if outcome == "read failure" then failingRead(primary) else ByteArrayInputStream(bytes)
      val stream   = ClosingFailureStream(delegate, fatal)
      val limit    = if outcome == "refusal" then 3L else 4L
      val caught   =
        try
          BoundedResponseBody.read(stream, limit).discard
          None
        catch
          case error: LinkageError => Some(error)
      assert(caught.exists(_ eq fatal), "fatal close was discarded or converted to an ordinary result")
      assertEquals(stream.closes.get(), 1)

  for outcome <- List("success", "refusal", "read failure") do
    test(s"a boxed fatal close retains its failed-effect identity after $outcome"):
      val fatal    = LinkageError("synthetic boxed close failure")
      val boxed    = ExecutionException("boxed fatal close", fatal)
      val primary  = IOException("ordinary primary read failure")
      val delegate = if outcome == "read failure" then failingRead(primary) else ByteArrayInputStream(bytes)
      val stream   = ClosingFailureStream(delegate, boxed)
      val limit    = if outcome == "refusal" then 3L else 4L
      Try(BoundedResponseBody.read(stream, limit)) match
        case Failure(delivered) => assert(delivered.eq(boxed), "boxed fatal close was discarded or replaced")
        case other              => fail(s"boxed fatal close became an ordinary result: $other")
      assertEquals(stream.closes.get(), 1)

  for (label, closing, expectsInterrupt) <- List(
                                              (
                                                "a nonfatal close IOException",
                                                () => IOException("secondary close failure"),
                                                false
                                              ),
                                              (
                                                "an interrupt-caused close IOException",
                                                () => IOException("close", InterruptedException()),
                                                false,
                                              ),
                                              ("a raw interrupted close", () => InterruptedException("close"), true),
                                              (
                                                "a boxed fatal close",
                                                ()                           =>
                                                  ExecutionException(
                                                    "boxed fatal close",
                                                    LinkageError("synthetic boxed close failure"),
                                                  ),
                                                false,
                                              ),
                                              (
                                                "a secondary fatal close",
                                                () => LinkageError("synthetic secondary fatal close"),
                                                false
                                              ),
                                            )
  do
    test(s"a fatal primary read throwable wins unmutated over $label"):
      val primary   = LinkageError("synthetic fatal primary read failure")
      val secondary = closing()
      val stream    = ClosingFailureStream(failingRead(primary), secondary)
      assertEscapesUnmutated(stream, primary, secondary)
      assertEquals(Thread.interrupted(), expectsInterrupt)

  for (label, closing, expectsInterrupt) <- List(
                                              (
                                                "an interrupt-caused close IOException",
                                                () => IOException("close", InterruptedException()),
                                                false,
                                              ),
                                              ("a raw interrupted close", () => InterruptedException("close"), true),
                                              (
                                                "a boxed fatal close",
                                                ()                           =>
                                                  ExecutionException(
                                                    "boxed fatal close",
                                                    LinkageError("synthetic boxed close failure"),
                                                  ),
                                                false,
                                              ),
                                            )
  do
    test(s"a boxed fatal primary retains precedence unmutated over $label"):
      val primary   = ExecutionException("boxed fatal primary", LinkageError("synthetic boxed primary failure"))
      val secondary = closing()
      val stream    = ClosingFailureStream(failingRead(primary), secondary)
      assertEscapesUnmutated(stream, primary, secondary)
      assertEquals(Thread.interrupted(), expectsInterrupt)

  test("an over-budget primary cause chain retains precedence unmutated over a boxed fatal close"):
    val primary   = List.fill(65)(IOException("chain")).reduceLeft((inner, _) => IOException("wrap", inner))
    val secondary = ExecutionException("boxed fatal close", LinkageError("synthetic boxed close failure"))
    val stream    = ClosingFailureStream(failingRead(primary), secondary)
    assertEscapesUnmutated(stream, primary, secondary)

  test("an interrupt-caused primary retains precedence over an interrupt close while yielding to a boxed fatal close"):
    val interruptPrimary = IOException("read", InterruptedException("read interrupted"))
    val interruptClose   = IOException("close", InterruptedException("close interrupted"))
    assertEscapesUnmutated(
      ClosingFailureStream(failingRead(interruptPrimary), interruptClose),
      interruptPrimary,
      interruptClose
    )
    assert(!Thread.interrupted())

    val interruptPrimaryRaw = IOException("read", InterruptedException("read interrupted"))
    val rawInterruptClose   = InterruptedException("close interrupted")
    assertEscapesUnmutated(
      ClosingFailureStream(failingRead(interruptPrimaryRaw), rawInterruptClose),
      interruptPrimaryRaw,
      rawInterruptClose
    )
    assert(Thread.interrupted(), "discarding a raw secondary InterruptedException must restore interrupt status")

    val interruptPrimary2 = IOException("read", InterruptedException("read interrupted"))
    val boxedFatalClose   = ExecutionException("boxed fatal close", LinkageError("synthetic boxed close failure"))
    assertEscapesUnmutated(
      ClosingFailureStream(failingRead(interruptPrimary2), boxedFatalClose),
      boxedFatalClose,
      interruptPrimary2
    )

  for (label, closing) <- List(
                            "a boxed fatal close"     ->
                              (() =>
                                ExecutionException("boxed fatal close", LinkageError("synthetic boxed close failure"))
                              ),
                            "a raw fatal close"       -> (() => LinkageError("synthetic raw fatal close")),
                            "a raw interrupted close" -> (() => InterruptedException("close")),
                            "an interrupt-caused close IOException" -> (() => IOException("close", InterruptedException())),
                          )
  do
    test(s"$label escapes unmutated over an ordinary primary read throwable"):
      val primary   = IOException("ordinary primary read failure")
      val secondary = closing()
      val stream    = ClosingFailureStream(failingRead(primary), secondary)
      assertEscapesUnmutated(stream, secondary, primary)

  test("MaxArrayBytes is the JDK array growth limit, not Int.MaxValue"):
    assertEquals(BoundedResponseBody.MaxArrayBytes, Int.MaxValue.toLong - 8L)

  for
    size              <- List(8191, 8192, 8193, 16384, 20000, 32768, 32769)
    limit             <- List(size - 1, size, size + 1).map(_.toLong)
    (shape, delegate) <- List[(String, Array[Byte] => InputStream)](
                           "whole buffers"    -> (body => ByteArrayInputStream(body)),
                           "1000-byte chunks" -> (body => ChunkedStream(ByteArrayInputStream(body), 1000)),
                         )
  do
    test(s"a $size-byte body under limit $limit read in $shape is exact, bounded and closed"):
      val body   = Array.tabulate[Byte](size)(_.toByte)
      val stream = Probe(delegate(body))
      val result = BoundedResponseBody.read(stream, limit)
      if size.toLong <= limit then assertEquals(result.map(_.toList), Right(body.toList))
      else assertTooLarge(result)
      assert(stream.consumed.get().toLong <= limit + 1L)
      assert(stream.closed.get())

  for (size, limit) <- List(
                         8192  -> 16384L,
                         8192  -> 10000L,
                         8193  -> 8193L,
                         8194  -> 8193L,
                         16384 -> 20000L,
                         16385 -> 16385L,
                         16386 -> 16385L,
                         20000 -> 20000L,
                         20001 -> 20000L,
                       )
  do
    test(s"strictly capped direct growth handles $size-byte body under limit $limit without overshoot"):
      val body   = Array.tabulate[Byte](size)(i => (i * 17 + 3).toByte)
      val stream = Probe(ChunkedStream(ByteArrayInputStream(body), 513))
      val result = BoundedResponseBody.read(stream, limit)
      if size.toLong <= limit then
        assertEquals(result.map(_.toList), Right(body.toList))
        assertEquals(stream.consumed.get(), size)
      else
        assertTooLarge(result)
        assertEquals(stream.consumed.get().toLong, limit + 1L)
      assert(stream.closed.get())

  private def assertEscapesUnmutated(stream: ClosingFailureStream, expected: Throwable, other: Throwable): Unit =
    val caught =
      try
        BoundedResponseBody.read(stream, 4L).discard
        None
      catch
        case error: Throwable => Some(error)
    assert(caught.exists(_.eq(expected)), s"expected throwable did not escape: $caught")
    assertEquals(expected.getSuppressed.toList, Nil)
    assertEquals(other.getSuppressed.toList, Nil)
    assertEquals(stream.closes.get(), 1)

  private final class ChunkedStream(delegate: InputStream, chunk: Int) extends FilterInputStream(delegate):

    override def read(buffer: Array[Byte], offset: Int, length: Int): Int =
      in.read(buffer, offset, math.min(length, chunk))

  private def failingRead(error: Throwable): InputStream = new InputStream:
    override def read(): Int                                              = throw error
    override def read(buffer: Array[Byte], offset: Int, length: Int): Int = throw error

  private final class ClosingFailureStream(delegate: InputStream, closing: Throwable)
      extends FilterInputStream(delegate):
    val reads: AtomicInteger  = AtomicInteger()
    val closes: AtomicInteger = AtomicInteger()

    override def read(): Int =
      reads.incrementAndGet().discard
      in.read()

    override def read(buffer: Array[Byte], offset: Int, length: Int): Int =
      reads.incrementAndGet().discard
      in.read(buffer, offset, length)

    override def close(): Unit =
      closes.incrementAndGet().discard
      super.close()
      throw closing

  test("a foreign stream returning more bytes than requested is rejected as Unknown"):
    val lying = new InputStream:
      override def read(): Int                                   = -1
      override def read(b: Array[Byte], off: Int, len: Int): Int = len + 1
    BoundedResponseBody.read(lying, 8L) match
      case Left(TransportFailure(TransportCause.Unknown(detail))) =>
        assert(detail.contains("returned 9 bytes for a 8-byte read"), detail)
      case other                                                  =>
        fail(s"expected Unknown refusal for oversized read count, got $other")

  test("a foreign stream returning more bytes than requested after BufferSize is rejected as Unknown"):
    val lyingAfterBuffer = new InputStream:
      private val firstRead                                      = AtomicBoolean(true)
      override def read(): Int                                   = 1
      override def read(b: Array[Byte], off: Int, len: Int): Int =
        if firstRead.compareAndSet(true, false) then len
        else len + 1
    BoundedResponseBody.read(lyingAfterBuffer, 9000L) match
      case Left(TransportFailure(TransportCause.Unknown(detail))) =>
        assert(detail.contains("returned "), detail)
      case other                                                  =>
        fail(s"expected Unknown refusal for oversized overflow read count, got $other")

  private def assertTooLarge(result: Either[TransportFailure, Array[Byte]]): Unit =
    result match
      case Left(TransportFailure(_: TransportCause.ResponseTooLarge)) => ()
      case other => fail(s"expected decoded byte refusal, got $other")

  private final class Probe(delegate: InputStream) extends FilterInputStream(delegate):
    val consumed: AtomicInteger = AtomicInteger()
    val closed: AtomicBoolean   = AtomicBoolean(false)

    override def read(): Int =
      val value = in.read()
      if value >= 0 then consumed.incrementAndGet().discard
      value

    override def read(buffer: Array[Byte], offset: Int, length: Int): Int =
      val count = in.read(buffer, offset, length)
      if count > 0 then consumed.addAndGet(count).discard
      count

    override def close(): Unit =
      try super.close()
      finally closed.set(true)
