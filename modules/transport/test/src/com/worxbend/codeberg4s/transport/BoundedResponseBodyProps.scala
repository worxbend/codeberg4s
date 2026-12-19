package com.worxbend.codeberg4s.transport

import com.worxbend.codeberg4s.TransportCause
import com.worxbend.codeberg4s.core.TransportFailure
import com.worxbend.codeberg4s.syntax.discard

import org.scalacheck.Prop.{AnyOperators, forAll}
import org.scalacheck.{Arbitrary, Gen, Prop}

import java.io.InputStream
import java.util.Arrays
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}

/** Property-based contracts for [[BoundedResponseBody.read]].
  *
  * Exercises payloads straddling the 8192-byte and 16384-byte growth boundaries, randomized chunk schedules including
  * zero-byte bulk reads, and limits spanning negative values through `Long.MaxValue`.
  */
final class BoundedResponseBodyProps extends PropertyBase:

  private final case class ReadScenario(
      payload: Array[Byte],
      limit: Long,
      schedule: Vector[Int],
  )

  private val payloadLengthGen: Gen[Int] =
    Gen.frequency(
      3 -> Gen.choose(0, 128),
      3 -> Gen.choose(8185, 8205),
      2 -> Gen.choose(16378, 16395),
      1 -> Gen.choose(16396, 25000),
    )

  private val structuredPayloadGen: Gen[Array[Byte]] =
    for
      len  <- payloadLengthGen
      seed <- Arbitrary.arbitrary[Byte]
    yield Array.tabulate[Byte](len)(i => (i * 31 + seed).toByte)

  private val randomSmallPayloadGen: Gen[Array[Byte]] =
    Gen.choose(0, 256).flatMap(len => Gen.listOfN(len, Arbitrary.arbitrary[Byte]).map(_.toArray))

  private val chunkStepGen: Gen[Int] =
    Gen.frequency(
      2 -> Gen.const(0),
      3 -> Gen.choose(1, 17),
      3 -> Gen.choose(18, 2048),
      2 -> Gen.choose(2049, 10000),
      1 -> Gen.const(Int.MaxValue),
    )

  private val scheduleGen: Gen[Vector[Int]] =
    Gen.choose(1, 16).flatMap(n => Gen.listOfN(n, chunkStepGen).map(_.toVector))

  private def nonNegativeLimitFor(length: Int): Gen[Long] =
    val lenLong = length.toLong
    val near    =
      if length > 0 then Gen.oneOf(0L, lenLong - 1L, lenLong, lenLong + 1L)
      else Gen.oneOf(0L, 1L)
    Gen.frequency(
      4 -> near,
      2 -> Gen.oneOf(8191L, 8192L, 8193L, 16384L, 16385L),
      2 -> Gen.choose(0L, 30000L),
      1 -> Gen.oneOf(BoundedResponseBody.MaxArrayBytes, Long.MaxValue),
    )

  private val negativeLimitGen: Gen[Long] =
    Gen.frequency(
      3 -> Gen.oneOf(-1L, -2L, -8192L, Long.MinValue),
      2 -> Gen.choose(Long.MinValue, -1L),
    )

  private val nonNegativeScenarioGen: Gen[ReadScenario] =
    for
      payload  <- structuredPayloadGen
      limit    <- nonNegativeLimitFor(payload.length)
      schedule <- scheduleGen
    yield ReadScenario(payload, limit, schedule)

  private val randomSmallScenarioGen: Gen[ReadScenario] =
    for
      payload  <- randomSmallPayloadGen
      limit    <- nonNegativeLimitFor(payload.length)
      schedule <- scheduleGen
    yield ReadScenario(payload, limit, schedule)

  private val negativeScenarioGen: Gen[ReadScenario] =
    for
      payload  <- structuredPayloadGen
      limit    <- negativeLimitGen
      schedule <- scheduleGen
    yield ReadScenario(payload, limit, schedule)

  private final class ScheduledProbeStream(bytes: Array[Byte], schedule: Vector[Int]) extends InputStream:
    private val position: AtomicInteger  = AtomicInteger(0)
    private val stepIndex: AtomicInteger = AtomicInteger(0)
    private val consumed: AtomicInteger  = AtomicInteger(0)
    private val closed: AtomicBoolean    = AtomicBoolean(false)

    def consumedCount: Int = consumed.get()
    def isClosed: Boolean  = closed.get()

    override def read(): Int =
      val pos = position.get()
      if pos >= bytes.length then -1
      else
        position.incrementAndGet().discard
        consumed.incrementAndGet().discard
        bytes(pos) & 0xFF

    override def read(buffer: Array[Byte], offset: Int, length: Int): Int =
      val step =
        if schedule.isEmpty then length
        else schedule(math.floorMod(stepIndex.getAndIncrement(), schedule.length))
      if step <= 0 then 0
      else
        val pos = position.get()
        if pos >= bytes.length then -1
        else
          val n = math.min(math.min(length, step), bytes.length - pos)
          System.arraycopy(bytes, pos, buffer, offset, n)
          position.addAndGet(n).discard
          consumed.addAndGet(n).discard
          n

    override def close(): Unit =
      closed.set(true)

  private def verifyNonNegative(scenario: ReadScenario): Prop =
    val stream       = ScheduledProbeStream(scenario.payload, scenario.schedule)
    val result       = BoundedResponseBody.read(stream, scenario.limit)
    val maxRead      =
      if scenario.limit >= Long.MaxValue then Long.MaxValue
      else scenario.limit + 1L
    val closedProp   = Prop.propBoolean(stream.isClosed).label("stream must always be closed")
    val consumedProp =
      Prop
        .propBoolean(stream.consumedCount.toLong <= maxRead)
        .label(s"consumed ${stream.consumedCount} exceeded limit+1 ($maxRead)")

    val outcomeProp =
      if scenario.payload.length.toLong <= scenario.limit then
        result match
          case Right(actual) =>
            Prop
              .propBoolean(Arrays.equals(actual, scenario.payload))
              .label(s"bytes differed for length=${scenario.payload.length}, limit=${scenario.limit}") &&
            (stream.consumedCount ?= scenario.payload.length)
          case Left(failure) =>
            Prop.falsified.label(
              s"expected Right for length=${scenario.payload.length} <= limit=${scenario.limit}, got $failure"
            )
      else
        result match
          case Left(TransportFailure(_: TransportCause.ResponseTooLarge)) =>
            (stream.consumedCount.toLong ?= scenario.limit + 1L)
              .label(s"expected exactly limit+1 bytes consumed on overflow, got ${stream.consumedCount}")
          case other                                                      =>
            Prop.falsified.label(
              s"expected ResponseTooLarge for length=${scenario.payload.length} > limit=${scenario.limit}, got $other"
            )

    closedProp && consumedProp && outcomeProp

  property(
    "payloads across growth boundaries with randomized chunks and 0-byte reads respect bounds and always close"
      .tag(Property)
  ):
    forAll(nonNegativeScenarioGen)(verifyNonNegative)

  property("arbitrary small random byte payloads under arbitrary non-negative limits match exactly".tag(Property)):
    forAll(randomSmallScenarioGen)(verifyNonNegative)

  property("negative limits are refused without reading any byte and always close the stream".tag(Property)):
    forAll(negativeScenarioGen): scenario =>
      val stream = ScheduledProbeStream(scenario.payload, scenario.schedule)
      val result = BoundedResponseBody.read(stream, scenario.limit)

      (result ?= Left(TransportFailure(TransportCause.Unknown(BoundedResponseBody.NegativeLimit)))) &&
      (stream.consumedCount ?= 0).label(s"negative limit consumed ${stream.consumedCount} bytes") &&
      Prop.propBoolean(stream.isClosed).label("stream must be closed even on negative limit refusal")
