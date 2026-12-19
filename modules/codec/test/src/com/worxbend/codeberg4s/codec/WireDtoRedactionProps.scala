package com.worxbend.codeberg4s.codec

import com.worxbend.codeberg4s.core.DecodeFailure
import com.worxbend.codeberg4s.organizations.wire.TeamInviteDto
import com.worxbend.codeberg4s.repositories.actions.wire.RegisteredRunnerDto
import com.worxbend.codeberg4s.repositories.admin.wire.PushMirrorDto
import com.worxbend.codeberg4s.repositories.hooks.wire.WebhookDto
import com.worxbend.codeberg4s.repositories.wire.{ContentEntryDto, RepositoryDto}
import com.worxbend.codeberg4s.users.account.wire.OAuth2ApplicationDto
import com.worxbend.codeberg4s.users.social.wire.AccessTokenDto

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.AnyOperators
import org.scalacheck.Prop.forAllNoShrink

import scala.util.hashing.MurmurHash3

/** Redaction and secret-hashing properties across all eight credential- or URL-redacting wire DTOs:
  *
  *   - Credential-bearing DTOs (`TeamInviteDto`, `RegisteredRunnerDto`, `OAuth2ApplicationDto`, `AccessTokenDto`):
  *     never leak secrets in `toString`, never echo rejected credentials in `DecodeFailure.message`, and compute a
  *     consistent `SecretHash`-backed `hashCode()` distinct from `MurmurHash3.caseClassHash`.
  *   - URL/config-redacting DTOs (`PushMirrorDto`, `WebhookDto`, `RepositoryDto`, `ContentEntryDto`): never leak
  *     embedded URL or webhook-config credentials in `toString` or in `DecodeFailure.message`.
  */
final class WireDtoRedactionProps extends PropertyBase:

  private val secretAlphabet: Vector[Char] = (('a' to 'z') ++ ('A' to 'Z') ++ ('0' to '9') ++ Seq('-', '_')).toVector

  /** Distinctive secret token that cannot accidentally appear in DTO class names, masks, or static error text. */
  private val secretGen: Gen[String] =
    for
      length <- Gen.choose(12, 32)
      chars  <- Gen.listOfN(length, Gen.oneOf(secretAlphabet))
    yield s"tok_${chars.mkString}"

  private val controlCharGen: Gen[Char] =
    Gen.oneOf('\u0000', '\u0001', '\n', '\r', '\t', '\u001B', '\u007F')

  private val hardControlCharGen: Gen[Char] =
    Gen.oneOf('\u0000', '\u0001', '\u001B', '\u001F')

  private val credentialUrlGen: Gen[(String, String)] =
    for
      secret <- secretGen
      scheme <- Gen.oneOf(
                  s"https://user:$secret@codeberg.org/owner/repo.git",
                  s"http://bot:$secret@example.org/owner/repo.git",
                  s"//user:$secret@codeberg.org/owner/repo.git",
                  s"ssh://git:$secret@codeberg.org/owner/repo.git",
                  s"git+ssh://git:$secret@codeberg.org/owner/repo.git",
                  s"git:$secret@codeberg.org:owner/repo.git",
                )
    yield (secret, scheme)

  private val webhookCredentialUrlGen: Gen[(String, String)] =
    for
      secret <- secretGen
      url    <- Gen.oneOf(
                  s"https://bot:$secret@hooks.example.org/deliver",
                  s"http://user:$secret@hooks.example.org/deliver",
                  s"//user:$secret@hooks.example.org/deliver",
                )
    yield (secret, url)

  private def doesNotContain(text: String, secret: String, label: String): Prop =
    Prop.propBoolean(!text.contains(secret)).label(s"$label leaked secret '$secret' in: $text")

  private def failureDoesNotEcho(result: Either[DecodeFailure, ?], secret: String, label: String): Prop =
    result match
      case Left(failure) => doesNotContain(failure.message, secret, label)
      case Right(other)  => Prop.falsified.label(s"$label expected failure, got $other")

  private def secretHashProperties(
      withSecretA: Product,
      withSecretB: Product,
      withoutSecretA: Product,
      withoutSecretB: Product,
      label: String
  ): Prop = (withSecretA.hashCode() ?= withSecretB.hashCode()).label(
    s"$label equal DTOs with secret must hash identically"
  ) &&
    (withoutSecretA.hashCode() ?= withoutSecretB.hashCode()).label(
      s"$label equal DTOs without secret must hash identically"
    ) &&
    Prop
      .propBoolean(withSecretA.hashCode() < MurmurHash3.caseClassHash(withSecretA) ||
        withSecretA.hashCode() > MurmurHash3.caseClassHash(withSecretA))
      .label(s"$label hashCode must differ from MurmurHash3.caseClassHash")

  property("TeamInviteDto never leaks token in toString/DecodeFailure and uses SecretHash hashCode".tag(Property)):
    forAllNoShrink(secretGen, controlCharGen) { (secret, ctrl) =>
      val leftHalf  = secret.take(8)
      val rightHalf = secret.drop(8)
      val badSecret = s"$leftHalf$ctrl$rightHalf"
      val directA   = TeamInviteDto(Some(7L), None, None, None, None, None, Some(secret), None, None, None)
      val directB   = TeamInviteDto(Some(7L), None, None, None, None, None, Some(secret), None, None, None)
      val emptyA    = TeamInviteDto(Some(7L), None, None, None, None, None, None, None, None, None)
      val emptyB    = TeamInviteDto(Some(7L), None, None, None, None, None, None, None, None, None)
      val decoded   = Json.decode[TeamInviteDto](Json.render(JsonValue.Obj(
        "id"    -> JsonValue.Int64(7L),
        "token" -> JsonValue.Str(secret)
      )))
      val rejected  = directA.copy(token = Some(badSecret)).toDomain

      doesNotContain(directA.toString, secret, "TeamInviteDto.toString") &&
      decoded.fold(
        f   => Prop.falsified.label(f.message),
        dto => doesNotContain(dto.toString, secret, "decoded TeamInviteDto.toString")
      ) &&
      failureDoesNotEcho(rejected, leftHalf, "TeamInviteDto.toDomain rejected token (left)") &&
      failureDoesNotEcho(rejected, rightHalf, "TeamInviteDto.toDomain rejected token (right)") &&
      secretHashProperties(directA, directB, emptyA, emptyB, "TeamInviteDto")
    }

  property("RegisteredRunnerDto never leaks token in toString/DecodeFailure and uses SecretHash hashCode".tag(Property)):
    forAllNoShrink(secretGen, controlCharGen) { (secret, ctrl) =>
      val leftHalf  = secret.take(8)
      val rightHalf = secret.drop(8)
      val badSecret = s"$leftHalf$ctrl$rightHalf"
      val directA   = RegisteredRunnerDto(Some(1L), Some("uuid-1"), Some(secret))
      val directB   = RegisteredRunnerDto(Some(1L), Some("uuid-1"), Some(secret))
      val emptyA    = RegisteredRunnerDto(Some(1L), Some("uuid-1"), None)
      val emptyB    = RegisteredRunnerDto(Some(1L), Some("uuid-1"), None)
      val decoded   = Json.decode[RegisteredRunnerDto](Json.render(JsonValue.Obj(
        "id"    -> JsonValue.Int64(1L),
        "token" -> JsonValue.Str(secret)
      )))
      val rejected  = directA.copy(token = Some(badSecret)).toDomain

      doesNotContain(directA.toString, secret, "RegisteredRunnerDto.toString") &&
      decoded.fold(
        f   => Prop.falsified.label(f.message),
        dto => doesNotContain(dto.toString, secret, "decoded RegisteredRunnerDto.toString")
      ) &&
      failureDoesNotEcho(rejected, leftHalf, "RegisteredRunnerDto.toDomain rejected token (left)") &&
      failureDoesNotEcho(rejected, rightHalf, "RegisteredRunnerDto.toDomain rejected token (right)") &&
      secretHashProperties(directA, directB, emptyA, emptyB, "RegisteredRunnerDto")
    }

  property(
    "OAuth2ApplicationDto never leaks clientSecret in toString/DecodeFailure and uses SecretHash hashCode".tag(Property)
  ):
    forAllNoShrink(secretGen, hardControlCharGen) { (secret, ctrl) =>
      val badSecret = s"$ctrl$secret"
      val directA   =
        OAuth2ApplicationDto(Some(7L), Some("app"), Some("cid"), Some(secret), Vector.empty, Some(true), None)
      val directB   =
        OAuth2ApplicationDto(Some(7L), Some("app"), Some("cid"), Some(secret), Vector.empty, Some(true), None)
      val emptyA    = OAuth2ApplicationDto(Some(7L), Some("app"), Some("cid"), None, Vector.empty, Some(true), None)
      val emptyB    = OAuth2ApplicationDto(Some(7L), Some("app"), Some("cid"), None, Vector.empty, Some(true), None)
      val decoded   = Json.decode[OAuth2ApplicationDto](Json.render(JsonValue.Obj(
        "id"            -> JsonValue.Int64(7L),
        "client_secret" -> JsonValue.Str(secret)
      )))
      val rejected  = directA.copy(id = Some(0L), clientSecret = Some(badSecret)).toDomain
      val dropped   = directA.copy(clientSecret = Some(badSecret)).toDomain

      doesNotContain(directA.toString, secret, "OAuth2ApplicationDto.toString") &&
      decoded.fold(
        f   => Prop.falsified.label(f.message),
        dto => doesNotContain(dto.toString, secret, "decoded OAuth2ApplicationDto.toString")
      ) &&
      failureDoesNotEcho(rejected, secret, "OAuth2ApplicationDto.toDomain failure") &&
      dropped.fold(
        f   => Prop.falsified.label(f.message),
        app => Prop.propBoolean(app.clientSecret.isEmpty).label("rejected client_secret must fold to None")
      ) &&
      secretHashProperties(directA, directB, emptyA, emptyB, "OAuth2ApplicationDto")
    }

  property("AccessTokenDto never leaks sha1 in toString/DecodeFailure and uses SecretHash hashCode".tag(Property)):
    forAllNoShrink(secretGen, controlCharGen) { (secret, ctrl) =>
      val leftHalf  = secret.take(8)
      val rightHalf = secret.drop(8)
      val badSecret = s"$leftHalf$ctrl$rightHalf"
      val directA   =
        AccessTokenDto(Some(42L), Some("ci"), Vector.empty, Some(secret), Some("12345678"), Vector.empty, None)
      val directB   =
        AccessTokenDto(Some(42L), Some("ci"), Vector.empty, Some(secret), Some("12345678"), Vector.empty, None)
      val emptyA    = AccessTokenDto(Some(42L), Some("ci"), Vector.empty, None, Some("12345678"), Vector.empty, None)
      val emptyB    = AccessTokenDto(Some(42L), Some("ci"), Vector.empty, None, Some("12345678"), Vector.empty, None)
      val decoded   = Json.decode[AccessTokenDto](Json.render(JsonValue.Obj(
        "id"   -> JsonValue.Int64(42L),
        "sha1" -> JsonValue.Str(secret)
      )))
      val rejected  = directA.copy(sha1 = Some(badSecret)).toCreated

      doesNotContain(directA.toString, secret, "AccessTokenDto.toString") &&
      decoded.fold(
        f   => Prop.falsified.label(f.message),
        dto => doesNotContain(dto.toString, secret, "decoded AccessTokenDto.toString")
      ) &&
      failureDoesNotEcho(rejected, leftHalf, "AccessTokenDto.toCreated rejected sha1 (left)") &&
      failureDoesNotEcho(rejected, rightHalf, "AccessTokenDto.toCreated rejected sha1 (right)") &&
      secretHashProperties(directA, directB, emptyA, emptyB, "AccessTokenDto")
    }

  property("PushMirrorDto never leaks credential-bearing remoteAddress in toString or DecodeFailure".tag(Property)):
    forAllNoShrink(credentialUrlGen) { (secret, credUrl) =>
      val direct   = PushMirrorDto(None, Some(credUrl), None, None, None, None, None, None, None, None)
      val decoded  = Json.decode[PushMirrorDto](Json.render(JsonValue.Obj("remote_address" -> JsonValue.Str(credUrl))))
      val rejected = direct.toDomain

      doesNotContain(direct.toString, secret, "PushMirrorDto.toString") &&
      decoded.fold(
        f   => Prop.falsified.label(f.message),
        dto =>
          doesNotContain(dto.toString, secret, "decoded PushMirrorDto.toString") &&
          Prop.propBoolean(dto.remoteAddress.isEmpty).label("decoded PushMirrorDto must drop credential-bearing remoteAddress"),
      ) &&
      failureDoesNotEcho(rejected, secret, "PushMirrorDto.toDomain failure")
    }

  property(
    "WebhookDto never leaks secret config entries or credential-bearing URLs in toString or DecodeFailure".tag(Property)
  ):
    forAllNoShrink(webhookCredentialUrlGen) { (secret, credUrl) =>
      val hostileConfig = Map(
        "secret"               -> secret,
        "authorization_header" -> s"Bearer $secret",
        "url"                  -> credUrl,
        "content_type"         -> "json",
      )
      val direct        = WebhookDto(
        Some(0L),
        Some("forgejo"),
        hostileConfig,
        Some("json"),
        Vector.empty,
        Some(credUrl),
        None,
        Some(true),
        None,
        None
      )
      val jsonBody      = Json.render(
        JsonValue.Obj(
          "id"     -> JsonValue.Int64(0L),
          "url"    -> JsonValue.Str(credUrl),
          "config" -> JsonValue.Obj(
            "secret"               -> JsonValue.Str(secret),
            "authorization_header" -> JsonValue.Str(s"Bearer $secret"),
            "url"                  -> JsonValue.Str(credUrl),
          ),
        )
      )
      val decoded       = Json.decode[WebhookDto](jsonBody)
      val rejected      = direct.toDomain

      doesNotContain(direct.toString, secret, "WebhookDto.toString") &&
      decoded.fold(
        f   => Prop.falsified.label(f.message),
        dto =>
          doesNotContain(dto.toString, secret, "decoded WebhookDto.toString") &&
          doesNotContain(dto.config.toString, secret, "decoded WebhookDto.config") &&
          Prop.propBoolean(dto.url.isEmpty).label("decoded WebhookDto must drop credential-bearing url"),
      ) &&
      failureDoesNotEcho(rejected, secret, "WebhookDto.toDomain failure")
    }

  property(
    "RepositoryDto never leaks credential-bearing repository or wiki URLs in toString or DecodeFailure".tag(Property)
  ):
    forAllNoShrink(credentialUrlGen) { (secret, credUrl) =>
      val jsonBody = Json.render(
        JsonValue.Obj(
          "id"             -> JsonValue.Int64(0L),
          "ssh_url"        -> JsonValue.Str(credUrl),
          "clone_url"      -> JsonValue.Str(credUrl),
          "original_url"   -> JsonValue.Str(credUrl),
          "wiki_ssh_url"   -> JsonValue.Str(credUrl),
          "wiki_clone_url" -> JsonValue.Str(credUrl),
        )
      )
      val decoded  = Json.decode[RepositoryDto](jsonBody)

      decoded.fold(
        f   => Prop.falsified.label(f.message),
        dto =>
          doesNotContain(dto.toString, secret, "RepositoryDto.toString") &&
          failureDoesNotEcho(dto.toDomain, secret, "RepositoryDto.toDomain failure"),
      )
    }

  property("ContentEntryDto never leaks credential-bearing submoduleGitUrl in toString or DecodeFailure".tag(Property)):
    forAllNoShrink(credentialUrlGen) { (secret, credUrl) =>
      val direct = ContentEntryDto(
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        None,
        Some(credUrl),
        None,
        None,
        None,
        None
      )
      val decoded = Json.decode[ContentEntryDto](Json.render(JsonValue.Obj("submodule_git_url" -> JsonValue.Str(credUrl))))
      val rejected = direct.toDomain

      doesNotContain(direct.toString, secret, "ContentEntryDto.toString") &&
      decoded.fold(
        f   => Prop.falsified.label(f.message),
        dto =>
          doesNotContain(dto.toString, secret, "decoded ContentEntryDto.toString") &&
          failureDoesNotEcho(dto.toDomain, secret, "decoded ContentEntryDto.toDomain failure"),
      ) &&
      failureDoesNotEcho(rejected, secret, "ContentEntryDto.toDomain failure")
    }
