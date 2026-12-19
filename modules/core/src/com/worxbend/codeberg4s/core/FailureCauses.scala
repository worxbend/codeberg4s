package com.worxbend.codeberg4s.core

import scala.annotation.tailrec
import scala.util.control.NonFatal

/** Bounded snapshots of foreign failure graphs, shared by transport adaptation and telemetry guards. Primary cause
  * ordering remains separate from suppressed cleanup branches: ordinary suppressed diagnoses must not replace the
  * primary transport category. [[mustPropagate]] is the one shared rule for cleanup, telemetry and the Future rail. The
  * transport's own classification (`isFatal`/`suppressedInterrupt` in `SttpHttpPort`, where an interrupt is a transport
  * category) stays with the adapter.
  */
private[codeberg4s] object FailureCauses:
  private val MaxNodes: Int = 64

  final case class Graph(primary: List[Throwable], all: List[Throwable])
  private final case class Node(error: Throwable, cause: Option[Throwable])

  /** Reads each distinct node's cause/suppressed edges once. Cycles terminate by identity; an uninspectable or
    * over-budget graph yields None so callers preserve the original failed outcome rather than hide an unseen fatal.
    */
  def inspect(error: Throwable): Option[Graph] =
    inspectRoot(
      error,
      onLeaf        =
        val single = List(error)
        Some(Graph(single, single))
      ,
      onUnavailable = None,
      onNodes       = nodes => Some(Graph(primary(Some(error), nodes, Nil), nodes.map(_.error))),
    )

  /** Whether `error` must stay a failed effect: a fatal error or interrupt anywhere in its bounded graph (including one
    * boxed in a nonfatal wrapper), or a graph too large or too odd to inspect fully. Interrupts count as fatal here.
    */
  def mustPropagate(error: Throwable): Boolean =
    if !NonFatal(error) then true
    else
      inspectRoot(
        error,
        onLeaf        = false,
        onUnavailable = true,
        onNodes       = _.exists(node => !NonFatal(node.error)),
      )

  private def inspectRoot[A](
      error: Throwable,
      onLeaf: => A,
      onUnavailable: => A,
      onNodes: List[Node] => A,
  ): A =
    try
      val rootCause      = Option(error.getCause)
      val rootSuppressed = error.getSuppressed
      if rootCause.isEmpty && rootSuppressed.isEmpty then onLeaf
      else if rootSuppressed.length > MaxNodes then onUnavailable
      else
        capture(rootCause.toList ::: rootSuppressed.toList, List(Node(error, rootCause)), 1)
          .fold(onUnavailable)(onNodes)
    catch case NonFatal(_) => onUnavailable

  @tailrec
  private def capture(todo: List[Throwable], seen: List[Node], seenCount: Int): Option[List[Node]] = todo match
    case Nil                                           => Some(seen.reverse)
    case head :: rest if seen.exists(_.error.eq(head)) => capture(rest, seen, seenCount)
    case _ if seenCount >= MaxNodes                    => None
    case head :: rest                                  =>
      val cause      = Option(head.getCause)
      val suppressed = head.getSuppressed
      if suppressed.length > MaxNodes then None
      else capture(cause.toList ::: suppressed.toList ::: rest, Node(head, cause) :: seen, seenCount + 1)

  @tailrec
  private def primary(next: Option[Throwable], snapshots: List[Node], seen: List[Throwable]): List[Throwable] =
    next match
      case None                                  => seen.reverse
      case Some(head) if seen.exists(_.eq(head)) => seen.reverse
      case Some(head) => primary(snapshots.find(_.error.eq(head)).flatMap(_.cause), snapshots, head :: seen)
