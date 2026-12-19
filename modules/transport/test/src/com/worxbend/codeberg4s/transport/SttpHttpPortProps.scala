package com.worxbend.codeberg4s.transport

import com.worxbend.codeberg4s.auth.{ApiToken, Auth, Password}
import com.worxbend.codeberg4s.core.{CodebergRequest, CodebergResponse, RequestBody, Timer, TransportFailure}
import com.worxbend.codeberg4s.{BaseUri, CodebergConfig, HttpMethod, TransportCause, UserAgent}

import sttp.capabilities.Effect
import sttp.client4.testing.{BackendStub, RecordingBackend, ResponseStub}
import sttp.client4.wrappers.DelegateBackend
import sttp.client4.{Backend, GenericRequest, Response, ResponseException, SttpClientException, basicRequest}
import sttp.model.{Header, ResponseMetadata, StatusCode, Uri}

import org.scalacheck.Prop.{AnyOperators, forAll}
import org.scalacheck.{Gen, Prop}

import scala.collection.immutable.TreeMap
import scala.concurrent.duration.{Duration, DurationInt, DurationLong, FiniteDuration}
import scala.concurrent.{ExecutionContext, Future}
import scala.util.Success

import java.io.{IOException, UncheckedIOException}
import java.net.{MalformedURLException, URISyntaxException}
import java.nio.charset.StandardCharsets
import java.util.{Base64, Locale}
import javax.net.ssl.SSLException

/** Property-based security and normalization invariants for [[SttpHttpPort]].
  *
  * Covers RFC 9110 request-header preflight acceptance/rejection, mixed-case override resistance for port-owned headers
  * (`Authorization`, `Proxy-Authorization`, `User-Agent`, `Host`), response-header case folding and wire-order
  * preservation, `nativeReadTimeout` clamping/rounding/saturation, `detail` credential redaction with surrogate-safe
  * truncation, `RequestBody` media-type/multipart-name preflight rejection, and secret-bearing URI/body scrubbing.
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
    Set("authorization", "proxy-authorization", "user-agent", "host")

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

  property("mixed-case Authorization, Proxy-Authorization, User-Agent, and Host never override config".tag(Property)):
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
            val hostValues  = sent.headers.filter(_.is("host")).map(_.value).toList
            (result.map(_.status) ?= Right(200)) &&
            (authValues ?= expectedAuth) &&
            (proxyValues ?= Nil) &&
            (uaValues ?= List(userAgent.value)) &&
            (hostValues ?= Nil)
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

  private val MaxRepresentableMillis: Long = Long.MaxValue / 1000000L

  private val durationGen: Gen[FiniteDuration] =
    Gen.frequency(
      2 -> Gen.oneOf(Duration.Zero, (-1).nanosecond, (-500).nanoseconds, (-1).second),
      2 -> Gen.choose(Long.MinValue / 2L, -1L).map(_.nanoseconds),
      2 -> Gen.choose(1L, 999999L).map(_.nanoseconds),
      3 -> Gen.choose(1000000L, 10000000000L).map(_.nanoseconds),
      2 -> Gen.choose(Long.MaxValue - 2000000L, Long.MaxValue).map(_.nanoseconds),
    )

  property("nativeReadTimeout clamps non-positive durations to 1 ms, rounds positive up, and saturates".tag(Property)):
    forAll(durationGen): duration =>
      val native      = SttpHttpPort.nativeReadTimeout(duration)
      val nanos       = duration.toNanos
      val maxExactNs  = MaxRepresentableMillis * 1000000L
      val positiveOut = Prop.propBoolean(native >= 1.millisecond && native.toNanos > 0L)
      val exactRule   =
        if nanos <= 0L then native ?= 1.millisecond
        else if nanos <= maxExactNs then
          val delta = native.toNanos - nanos
          Prop.propBoolean(delta >= 0L && delta < 1000000L).label(s"delta=$delta for $duration -> $native")
        else native.toMillis ?= MaxRepresentableMillis
      positiveOut && exactRule

  private val nonAnonymousAuthGen: Gen[(Auth, List[String])] =
    val tokenAuth = tokenValueGen.flatMap: raw =>
      ApiToken.from(raw).fold(_ => Gen.fail, tok => Gen.const((Auth.Token(tok), List(raw))))
    val basicAuth =
      for
        user <- tokenValueGen
        pass <- tokenValueGen
        pwd  <- Password.from(pass).fold(_ => Gen.fail, Gen.const)
      yield
        val wire = Base64.getEncoder.encodeToString(s"$user:$pass".getBytes(StandardCharsets.UTF_8))
        (Auth.Basic(user, pwd), List(pass, wire))
    Gen.oneOf(tokenAuth, basicAuth)

  private val surrogateAwareChunkGen: Gen[String] =
    val atom = Gen.frequency(
      6 -> Gen.alphaNumChar.map(_.toString),
      2 -> Gen.oneOf(" ", "-", "é", "雪"),
      3 -> Gen.oneOf("😀", "🚀", "𐐷"),
    )
    Gen.choose(0, 220).flatMap(n => Gen.listOfN(n, atom).map(_.mkString))

  private def hasNoUnpairedSurrogates(value: String): Boolean =
    @scala.annotation.tailrec
    def loop(index: Int): Boolean =
      if index >= value.length then true
      else
        val c = value.charAt(index)
        if Character.isHighSurrogate(c) then
          index + 1 < value.length && Character.isLowSurrogate(value.charAt(index + 1)) && loop(index + 2)
        else if Character.isLowSurrogate(c) then false
        else loop(index + 1)
    loop(0)

  private def rawFailingBackend(error: Throwable): Backend[Future] =
    new DelegateBackend[Future, Any](BackendStub.asynchronousFuture) with Backend[Future]:
      override def send[T](request: GenericRequest[T, Any & Effect[Future]]): Future[Response[T]] =
        Future.failed(error)

  property("transport failure detail redacts secrets and truncates without splitting UTF-16 surrogates".tag(Property)):
    forAll(nonAnonymousAuthGen, surrogateAwareChunkGen, surrogateAwareChunkGen):
      case ((auth, secrets), prefix, suffix) =>
        val embedded = secrets.head
        val message  = s"$prefix$embedded$suffix"
        val config   = CodebergConfig(auth).copy(baseUri = BaseUri.Codeberg)
        val port     = SttpHttpPort(rawFailingBackend(IOException(message)), config, Idle)
        runSync(port, requestWith(Nil)) match
          case Left(TransportFailure(TransportCause.ConnectionFailed(detail))) =>
            val boundedLen = Prop.propBoolean(detail.length <= SttpHttpPort.MaxDetailLength)
              .label(s"detail length ${detail.length} exceeded ${SttpHttpPort.MaxDetailLength}")
            val noSecrets  = Prop.propBoolean(secrets.forall(secret => !detail.contains(secret)))
              .label(s"secret leaked in detail: $detail")
            val validUtf16 = Prop.propBoolean(hasNoUnpairedSurrogates(detail))
              .label(s"unpaired surrogate in detail: $detail")
            boundedLen && noSecrets && validUtf16
          case other                                                           =>
            Prop.falsified.label(s"expected ConnectionFailed, got $other")

  private val unicodeBlankGen: Gen[String] =
    Gen
      .choose(0, 6)
      .flatMap(n =>
        Gen.listOfN(n, Gen.oneOf(' ', '\t', '\u00A0', '\u2003', '\u2007', '\u202F', '\u3000')).map(_.mkString)
      )

  private val unsafeMediaTypeGen: Gen[String] =
    val bad =
      for
        prefix <- Gen.choose(0, 10).flatMap(n => Gen.listOfN(n, Gen.alphaNumChar).map(_.mkString))
        ch     <- Gen.oneOf('\r', '\n', '\u0000', '\t', '\u001F', '\u007F', '\u0100', '☃', 'Ж')
        suffix <- Gen.choose(0, 10).flatMap(n => Gen.listOfN(n, Gen.alphaNumChar).map(_.mkString))
      yield s"$prefix$ch$suffix"
    Gen.frequency(2 -> unicodeBlankGen, 3 -> bad)

  private val unsafeBodyGen: Gen[(RequestBody, String)] =
    val payload    = Array[Byte](1, 2, 3)
    val textBad    = unsafeMediaTypeGen.map(mt => (RequestBody.Text("hi", mt), SttpHttpPort.UnsafeMediaType))
    val binBad     = unsafeMediaTypeGen.map(mt => (RequestBody.Binary(payload, mt), SttpHttpPort.UnsafeMediaType))
    val mpBadMt    = unsafeMediaTypeGen.map(mt =>
      (RequestBody.Multipart("file", "notes.txt", payload, mt), SttpHttpPort.UnsafeMultipartMediaType)
    )
    val mpBadField = unicodeBlankGen.map(field =>
      (RequestBody.Multipart(field, "notes.txt", payload, "text/plain"), SttpHttpPort.UnsafeMultipartName)
    )
    val mpBadFile  = unicodeBlankGen.map(file =>
      (RequestBody.Multipart("file", file, payload, "text/plain"), SttpHttpPort.UnsafeMultipartName)
    )
    Gen.oneOf(textBad, binBad, mpBadMt, mpBadField, mpBadFile)

  property("malformed, Unicode-blank, or non-Latin-1 RequestBody media types and multipart names are refused".tag(
    Property
  )):
    forAll(unsafeBodyGen): (body, expectedDetail) =>
      val backend = RecordingBackend(BackendStub.asynchronousFuture.whenAnyRequest.thenRespondOk())
      val config  = CodebergConfig(Auth.Anonymous).copy(baseUri = BaseUri.Codeberg)
      val port    = SttpHttpPort(backend, config, Idle)
      val request = requestWith(Nil).copy(method = HttpMethod.Post, body = Some(body))
      val result  = runSync(port, request)

      (result ?= Left(TransportFailure(TransportCause.Unknown(expectedDetail)))) &&
      (backend.allInteractions.size ?= 0).label("backend must not see a refused body")

  private val secretUriFailureGen: Gen[(Throwable, List[String])] =
    for
      hostSlug    <- tokenValueGen
      querySecret <- tokenValueGen
      bodySecret  <- tokenValueGen
      ioSecret    <- tokenValueGen
      statusCode  <- Gen.oneOf(400, 401, 403, 500, 502)
      redirects   <- Gen.choose(1, 20)
      reason      <- Gen.oneOf("Malformed query", "   ", "\u00A0", "\u2007", "\u202F", "\u2003", "Illegal escape")
      shape       <- Gen.choose(0, 8)
      wrapMode    <- Gen.choose(0, 7)
    yield
      val host               = s"host-$hostSlug.invalid"
      val secretQ            = s"qsec-$querySecret"
      val secretB            = s"bsec-$bodySecret"
      val secretIo           = s"iosec-$ioSecret"
      val rawUri             = s"https://$host/api/v1/probe?token=$secretQ"
      val sttpReq            = basicRequest.get(Uri.unsafeParse(rawUri))
      val meta               = ResponseMetadata(StatusCode(statusCode), "err", Nil)
      val inner: Throwable   = shape match
        case 0 => SttpClientException.TimeoutException(sttpReq, Option.empty[Exception].orNull)
        case 1 => SttpClientException.ConnectException(sttpReq, Option.empty[Exception].orNull)
        case 2 => SttpClientException.ReadException(sttpReq, Option.empty[Exception].orNull)
        case 3 => SttpClientException.TooManyRedirectsException(sttpReq, redirects)
        case 4 =>
          SttpClientException.ResponseHandlingException(
            sttpReq,
            ResponseException.UnexpectedStatusCode(secretB, meta),
          )
        case 5 =>
          SttpClientException.ResponseHandlingException(
            sttpReq,
            ResponseException.DeserializationException(secretB, IOException(secretIo), meta),
          )
        case 6 =>
          ResponseException.UnexpectedStatusCode(secretB, meta)
        case 7 =>
          MalformedURLException(s"no protocol: $rawUri")
        case _ => URISyntaxException(rawUri, reason)
      val wrapped: Throwable = wrapMode match
        case 0 => inner
        case 1 => IOException(inner)
        case 2 => SSLException(inner)
        case 3 => UncheckedIOException(IOException(inner))
        case 4 => IllegalArgumentException(inner.getMessage, inner)
        case 5 => IOException(inner.getMessage, inner)
        case 6 => SttpClientException.ConnectException(sttpReq, Exception(inner))
        case _ =>
          val selfCyclic = new IOException(s"https://$host/api/v1?token=$secretQ&$secretB&$secretIo"):
            override def getCause: Throwable = this
          selfCyclic
      (wrapped, List(host, secretQ, secretB, secretIo))

  property("secret-bearing URIs and response bodies are scrubbed on SttpClientException, URISyntaxException, and MalformedURLException"
    .tag(Property)):
    forAll(secretUriFailureGen): (error, forbidden) =>
      val config = CodebergConfig(Auth.Anonymous).copy(baseUri = BaseUri.Codeberg)
      val port   = SttpHttpPort(rawFailingBackend(error), config, Idle)
      runSync(port, requestWith(Nil)) match
        case Left(failure) =>
          val rendered = failure.toString
          Prop.propBoolean(forbidden.forall(secret => !rendered.contains(secret)))
            .label(s"forbidden secret from $forbidden leaked in $rendered")
        case Right(other)  =>
          Prop.falsified.label(s"expected Left failure, got $other")

  property("MalformedURLException scrubs secrets, classifies as Unknown, and preserves outer specific wrappers".tag(
    Property
  )):
    forAll(tokenValueGen, tokenValueGen, Gen.choose(0, 7)): (hostSlug, querySecret, wrapMode) =>
      val host              = s"host-$hostSlug.invalid"
      val secretQ           = s"qsec-$querySecret"
      val rawUrl            = s"https://$host/api/v1/probe?token=$secretQ"
      val sttpReq           = basicRequest.get(Uri.unsafeParse(rawUrl))
      val malformed         = MalformedURLException(s"no protocol: $rawUrl")
      val (error, expected) = wrapMode match
        case 0 => (malformed: Throwable, TransportCause.Unknown("invalid request URI"): TransportCause)
        case 1 =>
          (SttpClientException.ConnectException(sttpReq, malformed), TransportCause.Unknown("invalid request URI"))
        case 2 => (SttpClientException.ReadException(sttpReq, malformed), TransportCause.Unknown("invalid request URI"))
        case 3 => (IOException(malformed), TransportCause.Unknown("invalid request URI"))
        case 4 => (UncheckedIOException(malformed), TransportCause.Unknown("invalid request URI"))
        case 5 =>
          (IllegalArgumentException(malformed.getMessage, malformed), TransportCause.Unknown("invalid request URI"))
        case 6 => (SSLException(malformed), TransportCause.Tls("invalid request URI"))
        case _ => (SSLException(malformed.getMessage, malformed), TransportCause.Tls("invalid request URI"))
      val config            = CodebergConfig(Auth.Anonymous).copy(baseUri = BaseUri.Codeberg)
      val port              = SttpHttpPort(rawFailingBackend(error), config, Idle)
      runSync(port, requestWith(Nil)) match
        case Left(TransportFailure(cause)) =>
          val rendered = cause.toString
          (cause ?= expected) &&
          Prop.propBoolean(!rendered.contains(host) && !rendered.contains(secretQ))
            .label(s"secret leaked in $rendered")
        case Right(other)                  =>
          Prop.falsified.label(s"expected Left failure, got $other")

  property("Unicode-blank URISyntaxException reasons fall back to invalid request URI without leaking secrets".tag(
    Property
  )):
    forAll(tokenValueGen, tokenValueGen, unicodeBlankGen): (hostSlug, querySecret, blankReason) =>
      val host    = s"host-$hostSlug.invalid"
      val secretQ = s"qsec-$querySecret"
      val rawUri  = s"https://$host/api/v1/probe?token=$secretQ"
      val error   = URISyntaxException(rawUri, blankReason)
      val config  = CodebergConfig(Auth.Anonymous).copy(baseUri = BaseUri.Codeberg)
      val port    = SttpHttpPort(rawFailingBackend(error), config, Idle)
      runSync(port, requestWith(Nil)) match
        case Left(TransportFailure(cause)) =>
          val rendered = cause.toString
          (cause ?= TransportCause.Unknown("invalid request URI")) &&
          Prop.propBoolean(!rendered.contains(host) && !rendered.contains(secretQ))
            .label(s"secret leaked in $rendered")
        case Right(other)                  =>
          Prop.falsified.label(s"expected Left failure, got $other")

  property("ResponseHandlingException wrapping DeserializationException with inner IOException stays scrubbed Unknown"
    .tag(Property)):
    forAll(tokenValueGen, tokenValueGen, tokenValueGen, Gen.oneOf(400, 401, 403, 500, 502)):
      (hostSlug, bodySecret, ioSecret, statusCode) =>
        val host    = s"host-$hostSlug.invalid"
        val secretB = s"bsec-$bodySecret"
        val secretI = s"iosec-$ioSecret"
        val sttpReq = basicRequest.get(Uri.unsafeParse(s"https://$host/api/v1/probe?token=$secretB"))
        val meta    = ResponseMetadata(StatusCode(statusCode), "err", Nil)
        val error   = SttpClientException.ResponseHandlingException(
          sttpReq,
          ResponseException.DeserializationException(secretB, IOException(secretI), meta),
        )
        val config  = CodebergConfig(Auth.Anonymous).copy(baseUri = BaseUri.Codeberg)
        val port    = SttpHttpPort(rawFailingBackend(error), config, Idle)
        runSync(port, requestWith(Nil)) match
          case Left(TransportFailure(TransportCause.Unknown(detail))) =>
            (detail ?= s"response handling failed (HTTP $statusCode)") &&
            Prop.propBoolean(!detail.contains(host) && !detail.contains(secretB) && !detail.contains(secretI))
              .label(s"secret leaked in $detail")
          case other                                                  =>
            Prop.falsified.label(s"expected scrubbed Unknown, got $other")

  private val controlCharGen: Gen[Char] =
    Gen.oneOf('\u0000', '\u0007', '\t', '\n', '\r', '\u001F', '\u007F', '\u0085', '\u009F')

  private val safePathAtomGen: Gen[String] =
    val safeChar = Gen.frequency(
      8 -> Gen.alphaNumChar,
      2 -> Gen.oneOf('-', '_', '~', ' ', '.'),
    )
    Gen.choose(1, 10).flatMap(n => Gen.listOfN(n, safeChar).map(_.mkString)).suchThat(s => s != "." && s != "..")

  private val validPathSegmentGen: Gen[String] =
    Gen.frequency(
      3 -> safePathAtomGen,
      2 ->
        (for
          a <- safePathAtomGen
          b <- safePathAtomGen
        yield s"$a/$b"),
      1 -> safePathAtomGen.map(s => s"$s/"),
    )

  private val unsafePathSegmentGen: Gen[String] =
    val empty     = Gen.const("")
    val traversal =
      for
        dot   <- Gen.oneOf(".", "..")
        shape <- Gen.choose(0, 3)
        a     <- safePathAtomGen
        b     <- safePathAtomGen
      yield shape match
        case 0 => dot
        case 1 => s"$a/$dot"
        case 2 => s"$dot/$b"
        case _ => s"$a/$dot/$b"
    val control   =
      for
        prefix <- safePathAtomGen
        ctrl   <- controlCharGen
        suffix <- safePathAtomGen
      yield s"$prefix$ctrl$suffix"
    Gen.frequency(1 -> empty, 3 -> traversal, 3 -> control)

  property("valid non-empty, control-free, traversal-free path segments pass preflight".tag(Property)):
    forAll(Gen.choose(0, 5).flatMap(n => Gen.listOfN(n, validPathSegmentGen))): path =>
      val backend = RecordingBackend(BackendStub.asynchronousFuture.whenAnyRequest.thenRespondOk())
      val config  = CodebergConfig(Auth.Anonymous).copy(baseUri = BaseUri.Codeberg)
      val port    = SttpHttpPort(backend, config, Idle)
      val result  = runSync(port, requestWith(Nil).copy(path = path))

      (result.map(_.status) ?= Right(200)) &&
      (backend.allInteractions.size ?= 1).label("valid path must reach backend")

  property("empty, control-bearing, or traversal path segments are refused at preflight".tag(Property)):
    forAll(
      Gen.choose(0, 3).flatMap(n => Gen.listOfN(n, validPathSegmentGen)),
      unsafePathSegmentGen,
      Gen.choose(0, 3).flatMap(n => Gen.listOfN(n, validPathSegmentGen)),
    ): (before, bad, after) =>
      val backend = RecordingBackend(BackendStub.asynchronousFuture.whenAnyRequest.thenRespondOk())
      val config  = CodebergConfig(Auth.Anonymous).copy(baseUri = BaseUri.Codeberg)
      val port    = SttpHttpPort(backend, config, Idle)
      val result  = runSync(port, requestWith(Nil).copy(path = before ::: (bad :: after)))

      (result ?= Left(TransportFailure(TransportCause.Unknown(SttpHttpPort.UnsafePathSegment)))) &&
      (backend.allInteractions.size ?= 0).label("backend must not see a refused path")
