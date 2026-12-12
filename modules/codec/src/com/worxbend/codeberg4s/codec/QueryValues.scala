package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.syntax.discard

import scala.annotation.tailrec
import scala.collection.mutable.Builder

import java.lang.StringBuilder as JStringBuilder

/** Shared query-parameter builders for wire query renderers. */
private[codeberg4s] object QueryValues:

  /** Joins `values` with commas after extracting each wire string, pre-sizing the buffer for multi-element inputs. */
  def commaJoined[A](values: Vector[A])(extract: A => String): String =
    values.size match
      case 0 => ""
      case 1 => extract(values(0))
      case _ =>
        val size                                              = values.size
        val extracted                                         = new Array[String](size)
        @tailrec def extractLoop(index: Int, acc: Long): Long =
          if index >= size then acc
          else
            val part = extract(values(index))
            extracted(index) = part
            extractLoop(index + 1, acc + part.length.toLong)
        val capacity = math.min(Int.MaxValue.toLong, extractLoop(0, (size - 1).toLong)).toInt
        val joined                                            = JStringBuilder(capacity)
        joined.append(extracted(0)).discard
        @tailrec def appendLoop(index: Int): Unit             =
          if index < size then
            joined.append(',').append(extracted(index)).discard
            appendLoop(index + 1)
        appendLoop(1)
        joined.toString

  /** Appends `key -> commaJoined(values)(extract)` to `builder` when `values` is non-empty. */
  def appendCommaJoined[A](
      builder: Builder[(String, String), List[(String, String)]],
      key: String,
      values: Vector[A],
  )(extract: A => String): Unit =
    if values.nonEmpty then builder.addOne(key -> commaJoined(values)(extract)).discard

  /** Appends one `key -> render(value)` query pair per element of `values` in order. */
  def appendRepeated[A](
      builder: Builder[(String, String), List[(String, String)]],
      key: String,
      values: Vector[A],
  )(render: A => String): Unit =
    @tailrec def loop(index: Int): Unit =
      if index < values.size then
        builder.addOne(key -> render(values(index))).discard
        loop(index + 1)
    loop(0)
