package com.worxbend.codeberg4s.core

import com.worxbend.codeberg4s.syntax.discard

import munit.FunSuite

import java.io.IOException
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}

final class FailureCausesSuite extends FunSuite:

  private final class Node extends IOException("synthetic graph node"):
    private val next                     = AtomicReference[Throwable]()
    val reads                            = AtomicInteger()
    def pointsTo(error: Throwable): Unit = next.set(error)

    override def getCause: Throwable =
      reads.incrementAndGet().discard
      next.get()

  test("shared cause and suppressed nodes are snapshotted once without changing primary ordering"):
    val root  = Node()
    val child = Node()
    root.pointsTo(child)
    root.addSuppressed(child)
    val graph = FailureCauses.inspect(root).getOrElse(fail("small graph was refused"))
    assertEquals(graph.primary, List(root, child))
    assertEquals(graph.all, List(root, child))
    assertEquals(root.reads.get(), 1)
    assertEquals(child.reads.get(), 1)

  test("suppressed cycles terminate by identity and stay separate from the primary chain"):
    val root    = Node()
    val cleanup = Node()
    root.addSuppressed(cleanup)
    cleanup.addSuppressed(root)
    val graph   = FailureCauses.inspect(root).getOrElse(fail("small cycle was refused"))
    assertEquals(graph.primary, List(root))
    assertEquals(graph.all, List(root, cleanup))
    assertEquals(root.reads.get(), 1)
    assertEquals(cleanup.reads.get(), 1)

  test("a deep graph is conservatively refused within the shared node budget"):
    val nodes = Vector.fill(70)(Node())
    nodes.zip(nodes.tail).foreach((left, right) => left.pointsTo(right))
    assertEquals(FailureCauses.inspect(nodes.head), None)
    assert(nodes.map(_.reads.get()).sum <= 64)

  test("a wide suppressed graph is refused rather than silently truncated"):
    val root = Node()
    (0 until 65).foreach(_ => root.addSuppressed(IOException("synthetic cleanup")))
    assertEquals(FailureCauses.inspect(root), None)
    assertEquals(root.reads.get(), 1)

  test("a root with 63 suppressed entries fills the 64-node budget exactly and is still inspected"):
    val root  = IOException("synthetic root")
    (0 until 63).foreach(_ => root.addSuppressed(IOException("synthetic cleanup")))
    val graph = FailureCauses.inspect(root).getOrElse(fail("a graph at the node budget was refused"))
    assertEquals(graph.all.size, 64)
    assertEquals(graph.primary, List(root))

  test("a root with 64 suppressed entries exceeds the 64-node budget by one and is refused"):
    val root = IOException("synthetic root")
    (0 until 64).foreach(_ => root.addSuppressed(IOException("synthetic cleanup")))
    assertEquals(FailureCauses.inspect(root), None)

  test("a foreign throwing cause accessor retains uncertainty rather than replacing the original failure"):
    val broken = new IOException("synthetic accessor"):
      override def getCause: Throwable = throw IllegalStateException("synthetic accessor defect")
    assertEquals(FailureCauses.inspect(broken), None)

  test("mustPropagate keeps boxed interrupts and uninspectable graphs, and releases ordinary failures"):
    assert(FailureCauses.mustPropagate(IOException("synthetic box", InterruptedException("synthetic interrupt"))))
    assert(!FailureCauses.mustPropagate(IOException("synthetic ordinary")))
    val nodes = Vector.fill(70)(Node())
    nodes.zip(nodes.tail).foreach((left, right) => left.pointsTo(right))
    assert(FailureCauses.mustPropagate(nodes.head))

  test("mustPropagate keeps an interrupt that appears only on a suppressed cleanup branch"):
    val error = IOException("synthetic primary")
    error.addSuppressed(InterruptedException("synthetic cleanup interrupt"))
    assert(FailureCauses.mustPropagate(error))

  test("cyclic getCause chains terminate primary traversal by identity"):
    val self      = Node()
    self.pointsTo(self)
    val selfGraph = FailureCauses.inspect(self).getOrElse(fail("self-cycle was refused"))
    assertEquals(selfGraph.primary, List(self))
    assertEquals(selfGraph.all, List(self))
    assertEquals(self.reads.get(), 1)
    assert(!FailureCauses.mustPropagate(self))

    val outer      = Node()
    val a          = Node()
    val b          = Node()
    outer.pointsTo(a)
    a.pointsTo(b)
    b.pointsTo(a)
    val cycleGraph = FailureCauses.inspect(outer).getOrElse(fail("cause cycle was refused"))
    assertEquals(cycleGraph.primary, List(outer, a, b))
    assertEquals(cycleGraph.all, List(outer, a, b))
    assertEquals(outer.reads.get(), 1)
    assertEquals(a.reads.get(), 1)
    assertEquals(b.reads.get(), 1)

  test("leaf and non-leaf throwables read getCause once in both inspect and mustPropagate"):
    val leafInspect = Node()
    val leafGraph   = FailureCauses.inspect(leafInspect).getOrElse(fail("leaf node was refused"))
    assertEquals(leafGraph.primary, List(leafInspect))
    assertEquals(leafGraph.all, List(leafInspect))
    assertEquals(leafInspect.reads.get(), 1)

    val leafPropagate = Node()
    assert(!FailureCauses.mustPropagate(leafPropagate))
    assertEquals(leafPropagate.reads.get(), 1)

    val root  = Node()
    val child = Node()
    root.pointsTo(child)
    assert(!FailureCauses.mustPropagate(root))
    assertEquals(root.reads.get(), 1)
    assertEquals(child.reads.get(), 1)

    val boxed = Node()
    boxed.pointsTo(InterruptedException("interrupt"))
    assert(FailureCauses.mustPropagate(boxed))
    assertEquals(boxed.reads.get(), 1)

    val wide = Node()
    (0 until 65).foreach(_ => wide.addSuppressed(IOException("cleanup")))
    assert(FailureCauses.mustPropagate(wide))
    assertEquals(wide.reads.get(), 1)

    val broken = new IOException("synthetic accessor"):
      override def getCause: Throwable = throw IllegalStateException("synthetic accessor defect")
    assert(FailureCauses.mustPropagate(broken))
