package com.worxbend.codeberg4s.users.social

import com.worxbend.codeberg4s.Owner
import com.worxbend.codeberg4s.RepoName
import com.worxbend.codeberg4s.ValidationError
import com.worxbend.codeberg4s.auth.ApiToken
import com.worxbend.codeberg4s.repositories.RepoSlug

import munit.FunSuite

import java.time.Instant
import java.time.LocalDate

/** The identifiers, commands and vocabulary of the user social graph, keys and tokens.
  *
  * Nothing here touches a network or a codec. The subject is what a value of each type is allowed to be — which is
  * where this group's safety actually lives, since every path segment it interpolates and every scope it sends is one
  * of these.
  */
final class SocialDomainSuite extends FunSuite:

  // --- identifiers ----------------------------------------------------------

  test("every numeric identifier in this group rejects zero and anything below it"):
    assert(SshKeyId.from(0L).isLeft, "an SSH key id of 0 was accepted")
    assert(GpgKeyId.from(0L).isLeft, "a GPG key id of 0 was accepted")
    assertEquals(rejection(AccessTokenId.from(-1L)), Some(("accessTokenId", "must be at least 1")))
    assert(BlockId.from(0L).isLeft, "a block id of 0 was accepted")

  test("a positive identifier survives as the number a path segment is rendered from"):
    assertEquals(orFail(SshKeyId.from(12L)).value, 12L)
    assertEquals(orFail(GpgKeyId.from(7L)).value, 7L)
    assertEquals(orFail(AccessTokenId.from(3L)).value, 3L)
    assertEquals(orFail(BlockId.from(99L)).value, 99L)

  test("a rejected identifier names the concept, not the endpoint"):
    assertEquals(fieldOf(SshKeyId.from(0L)), "sshKeyId")
    assertEquals(fieldOf(GpgKeyId.from(0L)), "gpgKeyId")
    assertEquals(fieldOf(AccessTokenId.from(0L)), "accessTokenId")
    assertEquals(fieldOf(BlockId.from(0L)), "blockId")

  // --- OpenPGP key ids ------------------------------------------------------

  test("an OpenPGP key id is trimmed, because it is pasted out of gpg output"):
    assertEquals(orFail(OpenPgpKeyId.from("  3AA5C34371567BD2  ")).value, "3AA5C34371567BD2")

  test("an OpenPGP key id refuses what cannot travel, and nothing else"):
    assertEquals(rejection(OpenPgpKeyId.from("   ")), Some(("openPgpKeyId", "must not be blank")))
    assertEquals(
      rejection(OpenPgpKeyId.from("ABC\nDEF")),
      Some(("openPgpKeyId", "must not contain a control character")),
    )
    assert(OpenPgpKeyId.from("not-hexadecimal-at-all").isRight, "a non-hex spelling was rejected by the client")

  // --- the GPG verification handshake ---------------------------------------

  test("a verification token is trimmed, because the endpoint answers text/plain"):
    assertEquals(orFail(GpgKeyToken.from("d3adb33f\n")).value, "d3adb33f")

  test("a blank verification token is rejected — a blank challenge cannot be signed"):
    assert(GpgKeyToken.from("  ").isLeft, "a blank token was accepted")
    assertEquals(fieldOf(GpgKeyToken.from("")), "gpgKeyToken")

  test("a verification token with an edge control character is rejected, not trimmed into a different challenge"):
    assertEquals(fieldOf(GpgKeyToken.from("\u0001d3adb33f")), "gpgKeyToken")
    assertEquals(fieldOf(GpgKeyToken.from("d3adb33f\u0000")), "gpgKeyToken")

  test("a verification request can only be built from a token, which is what puts the handshake in order"):
    val token   = orFail(GpgKeyToken.from("d3adb33f"))
    val keyId   = orFail(OpenPgpKeyId.from("3AA5C34371567BD2"))
    val claim   = token.signedWith(keyId, orFail(ArmoredSignature.from(SocialDomainSuite.Signature)))
    val rebuilt = VerifyGpgKey(keyId, orFail(ArmoredSignature.from(SocialDomainSuite.Signature)))

    assertEquals(claim.keyId.value, "3AA5C34371567BD2")
    assertEquals(claim.armoredSignature.value, SocialDomainSuite.Signature)
    assertEquals(claim, rebuilt)

  test("an armored signature keeps its newlines, because they are part of what is verified"):
    assertEquals(orFail(ArmoredSignature.from(SocialDomainSuite.Signature)).value, SocialDomainSuite.Signature)
    assert(ArmoredSignature.from("").isLeft, "an empty signature was accepted")
    assert(ArmoredSignature.from(" \n ").isRight, "whitespace-only armor was rejected, but only empty is invalid")

  // --- key creation commands ------------------------------------------------

  test("an SSH key request trims both halves and refuses a blank one"):
    val command = orFail(CreateSshKey.of("  laptop  ", s"  ${SocialDomainSuite.KeyMaterial}  "))

    assertEquals(command.title, "laptop")
    assertEquals(command.key, SocialDomainSuite.KeyMaterial)
    assertEquals(command.isReadOnly, false)
    assertEquals(fieldOf(CreateSshKey.of("  ", SocialDomainSuite.KeyMaterial)), "title")
    assertEquals(fieldOf(CreateSshKey.of("laptop", "")), "key")

  test("an SSH key request rejects a control character instead of trimming it away, title first"):
    assertEquals(fieldOf(CreateSshKey.of("\u0001laptop", SocialDomainSuite.KeyMaterial)), "title")
    assertEquals(fieldOf(CreateSshKey.of("laptop", s"${SocialDomainSuite.KeyMaterial}\u0000")), "key")
    assertEquals(fieldOf(CreateSshKey.of("\u0001laptop", s"${SocialDomainSuite.KeyMaterial}\u0000")), "title")
    assertEquals(orFail(CreateSshKey.of("laptop\n", SocialDomainSuite.KeyMaterial)).title, "laptop")

  test("an SSH key request states its push permission both ways"):
    val command = orFail(CreateSshKey.of("laptop", SocialDomainSuite.KeyMaterial))

    assertEquals(command.readOnly.isReadOnly, true)
    assertEquals(command.readOnly.readWrite.isReadOnly, false)

  test("a GPG key request is not trimmed, because armor is line-structured"):
    val command = orFail(CreateGpgKey.of(SocialDomainSuite.ArmoredKey))

    assertEquals(command.armoredPublicKey, SocialDomainSuite.ArmoredKey)
    assertEquals(command.armoredSignature, None)
    assertEquals(fieldOf(CreateGpgKey.of("")), "armoredPublicKey")

  test("a GPG key request can carry the proof of possession in the same call"):
    val signature = orFail(ArmoredSignature.from(SocialDomainSuite.Signature))
    val command   = orFail(CreateGpgKey.of(SocialDomainSuite.ArmoredKey)).provingPossession(signature)

    assertEquals(command.armoredSignature.map(_.value), Some(SocialDomainSuite.Signature))

  // --- token names and references -------------------------------------------

  test("a token name is a path segment, so a slash is refused before a request exists"):
    assertEquals(orFail(AccessTokenName.from("  ci  ")).value, "ci")
    assertEquals(fieldOf(AccessTokenName.from("../admin")), "accessTokenName")
    assertEquals(rejection(AccessTokenName.from("ci/deploy")), Some(("accessTokenName", "must not contain a slash")))
    assertEquals(
      rejection(AccessTokenName.from("ci\tdeploy")),
      Some(("accessTokenName", "must not contain a control character")),
    )
    assertEquals(rejection(AccessTokenName.from(" ")), Some(("accessTokenName", "must not be blank")))

  test("a bare dot segment is refused, since no slash rule would ever see it"):
    assertEquals(rejection(AccessTokenName.from(".")), Some(("accessTokenName", "must not be '.' or '..'")))
    assertEquals(rejection(AccessTokenName.from("..")), Some(("accessTokenName", "must not be '.' or '..'")))
    assertEquals(fieldOf(AccessTokenName.from("..")), "accessTokenName")
    assertEquals(orFail(AccessTokenName.from(".ci")).value, ".ci")

  test("a token reference renders whichever spelling it carries"):
    val byId   = AccessTokenRef.ById(orFail(AccessTokenId.from(42L)))
    val byName = AccessTokenRef.ByName(orFail(AccessTokenName.from("ci")))

    assertEquals(byId.pathSegment, "42")
    assertEquals(byName.pathSegment, "ci")

  // --- scopes ---------------------------------------------------------------

  test("every scope this release models round-trips through its wire spelling"):
    val modelled = TokenScope.All +: TokenCategory.values.toVector.flatMap(category =>
      Vector(TokenScope.Read(category), TokenScope.Write(category))
    )

    modelled.foreach(scope => assertEquals(TokenScope.parse(scope.wireValue), scope))

  test("the eight categories are exactly the ones the spec's example names"):
    assertEquals(
      TokenCategory.values.toVector.map(_.wireValue),
      Vector("activitypub", "issue", "misc", "notification", "organization", "package", "repository", "user"),
    )

  test("a scope this release does not model is carried verbatim rather than dropped"):
    assertEquals(TokenScope.parse("read:admin"), TokenScope.Other("read:admin"))
    assertEquals(TokenScope.parse("sudo"), TokenScope.Other("sudo"))
    assertEquals(TokenScope.parse("  write:everything  "), TokenScope.Other("write:everything"))
    assertEquals(TokenScope.Other("read:admin").wireValue, "read:admin")

  test("scope parsing tolerates casing, which nothing but the spec's example pins"):
    assertEquals(TokenScope.parse("ALL"), TokenScope.All)
    assertEquals(TokenScope.parse("Read:Repository"), TokenScope.Read(TokenCategory.Repository))
    assertEquals(TokenScope.parse("READ:Repository"), TokenScope.Read(TokenCategory.Repository))

  test("a known category behind inner whitespace or a control character is carried verbatim, not normalized"):
    assertEquals(TokenScope.parse("read: repository"), TokenScope.Other("read: repository"))
    assertEquals(TokenScope.parse("write:\u0001user"), TokenScope.Other("write:\u0001user"))
    assertEquals(TokenScope.parse("  Read:Admin  "), TokenScope.Other("Read:Admin"))

  test("a category parses from its own wire spelling, trimmed and case-insensitively"):
    TokenCategory.values.foreach(category => assertEquals(TokenCategory.parse(category.wireValue), Some(category)))
    assertEquals(TokenCategory.parse("  Repository "), Some(TokenCategory.Repository))
    assertEquals(TokenCategory.parse("repositories"), None)

  test("a non-ASCII lookalike of a known category is carried verbatim, not folded onto it"):
    assertEquals(TokenScope.parse("read:pac\u212Aage"), TokenScope.Other("read:pac\u212Aage"))
    assertEquals(TokenCategory.parse("pac\u212Aage"), None)

  test("prefix and superset category names do not false-match known categories"):
    assertEquals(TokenScope.parse("read:repository_extra"), TokenScope.Other("read:repository_extra"))
    assertEquals(TokenScope.parse("write:use"), TokenScope.Other("write:use"))
    assertEquals(TokenScope.parse("  WRITE:ActivityPub "), TokenScope.Write(TokenCategory.ActivityPub))
    assertEquals(TokenScope.parse("READ:MISC"), TokenScope.Read(TokenCategory.Misc))
    assertEquals(TokenCategory.fromWire("user"), Some(TokenCategory.User))
    assertEquals(TokenCategory.fromWire("users"), None)
    assertEquals(TokenCategory.fromWire("use"), None)

  // --- token creation -------------------------------------------------------

  test("a token request grants nothing and is confined to nothing until it is told otherwise"):
    val command = orFail(CreateAccessToken.named("ci"))

    assertEquals(command.name.value, "ci")
    assertEquals(command.scopes, Vector.empty[TokenScope])
    assertEquals(command.repositories, Vector.empty[RepoSlug])

  test("granting the same scope twice sends it once, and the order the caller wrote is kept"):
    val granted = orFail(CreateAccessToken.named("ci"))
      .granting(TokenScope.Read(TokenCategory.Repository), TokenScope.Write(TokenCategory.Issue))
      .granting(TokenScope.Read(TokenCategory.Repository))

    assertEquals(
      granted.scopes,
      Vector(TokenScope.Read(TokenCategory.Repository), TokenScope.Write(TokenCategory.Issue)),
    )

  test("confining to the same repository twice sends it once"):
    val confined = orFail(CreateAccessToken.named("ci")).limitedTo(slug, slug)

    assertEquals(confined.repositories, Vector(slug))

  test("a scope already granted under another spelling of the same wire string is sent once, first form kept"):
    val read = TokenScope.Read(TokenCategory.Repository)
    val ci   = orFail(CreateAccessToken.named("ci"))

    assertEquals(ci.granting(read).granting(TokenScope.Other("read:repository")).scopes, Vector(read))
    assertEquals(ci.granting(TokenScope.All, TokenScope.Other("all")).scopes, Vector(TokenScope.All))

  test("confinement accumulates across calls and survives granting, so a token never widens back to unconfined"):
    val read    = TokenScope.Read(TokenCategory.Repository)
    val request = orFail(CreateAccessToken.named("ci")).limitedTo(slug).granting(read).limitedTo(otherSlug, slug)

    assertEquals(request.repositories, Vector(slug, otherSlug))
    assertEquals(request.scopes, Vector(read))

  test("granting and confining each leave the other field alone"):
    val read = TokenScope.Read(TokenCategory.Repository)
    val ci   = orFail(CreateAccessToken.named("ci"))

    assertEquals(ci.granting(read).limitedTo(slug).scopes, Vector(read))
    assertEquals(ci.limitedTo(slug).granting(read).repositories, Vector(slug))

  // --- the credential -------------------------------------------------------

  test("a created token never renders its material, whatever holds it"):
    val token   = orFail(ApiToken.from("gto_realcredential"))
    val created = CreatedAccessToken(token, details)

    assert(!created.toString.contains("gto_realcredential"), s"the token reached toString: $created")
    assert(!s"$created".contains("gto_realcredential"), "the token reached string interpolation")
    assertEquals(created.token.reveal, "gto_realcredential")

  test("the listing model has nowhere to put a credential at all"):
    assertEquals(
      details.productElementNames.toVector,
      Vector("id", "name", "scopes", "lastEight", "repositories", "createdAt"),
    )
    assertEquals(details.lastEight, Some("edential"))

  // --- filters --------------------------------------------------------------

  test("an activity-feed filter distinguishes 'only mine' from 'anyone' from 'unstated'"):
    assertEquals(ActivityFeedQuery.Empty.onlyPerformedBy, None)
    assertEquals(ActivityFeedQuery.Empty.performedByTheAccount.onlyPerformedBy, Some(true))
    assertEquals(ActivityFeedQuery.Empty.performedByAnyone.onlyPerformedBy, Some(false))
    assertEquals(ActivityFeedQuery.Empty.on(LocalDate.of(2026, 8, 1)).date, Some(LocalDate.of(2026, 8, 1)))

  test("a tracked-time window is open at both ends until it is narrowed"):
    val moment = Instant.parse("2026-08-01T00:00:00Z")

    assertEquals(TrackedTimeWindow.Empty.since, None)
    assertEquals(TrackedTimeWindow.Empty.updatedSince(moment).since, Some(moment))
    assertEquals(TrackedTimeWindow.Empty.updatedBefore(moment).before, Some(moment))

  test("on a populated activity-feed filter, each builder keeps the other field"):
    val day       = LocalDate.of(2026, 8, 1)
    val other     = LocalDate.of(2026, 8, 2)
    val populated = ActivityFeedQuery(onlyPerformedBy = Some(true), date = Some(day))

    assertEquals(populated.on(other), populated.copy(date = Some(other)))
    assertEquals(populated.performedByAnyone, populated.copy(onlyPerformedBy = Some(false)))
    assertEquals(populated.performedByAnyone.performedByTheAccount, populated)

  test("on a closed tracked-time window, each builder moves only its own end"):
    val since     = Instant.parse("2026-08-01T00:00:00Z")
    val before    = Instant.parse("2026-08-31T00:00:00Z")
    val moment    = Instant.parse("2026-08-15T00:00:00Z")
    val populated = TrackedTimeWindow(since = Some(since), before = Some(before))

    assertEquals(populated.updatedSince(moment), populated.copy(since = Some(moment)))
    assertEquals(populated.updatedBefore(moment), populated.copy(before = Some(moment)))

  test("a remote follow target is trimmed and refuses what cannot travel"):
    assertEquals(
      orFail(RemoteFollowTarget.from(" https://social.example/users/x ")).value,
      "https://social.example/users/x",
    )
    assertEquals(rejection(RemoteFollowTarget.from("")), Some(("remoteFollowTarget", "must not be blank")))
    assertEquals(
      rejection(RemoteFollowTarget.from("https://x\ny")),
      Some(("remoteFollowTarget", "must not contain a control character")),
    )

  // --- fixtures -------------------------------------------------------------

  private def slug: RepoSlug =
    RepoSlug(orFail(Owner.from("forgejo")), orFail(RepoName.from("forgejo")))

  private def otherSlug: RepoSlug =
    RepoSlug(orFail(Owner.from("worxbend")), orFail(RepoName.from("codeberg4s")))

  private def details: AccessToken =
    AccessToken(
      id           = orFail(AccessTokenId.from(42L)),
      name         = Some(orFail(AccessTokenName.from("ci"))),
      scopes       = Vector(TokenScope.Read(TokenCategory.Repository)),
      lastEight    = Some("edential"),
      repositories = Vector.empty,
      createdAt    = None,
    )

  private def fieldOf[A](result: Either[ValidationError, A]): String =
    result match
      case Left(error) => error.field
      case Right(_)    => fail("expected the value to be rejected")

  private def rejection(result: Either[ValidationError, ?]): Option[(String, String)] =
    result.swap.toOption.map(error => (error.field, error.message))

  private def orFail[A](result: Either[ValidationError, A]): A =
    result match
      case Right(value) => value
      case Left(error)  => fail(s"invalid fixture: ${error.field} ${error.message}")

/** The multi-line and long fixtures, kept out of the tests so each reads as one behaviour. */
object SocialDomainSuite:

  private val KeyMaterial: String =
    "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIA1B2C3D4E5F6G7H8I9J0KLMNOPQRSTUVWXYZabcd laptop"

  private val ArmoredKey: String =
    "-----BEGIN PGP PUBLIC KEY BLOCK-----\n\nmDMEY1234\n=abcd\n-----END PGP PUBLIC KEY BLOCK-----\n"

  private val Signature: String =
    "-----BEGIN PGP SIGNATURE-----\n\niHUEABYKAB0\n=wxyz\n-----END PGP SIGNATURE-----\n"
