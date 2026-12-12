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
        @tailrec def totalLength(index: Int, acc: Int): Int =
          if index >= values.size then acc
          else totalLength(index + 1, acc + extract(values(index)).length)
        val joined                                          = JStringBuilder(totalLength(0, values.size - 1))
        joined.append(extract(values(0))).discard
        @tailrec def appendLoop(index: Int): Unit           =
          if index < values.size then
            joined.append(',').append(extract(values(index))).discard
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
