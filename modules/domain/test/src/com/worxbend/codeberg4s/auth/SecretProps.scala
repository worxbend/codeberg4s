package com.worxbend.codeberg4s.auth

import com.worxbend.codeberg4s.ApiErrorBody
import com.worxbend.codeberg4s.CallContext
import com.worxbend.codeberg4s.CodebergConfig
import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.HttpMethod
import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.PropertyBase
import com.worxbend.codeberg4s.TransportCause
import com.worxbend.codeberg4s.TrimmedText
import com.worxbend.codeberg4s.ValidationError
import com.worxbend.codeberg4s.organizations.{TeamInvite, TeamInviteId, TeamInviteToken}
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.repositories.actions.{RegisteredRunner, RunnerId, RunnerRegistrationToken, SecretValue}
import com.worxbend.codeberg4s.repositories.admin.{RemoteAuth, RemoteCredential}
import com.worxbend.codeberg4s.repositories.hooks.HookSecret
import com.worxbend.codeberg4s.users.account.{ClientSecret, OAuth2Application, OAuth2ApplicationId}

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.AnyOperators
import org.scalacheck.Prop.forAll

/** The redaction guarantee, stated over every secret rather than over one example.
  *
  * `ApiToken` and `Password` exist for exactly one reason: a credential must not be able to reach a log line, an
  * exception message or a bug report by accident. Both types buy that guarantee with an overridden `toString` on a
  * final class — their Scaladoc explains why an `opaque type … = String` cannot, since outside its defining scope
  * `s"$token"` would dispatch to `String`'s own `toString` and print the secret.
  *
  * The central property below is the one that would catch that regression. It takes a generated secret, threads it
  * through every rendering path this library has — the wrapper itself, string interpolation, the enclosing `Auth` case,
  * a whole `CodebergConfig`, a collection holding one, and `CodebergError.describe` for an error built with the secret
  * interpolated into every free-form position an error has — and asserts that not one of those strings contains the
  * material. An example-based test can only check the paths someone thought of; this checks them for every secret, and
  * fails naming the path that leaked.
  *
  * Secrets are generated as 24 alphanumeric characters. That length matters: every other string in a rendering is a
  * short fixed literal, so a 24-character random value cannot appear in one by coincidence, and `contains` is therefore
  * a sound leak detector rather than a source of false alarms.
  */
final class SecretProps extends PropertyBase:

  private val secrets: Gen[String] =
    Gen.listOfN(24, Gen.oneOf(('a' to 'z') ++ ('A' to 'Z') ++ ('0' to '9'))).map(_.mkString)

  private val headerHostileText: Gen[String] =
    Gen.frequency(
      3 -> PropertyBase.hostileText,
      1 -> Gen.oneOf("\u2003", "\u3000", " \u2003\n", "token☃secret", "tok日en", "token-é"),
      1 -> Gen.nonEmptyListOf(Gen.oneOf('a', 'Z', '0', ' ', '\t', '\n', '\u0000', '\u2003', '☃', 'é')).map(_.mkString),
    )

  private def tokenOf(secret: String): ApiToken =
    ApiToken.from(secret) match
      case Right(token) => token
      case Left(error)  => fail(s"the generator produced an unusable token: ${error.message}")

  private def passwordOf(secret: String): Password =
    Password.from(secret) match
      case Right(password) => password
      case Left(error)     => fail(s"the generator produced an unusable password: ${error.message}")

  private def secretValueOf(secret: String): SecretValue =
    SecretValue.from(secret) match
      case Right(value) => value
      case Left(error)  => fail(s"the generator produced an unusable secret value: ${error.message}")

  private def runnerTokenOf(secret: String): RunnerRegistrationToken =
    RunnerRegistrationToken.from(secret) match
      case Right(token) => token
      case Left(error)  => fail(s"the generator produced an unusable runner token: ${error.message}")

  private def remoteCredentialOf(secret: String): RemoteCredential =
    RemoteCredential.from(secret) match
      case Right(credential) => credential
      case Left(error)       => fail(s"the generator produced an unusable remote credential: ${error.message}")

  private def hookSecretOf(secret: String): HookSecret =
    HookSecret.from(secret) match
      case Right(value) => value
      case Left(error)  => fail(s"the generator produced an unusable hook secret: ${error.message}")

  private def clientSecretOf(secret: String): ClientSecret =
    ClientSecret.from(secret) match
      case Right(value) => value
      case Left(error)  => fail(s"the generator produced an unusable client secret: ${error.message}")

  private def teamInviteTokenOf(secret: String): TeamInviteToken =
    TeamInviteToken.from(secret) match
      case Right(token) => token
      case Left(error)  => fail(s"the generator produced an unusable team invite token: ${error.message}")

  private def isPaddingControl(char: Char): Boolean =
    char match
      case '\t' | '\n' | '\u000b' | '\f' | '\r' => true
      case _ => false

  private def hasEdgeHardControl(value: String): Boolean =
    val leadingHard  = value.takeWhile(_ <= ' ').exists(c => c.isControl && !isPaddingControl(c))
    val trailingHard = value.reverseIterator.takeWhile(_ <= ' ').exists(c => c.isControl && !isPaddingControl(c))
    leadingHard || trailingHard

  /** A call context with the token interpolated into every field that carries free text.
    *
    * This is the accident the type is defending against: someone builds a context out of a configuration value without
    * thinking about it. Interpolation must render the mask, so the context is harmless.
    */
  private def contextAround(token: ApiToken): CallContext =
    CallContext(
      operation  = s"issues.list-$token",
      method     = HttpMethod.Get,
      uri        = s"https://codeberg.org/api/v1/repos/owner/name/issues?token=$token",
      requestId  = Some(s"$token"),
      durationMs = 12L,
    )

  /** Every case of the error ADT, each built with the token interpolated into every free-form position it has. */
  private def errorsAround(token: ApiToken): Vector[(String, CodebergError)] =
    val context        = contextAround(token)
    Vector(
      "Transport"        -> CodebergError.Transport(context, TransportCause.Unknown(s"$token")),
      "Api"              -> CodebergError.Api(
        context,
        401,
        ApiErrorBody(Some(s"$token"), Some(s"$token"), List(s"$token")),
        None,
      ),
      "DecodingFailed"   -> CodebergError.DecodingFailed(
        context,
        s"$token",
        JsonPath.of("auth", "token"),
        s"$token",
      ),
      "Validation"       -> ValidationError("apiToken", s"$token"),
      "RetriesExhausted" -> CodebergError.RetriesExhausted(
        context,
        3,
        CodebergError.Transport(context, TransportCause.Timeout(s"$token")),
      ),
      // The one case with no free-form position and no CallContext: its
      // rendering is built from two numbers. Listed anyway, so that the claim
      // "every case of the error ADT" stays a claim about the whole ADT and a
      // later case that does carry text is added beside a neighbour rather
      // than into a gap nobody notices.
      "WalkTruncated"    -> CodebergError.WalkTruncated(3, PageParams.First),
    )

  /** Every way this library can turn a credential into text, named so a failure says which path leaked. */
  private def renderings(secret: String): Vector[(String, String)] =
    val token            = tokenOf(secret)
    val password         = passwordOf(secret)
    val secretValue      = secretValueOf(secret)
    val runnerToken      = runnerTokenOf(secret)
    val remoteCredential = remoteCredentialOf(secret)
    val hookSecret       = hookSecretOf(secret)
    val clientSecret     = clientSecretOf(secret)
    val teamInviteToken  = teamInviteTokenOf(secret)
    val runner           = RegisteredRunner(Some(RunnerId("1")), Some("uuid-1"), runnerToken)
    val oauthAppId       = OAuth2ApplicationId.from(1L) match
      case Right(value) => value
      case Left(error)  => fail(s"unexpected OAuth2ApplicationId error: ${error.message}")
    val oauthApp         = OAuth2Application(
      id                   = oauthAppId,
      name                 = Some("app"),
      clientId             = Some("cid"),
      clientSecret         = Some(clientSecret),
      redirectUris         = Vector.empty,
      isConfidentialClient = true,
      createdAt            = None,
    )
    val teamInviteId     = TeamInviteId.from(1L) match
      case Right(value) => value
      case Left(error)  => fail(s"unexpected TeamInviteId error: ${error.message}")
    val teamInvite       = TeamInvite(
      id        = teamInviteId,
      orgId     = Some(2L),
      teamId    = None,
      inviter   = None,
      invited   = None,
      email     = Some("invitee@example.org"),
      token     = Some(teamInviteToken),
      isExpired = false,
      createdAt = None,
      expiresAt = None,
    )
    Vector(
      "ApiToken.toString"                -> token.toString,
      "ApiToken interpolated"            -> s"$token",
      "ApiToken.redacted"                -> token.redacted,
      "Option[ApiToken]"                 -> Option(token).toString,
      "List[ApiToken]"                   -> List(token).toString,
      "Auth.Token"                       -> Auth.Token(token).toString,
      "CodebergConfig(token)"            -> CodebergConfig(Auth.Token(token)).toString,
      "Password.toString"                -> password.toString,
      "Password interpolated"            -> s"$password",
      "Password.redacted"                -> password.redacted,
      "Auth.Basic"                       -> Auth.Basic("someone", password).toString,
      "CodebergConfig(basic)"            -> CodebergConfig(Auth.Basic("someone", password)).toString,
      "Map[String, Password]"            -> Map("password" -> password).toString,
      "SecretValue.toString"             -> secretValue.toString,
      "SecretValue interpolated"         -> s"$secretValue",
      "SecretValue.redacted"             -> secretValue.redacted,
      "Option[SecretValue]"              -> Option(secretValue).toString,
      "List[SecretValue]"                -> List(secretValue).toString,
      "Map[String, SecretValue]"         -> Map("secret" -> secretValue).toString,
      "RunnerRegistrationToken.toString" -> runnerToken.toString,
      "RunnerRegistrationToken interp"   -> s"$runnerToken",
      "RunnerRegistrationToken.redacted" -> runnerToken.redacted,
      "Option[RunnerRegistrationToken]"  -> Option(runnerToken).toString,
      "RegisteredRunner"                 -> runner.toString,
      "RemoteCredential.toString"        -> remoteCredential.toString,
      "RemoteCredential interpolated"    -> s"$remoteCredential",
      "RemoteCredential.redacted"        -> remoteCredential.redacted,
      "Option[RemoteCredential]"         -> Option(remoteCredential).toString,
      "RemoteAuth.Token"                 -> RemoteAuth.Token(remoteCredential).toString,
      "RemoteAuth.Password"              -> RemoteAuth.Password("someone", remoteCredential).toString,
      "HookSecret.toString"              -> hookSecret.toString,
      "HookSecret interpolated"          -> s"$hookSecret",
      "HookSecret.redacted"              -> hookSecret.redacted,
      "Option[HookSecret]"               -> Option(hookSecret).toString,
      "Map[String, HookSecret]"          -> Map("hook" -> hookSecret).toString,
      "ClientSecret.toString"            -> clientSecret.toString,
      "ClientSecret interpolated"        -> s"$clientSecret",
      "ClientSecret.redacted"            -> clientSecret.redacted,
      "Option[ClientSecret]"             -> Option(clientSecret).toString,
      "OAuth2Application"                -> oauthApp.toString,
      "TeamInviteToken.toString"         -> teamInviteToken.toString,
      "TeamInviteToken interpolated"     -> s"$teamInviteToken",
      "TeamInviteToken.redacted"         -> teamInviteToken.redacted,
      "Option[TeamInviteToken]"          -> Option(teamInviteToken).toString,
      "TeamInvite"                       -> teamInvite.toString,
    ) ++ errorsAround(token).map((name, error) => s"CodebergError.$name.describe" -> error.describe)

  property("no rendering path this library has can emit the secret it was given".tag(Property)):
    forAll(secrets) { secret =>
      val leaked = renderings(secret).filter((_, rendered) => rendered.contains(secret))
      Prop
        .propBoolean(leaked.isEmpty)
        .label(s"the secret escaped through: ${leaked.map((name, _) => name).mkString(", ")}")
    }

  property("a credential renders as the mask and nothing else".tag(Property)):
    forAll(secrets) { secret =>
      (tokenOf(secret).toString ?= ApiToken.Redacted) &&
      (s"${tokenOf(secret)}" ?= ApiToken.Redacted) &&
      (passwordOf(secret).toString ?= Password.Redacted) &&
      (s"${passwordOf(secret)}" ?= Password.Redacted) &&
      (secretValueOf(secret).toString ?= SecretValue.Redacted) &&
      (s"${secretValueOf(secret)}" ?= SecretValue.Redacted) &&
      (runnerTokenOf(secret).toString ?= RunnerRegistrationToken.Redacted) &&
      (s"${runnerTokenOf(secret)}" ?= RunnerRegistrationToken.Redacted) &&
      (remoteCredentialOf(secret).toString ?= RemoteCredential.Redacted) &&
      (s"${remoteCredentialOf(secret)}" ?= RemoteCredential.Redacted) &&
      (hookSecretOf(secret).toString ?= HookSecret.Redacted) &&
      (s"${hookSecretOf(secret)}" ?= HookSecret.Redacted) &&
      (clientSecretOf(secret).toString ?= ClientSecret.Redacted) &&
      (s"${clientSecretOf(secret)}" ?= ClientSecret.Redacted) &&
      (teamInviteTokenOf(secret).toString ?= TeamInviteToken.Redacted) &&
      (s"${teamInviteTokenOf(secret)}" ?= TeamInviteToken.Redacted)
    }

  property("reveal is the only way to see the material".tag(Property)):
    forAll(secrets) { secret =>
      (tokenOf(secret).reveal ?= secret) &&
      (passwordOf(secret).reveal ?= secret) &&
      (secretValueOf(secret).reveal ?= secret) &&
      (runnerTokenOf(secret).reveal ?= secret) &&
      (remoteCredentialOf(secret).reveal ?= secret) &&
      (hookSecretOf(secret).reveal ?= secret) &&
      (clientSecretOf(secret).reveal ?= secret) &&
      (teamInviteTokenOf(secret).reveal ?= secret)
    }

  property("a token is accepted exactly when trimming leaves non-blank Latin-1 text free of control characters".tag(
    Property
  )):
    forAll(headerHostileText) { raw =>
      val trimmed  = raw.trim
      // A hard control is rejected on the raw value, so one that the trim would delete still counts.
      val accepted =
        !TrimmedText.hasHardControl(raw) &&
        !trimmed.isBlank &&
        !trimmed.exists(_.isControl) &&
        !trimmed.exists(_ > 0xFF)
      (ApiToken.from(raw).isRight ?= accepted).label(s"from '$raw'")
    }

  property("an accepted token reveals exactly the trimmed input".tag(Property)):
    forAll(headerHostileText) { raw =>
      ApiToken.from(raw) match
        case Left(_)      => Prop.passed
        case Right(token) => (token.reveal ?= raw.trim).label(s"from '$raw'")
    }

  property("a password is accepted exactly when it is non-empty and free of control characters".tag(Property)):
    forAll(PropertyBase.hostileText) { raw =>
      (Password.from(raw).isRight ?= (raw.nonEmpty && !raw.exists(_.isControl))).label(s"from '$raw'")
    }

  property("a basic username is accepted exactly when every username rule holds".tag(Property)):
    val password = passwordOf("basic-username-property-secret")
    forAll(PropertyBase.hostileText) { raw =>
      val trimmed  = raw.trim
      val accepted = !TrimmedText.hasHardControl(raw) &&
        trimmed.nonEmpty &&
        !trimmed.contains(':') &&
        !trimmed.exists(_.isControl)
      val result   = Auth.basic(raw, password)
      val shape    = result match
        case Left(_)      => Prop.passed
        case Right(basic) => basic ?= Auth.Basic(trimmed, password)
      ((result.isRight ?= accepted) && shape).label(s"from '$raw'")
    }

  property("a password keeps the surrounding whitespace a token would have trimmed".tag(Property)):
    forAll(secrets, Gen.choose(0, 4), Gen.choose(0, 4)) { (secret, before, after) =>
      val padded = s"${" ".repeat(before)}$secret${" ".repeat(after)}"
      (Password.from(padded).map(_.reveal) ?= Right(padded)) &&
      (ApiToken.from(padded).map(_.reveal) ?= Right(secret))
    }

  property("permissive secrets accept any non-empty input verbatim including controls and whitespace".tag(Property)):
    forAll(PropertyBase.hostileText) { raw =>
      val sv = SecretValue.from(raw)
      val rc = RemoteCredential.from(raw)
      val hs = HookSecret.from(raw)
      (sv.isRight ?= raw.nonEmpty) &&
      (rc.isRight ?= raw.nonEmpty) &&
      (hs.isRight ?= raw.nonEmpty) &&
      sv.fold(_ => Prop.passed, _.reveal ?= raw) &&
      rc.fold(_ => Prop.passed, _.reveal ?= raw) &&
      hs.fold(_ => Prop.passed, _.reveal ?= raw)
    }

  property(
    "runner registration token is accepted exactly when trimming leaves something free of control characters".tag(
      Property
    )
  ):
    forAll(PropertyBase.hostileText) { raw =>
      val trimmed  = raw.trim
      val accepted = !TrimmedText.hasHardControl(raw) && trimmed.nonEmpty && !trimmed.exists(_.isControl)
      val parsed   = RunnerRegistrationToken.from(raw)
      (parsed.isRight ?= accepted).label(s"from '$raw'") &&
      parsed.fold(_ => Prop.passed, _.reveal ?= trimmed)
    }

  property("client secret accepts trimmed non-blank input without edge hard controls".tag(Property)):
    forAll(PropertyBase.hostileText) { raw =>
      val trimmed  = raw.trim
      val accepted = !hasEdgeHardControl(raw) && trimmed.nonEmpty
      val parsed   = ClientSecret.from(raw)
      (parsed.isRight ?= accepted).label(s"from '$raw'") &&
      parsed.fold(_ => Prop.passed, _.reveal ?= trimmed)
    }

  property(
    "team invite token is accepted exactly when trimming leaves something free of control characters".tag(Property)
  ):
    forAll(PropertyBase.hostileText) { raw =>
      val trimmed  = raw.trim
      val accepted = !TrimmedText.hasHardControl(raw) && trimmed.nonEmpty && !trimmed.exists(_.isControl)
      val parsed   = TeamInviteToken.from(raw)
      (parsed.isRight ?= accepted).label(s"from '$raw'") &&
      parsed.fold(_ => Prop.passed, _.reveal ?= trimmed)
    }

  property("a rejected secret is never echoed in the message that rejected it".tag(Property)):
    forAll(secrets, PropertyBase.hardControl) { (secret, control) =>
      val hostile  = s"$control$secret"
      val messages = Vector(
        ApiToken.from(hostile).swap.toOption.map("apiToken" -> _),
        Password.from(hostile).swap.toOption.map("password" -> _),
        RunnerRegistrationToken.from(hostile).swap.toOption.map("runnerRegistrationToken" -> _),
        ClientSecret.from(hostile).swap.toOption.map("clientSecret" -> _),
        TeamInviteToken.from(hostile).swap.toOption.map("teamInviteToken" -> _),
      ).flatten
      (messages.size ?= 5).label("a leading hard control must be rejected by all five trimmed/control-checked types") &&
      Prop
        .propBoolean(messages.forall((_, error) => !error.message.contains(secret)))
        .label(s"messages were: ${messages.map((_, error) => error.message).mkString("; ")}")
    }

  property("credentials compare on their material and never across different credential types".tag(Property)):
    forAll(secrets, secrets, Gen.oneOf(true, false)) { (first, other, same) =>
      val second            = if same then first else other
      val firsts            = Vector[Any](
        tokenOf(first),
        passwordOf(first),
        secretValueOf(first),
        runnerTokenOf(first),
        remoteCredentialOf(first),
        hookSecretOf(first),
        clientSecretOf(first),
        teamInviteTokenOf(first),
      )
      val seconds           = Vector[Any](
        tokenOf(second),
        passwordOf(second),
        secretValueOf(second),
        runnerTokenOf(second),
        remoteCredentialOf(second),
        hookSecretOf(second),
        clientSecretOf(second),
        teamInviteTokenOf(second),
      )
      val sameTypeMatches   = firsts.zip(seconds).forall((a, b) => a.equals(b) == first.equals(second))
      val crossTypeDistinct =
        firsts.zipWithIndex.forall((a, i) => seconds.zipWithIndex.forall((b, j) => (i == j) || !a.equals(b)))
      val hashConsistent    =
        if first.equals(second) then firsts.zip(seconds).forall((a, b) => a.hashCode() == b.hashCode())
        else true

      Prop.propBoolean(sameTypeMatches).label("same-type equality did not match material equality") &&
      Prop.propBoolean(crossTypeDistinct).label("two distinct credential types compared equal") &&
      Prop.propBoolean(hashConsistent).label("equal credentials had different hashCodes")
    }
