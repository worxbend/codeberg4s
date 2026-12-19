package com.worxbend.codeberg4s.transport

import com.worxbend.codeberg4s.auth.{ApiToken, Auth, Password}
import com.worxbend.codeberg4s.core.{CodebergRequest, CodebergResponse, Timer, TransportFailure}
import com.worxbend.codeberg4s.{BaseUri, CodebergConfig, HttpMethod, TransportCause, UserAgent}

import sttp.client4.testing.{BackendStub, RecordingBackend, ResponseStub}
import sttp.model.{Header, StatusCode}

import org.scalacheck.Prop.{AnyOperators, forAll}
import org.scalacheck.{Gen, Prop}

import scala.collection.immutable.TreeMap
import scala.concurrent.duration.FiniteDuration
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Success

import java.nio.charset.StandardCharsets
import java.util.{Base64, Locale}

/** Property-based security and normalization invariants for [[SttpHttpPort]].
  *
  * Covers RFC 9110 request-header preflight acceptance/rejection, mixed-case override resistance for port-owned headers
  * (`Authorization`, `Proxy-Authorization`, `User-Agent`), and response-header case folding and wire-order
  * preservation.
  */
final class SttpHttpPortProps extends PropertyBase:

  private given ExecutionContext = ExecutionContext.parasitic

  private val Idle: Timer[Future] = new Timer[Future]:
    override def nowMillis: Future[Long]                       = Future.successful(0L)
    override def sleep(duration: FiniteDuration): Future[Unit] = Future.never

  private val TcharChars: Vector[Char] =
    (('0' to '9') ++ ('A' to 'Z') ++ ('a' to 'z') ++ Vector('!', '#', '$', '%', '&', '\'', '*', '+', '-', '.', '^', '_',
      '`', '|', '~')).toVector

  private val ValidHeaderValueChars: Vector[Char] = ((0x20 to 0x7E) ++ (0xA0 to 0xFF)).map(_.toChar).toVector

  private val InvalidHeaderNameChars: Vector[Char] =
    Vector(' ', ':', '/', '(', ')', '=', '@', '<', '>', ',', ';', '\\', '"', '[', ']', '?', '{', '}', '\t', '\r', '\n',
      '\u0000', '\u001F', '\u007F', 'É', '☃')

  private val InvalidHeaderValueChars: Vector[Char] =
    Vector('\r', '\n', '\t', '\u0000', '\u001F', '\u007F', '\u0085', '\u0100', '☃', 'Ж')

  private val PortOwnedLower: Set[String] =
    Set("authorization", "proxy-authorization", "user-agent")

  private val validTcharTokenGen: Gen[String] =
    Gen.choose(1, 20).flatMap(len => Gen.listOfN(len, Gen.oneOf(TcharChars)).map(_.mkString))

  private val validCallerHeaderNameGen: Gen[String] =
    validTcharTokenGen.suchThat(name => !PortOwnedLower.contains(name.toLowerCase(Locale.ROOT)))

  private val validHeaderValueGen: Gen[String] =
    Gen.choose(0, 32).flatMap(len => Gen.listOfN(len, Gen.oneOf(ValidHeaderValueChars)).map(_.mkString))

  private val distinctValidHeadersGen: Gen[List[(String, String)]] =
    Gen
      .choose(1, 6)
      .flatMap(n =>
        Gen
          .listOfN(n, validCallerHeaderNameGen.flatMap(name => validHeaderValueGen.map((name, _))))
          .map(entries =>
            entries.zipWithIndex.map {
              case ((name, value), idx) =>
                (s"X-P$idx-$name", value)
            }
          )
      )

  private val invalidHeaderPairGen: Gen[(String, String)] =
    val emptyName = validHeaderValueGen.map("" -> _)

    val badName =
      for
        prefix <- Gen.choose(0, 6).flatMap(n => Gen.listOfN(n, Gen.oneOf(TcharChars)).map(_.mkString))
        bad    <- Gen.oneOf(InvalidHeaderNameChars)
        suffix <- Gen.choose(0, 6).flatMap(n => Gen.listOfN(n, Gen.oneOf(TcharChars)).map(_.mkString))
        value  <- validHeaderValueGen
      yield (s"$prefix$bad$suffix", value)

    val badValue =
      for
        name   <- Gen.oneOf(validCallerHeaderNameGen, Gen.oneOf(PortOwnedLower.toVector).flatMap(PropertyBase.recased))
        prefix <- Gen.choose(0, 8).flatMap(n => Gen.listOfN(n, Gen.oneOf(ValidHeaderValueChars)).map(_.mkString))
        bad    <- Gen.oneOf(InvalidHeaderValueChars)
        suffix <- Gen.choose(0, 8).flatMap(n => Gen.listOfN(n, Gen.oneOf(ValidHeaderValueChars)).map(_.mkString))
      yield (name, s"$prefix$bad$suffix")

    Gen.frequency(1 -> emptyName, 3 -> badName, 3 -> badValue)

  private val tokenValueGen: Gen[String] =
    Gen.choose(8, 24).flatMap(n => Gen.listOfN(n, Gen.alphaNumChar).map(_.mkString))

  private val authGen: Gen[(Auth, List[String])] =
    val anonymous = Gen.const((Auth.Anonymous, Nil))
    val tokenAuth = tokenValueGen.flatMap: raw =>
      ApiToken.from(raw) match
        case Right(tok) => Gen.const((Auth.Token(tok), List(s"token $raw")))
        case Left(_)    => Gen.fail
    val basicAuth =
      for
        user <- tokenValueGen
        pass <- tokenValueGen
        pwd  <- Password.from(pass).fold(_ => Gen.fail, Gen.const)
      yield
        val wire = Base64.getEncoder.encodeToString(s"$user:$pass".getBytes(StandardCharsets.UTF_8))
        (Auth.Basic(user, pwd), List(s"Basic $wire"))
    Gen.oneOf(anonymous, tokenAuth, basicAuth)

  private val userAgentGen: Gen[UserAgent] =
    tokenValueGen.flatMap: suffix =>
      UserAgent.from(s"codeberg4s-prop/$suffix").fold(_ => Gen.fail, Gen.const)

  private val portOwnedInjectionGen: Gen[List[(String, String)]] =
    val single =
      for
        baseName <- Gen.oneOf(PortOwnedLower.toVector)
        cased    <- PropertyBase.recased(baseName)
        value    <- validHeaderValueGen
      yield (cased, value)
    Gen.choose(1, 6).flatMap(n => Gen.listOfN(n, single))

  private val responseHeaderPool: Vector[String] =
    Vector("x-total-count", "link", "set-cookie", "x-café", "cache-control", "x-request-id")

  private val responseHeadersGen: Gen[List[Header]] =
    val singleHeader =
      for
        baseName <- Gen.oneOf(responseHeaderPool)
        cased    <- PropertyBase.recased(baseName)
        value    <- validHeaderValueGen
      yield Header(cased, value)
    Gen.choose(0, 24).flatMap(n => Gen.listOfN(n, singleHeader))

  private def requestWith(headers: List[(String, String)]): CodebergRequest =
    CodebergRequest(
      operation = "props.probe",
      method    = HttpMethod.Get,
      path      = List("probe"),
      query     = Nil,
      headers   = headers,
      body      = None,
    )

  private def runSync(
      port: SttpHttpPort,
      request: CodebergRequest,
  ): Either[TransportFailure, CodebergResponse] =
    port.send(request, "https://codeberg.org/api/v1/probe", CodebergConfig.DefaultMaxResponseBodyBytes).value match
      case Some(Success(result)) => result
      case other                 => fail(s"expected synchronous parasitic completion, got $other")

  property("valid RFC 9110 tchar request headers and Latin-1 non-control values pass preflight".tag(Property)):
    forAll(distinctValidHeadersGen): headers =>
      val backend = RecordingBackend(BackendStub.asynchronousFuture.whenAnyRequest.thenRespondOk())
      val config  = CodebergConfig(Auth.Anonymous).copy(baseUri = BaseUri.Codeberg)
      val port    = SttpHttpPort(backend, config, Idle)
      val result  = runSync(port, requestWith(headers))

      val sentProp = backend.allInteractions.headOption match
        case Some((sent, _)) =>
          val allPresent = headers.forall { case (name, value) => sent.header(name).contains(value) }
          Prop.propBoolean(allPresent).label(s"expected headers $headers in ${sent.headers}")
        case None            =>
          Prop.falsified.label("expected request to reach backend")

      (result.map(_.status) ?= Right(200)) && sentProp

  property("invalid RFC 9110 request headers are refused at preflight without touching the backend".tag(Property)):
    forAll(invalidHeaderPairGen): badHeader =>
      val backend = RecordingBackend(BackendStub.asynchronousFuture.whenAnyRequest.thenRespondOk())
      val config  = CodebergConfig(Auth.Anonymous).copy(baseUri = BaseUri.Codeberg)
      val port    = SttpHttpPort(backend, config, Idle)
      val result  = runSync(port, requestWith(List("Accept" -> "application/json", badHeader)))

      (result ?= Left(TransportFailure(TransportCause.Unknown(SttpHttpPort.UnsafeHeader)))) &&
      (backend.allInteractions.size ?= 0).label("backend must not see a refused request")

  property("mixed-case Authorization, Proxy-Authorization, and User-Agent never override config".tag(Property)):
    forAll(authGen, userAgentGen, portOwnedInjectionGen):
      case ((auth, expectedAuth), userAgent, injected) =>
        val backend = RecordingBackend(BackendStub.asynchronousFuture.whenAnyRequest.thenRespondOk())
        val config  = CodebergConfig(auth).copy(baseUri = BaseUri.Codeberg, userAgent = userAgent)
        val port    = SttpHttpPort(backend, config, Idle)
        val result  = runSync(port, requestWith(injected))

        backend.allInteractions.headOption match
          case Some((sent, _)) =>
            val authValues  = sent.headers.filter(_.is("authorization")).map(_.value).toList
            val proxyValues = sent.headers.filter(_.is("proxy-authorization")).map(_.value).toList
            val uaValues    = sent.headers.filter(_.is("user-agent")).map(_.value).toList
            (result.map(_.status) ?= Right(200)) &&
            (authValues ?= expectedAuth) &&
            (proxyValues ?= Nil) &&
            (uaValues ?= List(userAgent.value))
          case None            =>
            Prop.falsified.label(s"expected request to reach backend, got $result")

  property("response headers fold names case-insensitively and preserve exact wire order".tag(Property)):
    forAll(responseHeadersGen): wireHeaders =>
      val stub   = BackendStub.asynchronousFuture.whenAnyRequest
        .thenRespond(ResponseStub.adjust("{}", StatusCode.Ok, wireHeaders))
      val config = CodebergConfig(Auth.Anonymous).copy(baseUri = BaseUri.Codeberg)
      val port   = SttpHttpPort(stub, config, Idle)
      val result = runSync(port, requestWith(Nil))
      val oracle = wireHeaders.groupBy(h => h.name.toLowerCase(Locale.ROOT)).view.mapValues(_.map(_.value)).toMap

      result match
        case Right(response) =>
          val isTreeMap = response.headers match
            case _: TreeMap[?, ?] => true
            case _                => false
          Prop.propBoolean(isTreeMap).label("response headers must remain TreeMap-backed") &&
          (response.headers ?= oracle)
        case Left(failure)   =>
          Prop.falsified.label(s"expected Right response, got $failure")
