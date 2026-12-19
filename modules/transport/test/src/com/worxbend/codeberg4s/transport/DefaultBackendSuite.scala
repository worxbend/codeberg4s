package com.worxbend.codeberg4s.transport

import com.worxbend.codeberg4s.syntax.discard

import sttp.client4.BackendOptions

import munit.FunSuite

import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.ExecutionContextExecutorService
import scala.concurrent.duration.{Duration, DurationInt, FiniteDuration}
import scala.jdk.CollectionConverters.SetHasAsScala
import scala.jdk.DurationConverters.ScalaDurationOps
import scala.jdk.OptionConverters.RichOptional

import java.net.Authenticator
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.http.HttpClient
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** What [[SttpHttpPort.defaultBackend]] builds, and what closing it actually releases.
  *
  * Unlike the BackendStub suites, these tests build a real `java.net.http.HttpClient`, because the behaviour under test
  * is a lifecycle and a stub has none. No test here sends a request, so nothing touches the network: the JDK starts the
  * client's selector thread when the client is built, and `isTerminated` reports on it without a socket ever being
  * opened.
  */
final class DefaultBackendSuite extends FunSuite:

  test("closing a backend that owns its JDK client terminates that client"):
    withExecutor: executor =>
      val client  = SttpHttpPort.defaultHttpClient(DefaultBackendSuite.ConnectTimeout, executor)
      val backend = SttpHttpPort.owning(client, executor)

      assert(!client.isTerminated, "a client that was never closed already reports itself terminated")

      backend.close().discard

      assert(
        client.awaitTermination(DefaultBackendSuite.TerminationLimit.toJava),
        "close() left the JDK HTTP client running",
      )

  test("closing the backend leaves the caller's execution context running"):
    withExecutor: executor =>
      val backend =
        SttpHttpPort.owning(SttpHttpPort.defaultHttpClient(DefaultBackendSuite.ConnectTimeout, executor), executor)

      Await.result(backend.close(), DefaultBackendSuite.TerminationLimit)

      assert(!executor.isShutdown, "closing the backend shut down an execution context the caller owns")

  test("the client is built the way sttp's redirect wrapper needs it"):
    withExecutor: executor =>
      val client = SttpHttpPort.defaultHttpClient(DefaultBackendSuite.ConnectTimeout, executor)
      try
        // sttp wraps every HttpClientFutureBackend in FollowRedirectsBackend,
        // which applies the redirect policy itself. A JDK client that followed
        // redirects as well would apply it twice, which is why sttp's own
        // defaultClient sets NEVER and why this one has to agree.
        assertEquals(client.followRedirects, HttpClient.Redirect.NEVER)
        assertEquals(client.connectTimeout.toScala, Some(DefaultBackendSuite.ConnectTimeout.toJava))
        assertEquals(client.executor.toScala, Option[Executor](executor))
      finally client.shutdown()

  test("default backend close is idempotent and never shuts down its caller execution context"):
    withExecutor: executor =>
      val backend  = SttpHttpPort.defaultBackend(DefaultBackendSuite.ConnectTimeout, executor)
      val first    = backend.close()
      val repeated = backend.close()
      assert(first eq repeated, "close did not reuse its release outcome")
      Await.result(first, DefaultBackendSuite.TerminationLimit)
      assert(!executor.isShutdown, "default backend closed its caller executor")

  test("a proxy's credentials answer the proxy's own challenge"):
    val answer = SttpHttpPort.proxyCredentialsFor(Authenticator.RequestorType.PROXY, DefaultBackendSuite.ProxyAuth)

    assertEquals(answer.map(_.getUserName), Some("alice"))
    assertEquals(answer.map(_.getPassword.mkString), Some("s3cret"))

  test("a proxy's credentials are withheld from an origin server's challenge"):
    // A java.net.Authenticator is consulted for origin-server challenges too.
    // Answering one with the proxy's password would hand that password to
    // whichever host the request was aimed at.
    assertEquals(
      SttpHttpPort.proxyCredentialsFor(Authenticator.RequestorType.SERVER, DefaultBackendSuite.ProxyAuth),
      None,
    )

  test("proxy configuration without auth installs the proxy selector and no authenticator"):
    val options = BackendOptions.httpProxy("127.0.0.1", 8080)
    withExecutor: executor =>
      val client = SttpHttpPort.httpClient(DefaultBackendSuite.ConnectTimeout, executor, options.proxy)
      try
        val selector = client.proxy.toScala.getOrElse(fail("expected a ProxySelector on the configured HttpClient"))
        val selected = selector.select(URI.create("https://codeberg.org"))
        assertEquals(selected.size(), 1)
        assertEquals(selected.get(0).`type`(), Proxy.Type.HTTP)
        assertEquals(selected.get(0).address(), InetSocketAddress.createUnresolved("127.0.0.1", 8080))
        assertEquals(client.authenticator.toScala, None)
      finally client.shutdown()

  test("proxy configuration with auth installs ProxyAuthenticator answering only proxy challenges"):
    val options = BackendOptions.httpProxy("127.0.0.1", 8080, "alice", "s3cret")
    withExecutor: executor =>
      val client = SttpHttpPort.httpClient(DefaultBackendSuite.ConnectTimeout, executor, options.proxy)
      try
        assert(client.proxy.toScala.isDefined, "expected a ProxySelector on the configured HttpClient")
        val authenticator =
          client.authenticator.toScala.getOrElse(fail("expected a ProxyAuthenticator on the configured HttpClient"))
        val proxyUrl      = URI.create("http://127.0.0.1:8080").toURL
        val proxyAnswer   = Option(
          authenticator.requestPasswordAuthenticationInstance(
            "127.0.0.1",
            InetAddress.getLoopbackAddress,
            8080,
            "http",
            "proxy",
            "Basic",
            proxyUrl,
            Authenticator.RequestorType.PROXY,
          )
        )
        val serverAnswer  = Option(
          authenticator.requestPasswordAuthenticationInstance(
            "codeberg.org",
            InetAddress.getLoopbackAddress,
            443,
            "https",
            "origin",
            "Basic",
            URI.create("https://codeberg.org").toURL,
            Authenticator.RequestorType.SERVER,
          )
        )
        assertEquals(proxyAnswer.map(_.getUserName), Some("alice"))
        assertEquals(proxyAnswer.map(_.getPassword.mkString), Some("s3cret"))
        assertEquals(serverAnswer, None)
      finally client.shutdown()

  test("httpClient with a non-Executor ExecutionContext omits custom executor wiring"):
    val client = SttpHttpPort.httpClient(DefaultBackendSuite.ConnectTimeout, ExecutionContext.global, None)
    try assertEquals(client.followRedirects, HttpClient.Redirect.NEVER)
    finally client.shutdown()

  test("zero-arg defaultBackend builds a closeable backend"):
    val backend = SttpHttpPort.defaultBackend()
    Await.result(backend.close(), DefaultBackendSuite.TerminationLimit)

  test("defaultBackend rejects a zero connect timeout and shuts down its owned executor without leaking threads"):
    withExecutor: executor =>
      val before = liveIoThreads()
      val error  = intercept[IllegalArgumentException]:
        SttpHttpPort.defaultBackend(Duration.Zero, executor).discard
      assert(Option(error.getMessage).exists(_.nonEmpty), s"expected diagnostic message, got $error")
      assert(!executor.isShutdown, "failed defaultBackend construction shut down the caller executor")
      assertEquals(
        liveIoThreads().diff(before),
        Set.empty[Long],
        "failed defaultBackend construction leaked an I/O thread",
      )

  private def liveIoThreads(): Set[Long] =
    Thread.getAllStackTraces.keySet().asScala.collect {
      case thread if thread.getName.startsWith("codeberg4s-http-io-") => thread.threadId()
    }.toSet

  /** Runs `use` against an execution context that is also an `ExecutorService`, and shuts that service down afterwards.
    *
    * Being an `Executor` is the point rather than an incidental detail: it is the property that made sttp decline to
    * release the HTTP client, so a fixture without it would exercise the one case the defect never reached.
    */
  private def withExecutor(use: ExecutionContextExecutorService => Unit): Unit =
    val executor = ExecutionContext.fromExecutorService(Executors.newSingleThreadExecutor())

    try use(executor)
    finally executor.shutdown()

object DefaultBackendSuite:

  private val ConnectTimeout: FiniteDuration = 3.seconds

  /** Credentials that must reach a proxy and no one else. */
  private val ProxyAuth: BackendOptions.ProxyAuth = BackendOptions.ProxyAuth("alice", "s3cret")

  /** Generous on purpose. An idle client terminates in single-digit milliseconds; this is a hang detector, not a race
    * the test is trying to win.
    */
  private val TerminationLimit: FiniteDuration = 10.seconds
