package com.worxbend.codeberg4s.repositories.admin

import com.worxbend.codeberg4s.ValidationError

import munit.FunSuite

/** What [[CreatePushMirror]]'s builders change.
  *
  * Each is applied to a command with every property already set, so a builder that cleared a sibling fails here. The
  * sibling that matters is the credential: it is a password for a '''third-party''' host, and a builder that dropped it
  * would produce a mirror that authenticates as nobody and fails on every run — a failure Forgejo reports only in
  * [[PushMirror.lastError]], which no call ever fails on.
  */
final class PushMirrorCommandSuite extends FunSuite:

  private val Address: String = "https://codeberg.org/worxbend/codeberg4s.git"

  test("every push-mirror builder sets its own field and leaves every sibling alone"):
    val command = populated

    assertEquals(command.every("24h0m0s"), command.copy(interval = Some("24h0m0s")))
    assertEquals(command.onlyBranches("release/*"), command.copy(branchFilter = Some("release/*")))
    assertEquals(command.syncingOnCommit, command.copy(syncOnCommit = true))
    assertEquals(command.overSsh, command.copy(useSsh = true))

  test("authenticating sets the username and the credential together, and nothing else"):
    val command = populated
    val secret  = credential("hunter2")

    assertEquals(
      command.authenticatedAs("bot", secret),
      command.copy(remoteUsername = Some("bot"), remoteCredential = Some(secret)),
    )

  test("no push-mirror flag builder clears a sibling flag that is already on"):
    val command = populatedOn

    assertEquals(command.syncingOnCommit, command)
    assertEquals(command.overSsh, command)

  test("asking for an SSH key leaves an already-stated credential alone, because Forgejo judges the combination"):
    val secret  = credential("hunter2")
    val command = CreatePushMirror.to(Address).authenticatedAs("bot", secret).overSsh

    assertEquals(command.useSsh, true)
    assertEquals(command.remoteCredential, Some(secret))
    assertEquals(command.remoteUsername, Some("bot"))

  test("syncing on commit does not replace the interval, since a mirror can do both"):
    val command = CreatePushMirror.to(Address).every("8h0m0s").syncingOnCommit

    assertEquals(command.syncOnCommit, true)
    assertEquals(command.interval, Some("8h0m0s"))

  test("a branch filter is not a schedule, so setting one leaves the interval unstated"):
    val command = CreatePushMirror.to(Address).onlyBranches("main")

    assertEquals(command.branchFilter, Some("main"))
    assertEquals(command.interval, None)

  test("a fresh command names the remote and asks for nothing else"):
    val command = CreatePushMirror.to(Address)

    assertEquals(command.remoteAddress, Address)
    assertEquals(command.remoteUsername, None)
    assertEquals(command.remoteCredential, None)
    assertEquals(command.interval, None)
    assertEquals(command.branchFilter, None)
    assertEquals(command.syncOnCommit, false)
    assertEquals(command.useSsh, false)

  test("the remote address a command was started from survives every builder"):
    assertEquals(populated.every("1h0m0s").syncingOnCommit.overSsh.remoteAddress, Address)

  test("PushMirror.toString masks non-SSH userinfo and embedded SSH/SCP passwords"):
    Vector(
      "https://user:secret@codeberg.org/owner/repo.git"       -> Vector("user:", "secret"),
      "https://user:p?ss@codeberg.org/owner/repo.git"         -> Vector("user:", "p?ss"),
      "https://user:p#ss@codeberg.org/owner/repo.git"         -> Vector("user:", "p#ss"),
      "https://user:p?ss@codeberg.org"                        -> Vector("user:", "p?ss"),
      "https://p?ss@codeberg.org/owner/repo.git"              -> Vector("p?ss@"),
      "https://p#ss@codeberg.org/owner/repo.git"              -> Vector("p#ss@"),
      "HTTPS://token@codeberg.org/owner/repo.git"             -> Vector("token@"),
      "http://user@codeberg.org/owner/repo.git"               -> Vector("user@"),
      "//user:secret@codeberg.org/owner/repo.git"             -> Vector("user:", "secret"),
      "//user:p?ss@codeberg.org/owner/repo.git"               -> Vector("user:", "p?ss"),
      "//token@codeberg.org/owner/repo.git"                   -> Vector("token@"),
      "git+https://token@codeberg.org/owner/repo.git"         -> Vector("token@"),
      "git+https://user:p#ss@codeberg.org/owner/repo.git"     -> Vector("user:", "p#ss"),
      "git+http://token@codeberg.org/owner/repo.git"          -> Vector("token@"),
      "ftp://token@files.example/owner/repo.git"              -> Vector("token@"),
      "ftps://token@files.example/owner/repo.git"             -> Vector("token@"),
      "git://token@codeberg.org/owner/repo.git"               -> Vector("token@"),
      "ssh://git:secret@codeberg.org/owner/repo.git"          -> Vector("git:", "secret"),
      "git+ssh://git:secret@codeberg.org/owner/repo.git"      -> Vector("git:", "secret"),
      "SSH+GIT://git:secret@codeberg.org/owner/repo.git"      -> Vector("git:", "secret"),
      "ssh://git:p?ss@codeberg.org/owner/repo.git"            -> Vector("git:", "p?ss"),
      "ssh://git:p#ss@codeberg.org/owner/repo.git"            -> Vector("git:", "p#ss"),
      "ssh://git:p?s#s@codeberg.org:2222/owner/repo.git"      -> Vector("git:", "p?s#s"),
      "git+ssh://git:p?ss@codeberg.org/owner/repo.git"        -> Vector("git:", "p?ss"),
      "ssh+git://git:p#ss@codeberg.org/owner/repo.git"        -> Vector("git:", "p#ss"),
      "ssh://alice@corp:secret@codeberg.org/owner/repo.git"   -> Vector("alice@corp:", "secret"),
      "git:secret@codeberg.org:owner/repo.git"                -> Vector("git:", "secret"),
      "git:p?ss@codeberg.org:owner/repo.git"                  -> Vector("git:", "p?ss"),
      "git:p#ss@codeberg.org:owner/repo.git"                  -> Vector("git:", "p#ss"),
      "alice@corp:secret@codeberg.org:owner/repo.git"         -> Vector("alice@corp:", "secret"),
      "alice@corp:p?ss#1@codeberg.org:owner/repo.git"         -> Vector("alice@corp:", "p?ss#1"),
      "user:secret@codeberg.org/owner/repo.git"               -> Vector("user:", "secret"),
      "\u2003https://user:secret@codeberg.org/owner/repo.git" -> Vector("user:", "secret"),
      "\u3000//user:secret@codeberg.org/owner/repo.git"       -> Vector("user:", "secret"),
      "\u2003ssh://git:secret@codeberg.org/owner/repo.git"    -> Vector("git:", "secret"),
      "\u3000git:secret@codeberg.org:owner/repo.git"          -> Vector("git:", "secret"),
      "\u0000https://user:secret@codeberg.org/owner/repo.git" -> Vector("user:", "secret"),
      "\u0000ssh://git:secret@codeberg.org/owner/repo.git"    -> Vector("git:", "secret"),
      "\u007fhttps://user:secret@codeberg.org/owner/repo.git" -> Vector("user:", "secret"),
      "\u0085ssh://git:secret@codeberg.org/owner/repo.git"    -> Vector("git:", "secret"),
      "\u00a0https://user:secret@codeberg.org/owner/repo.git" -> Vector("user:", "secret"),
      "\u202f//user:secret@codeberg.org/owner/repo.git"       -> Vector("user:", "secret"),
      "\ufeffhttps://user:secret@codeberg.org/owner/repo.git" -> Vector("user:", "secret"),
      "\ufeffgit:secret@codeberg.org:owner/repo.git"          -> Vector("git:", "secret"),
    ).foreach: (remote, leakedMarkers) =>
      assert(PushMirror.carriesEmbeddedCredential(remote), s"expected credential detection on '$remote'")
      val rendered = mirrorWithAddress(remote).toString
      assert(rendered.contains(RemoteCredential.Redacted), s"expected mask in '$rendered'")
      leakedMarkers.foreach: marker =>
        assert(!rendered.contains(marker), s"credential marker '$marker' leaked in '$rendered'")

  test("PushMirror.toString preserves credential-free SSH remotes and path @ addresses"):
    Vector(
      "ssh://git@codeberg.org/owner/repo.git",
      "SSH://git@codeberg.org/owner/repo.git",
      "ssh://git@codeberg.org:2222/owner/repo.git",
      "ssh://git@[::1]:2222/owner/repo.git",
      "git+ssh://git@codeberg.org/owner/repo.git",
      "GIT+SSH://git@codeberg.org/owner/repo.git",
      "ssh+git://git@codeberg.org/owner/repo.git",
      "SSH+GIT://git@codeberg.org/owner/repo.git",
      "ssh://codeberg.org/owner/repo.git",
      "git://codeberg.org/owner/repo.git",
      "git://codeberg.org/@me/repo.git",
      "git@codeberg.org:owner/repo.git",
      "git@codeberg.org:@org/repo.git",
      "git@codeberg.org:repo@v2.git",
      "git@codeberg.org:org/repo@v2.git",
      "git@[::1]:@org/repo.git",
      "codeberg.org:owner/repo.git",
      "codeberg.org/owner/repo.git",
      "codeberg.org/@org/repo.git",
      "codeberg.org:2222/@org/repo.git",
      "git@codeberg.org/owner/repo.git",
      "\u2003ssh://git@codeberg.org/owner/repo.git",
      "\u0000git@codeberg.org:@org/repo.git",
      "\u007fssh://git@codeberg.org/owner/repo.git",
      "\u0085ssh://git@codeberg.org/owner/repo.git",
      "\u00a0https://codeberg.org/@me/repo.git",
      "\u202fssh://git@codeberg.org/owner/repo.git",
      "\ufeffhttps://codeberg.org/@me/repo.git",
      "https://codeberg.org/@me/repo.git",
      "https://codeberg.org/owner/repo.git",
      "https://codeberg.org?user=@me",
      "https://codeberg.org#@me",
    ).foreach: remote =>
      assert(!PushMirror.carriesEmbeddedCredential(remote), s"unexpected credential detection on '$remote'")
      val rendered = mirrorWithAddress(remote).toString
      assert(rendered.contains(remote), s"expected safe remote '$remote' to stay visible in '$rendered'")

  test("PushMirror.carriesEmbeddedCredential detects embedded credentials on git:// remotes"):
    val remote   = "git://user:secret@codeberg.org/owner/repo.git"
    assert(PushMirror.carriesEmbeddedCredential(remote))
    val rendered = mirrorWithAddress(remote).toString
    assert(rendered.contains(RemoteCredential.Redacted), s"expected mask in '$rendered'")
    assert(!rendered.contains("secret"), s"credential leaked in '$rendered'")

  private def mirrorWithAddress(remote: String): PushMirror =
    PushMirror(
      remoteName    = orFail(MirrorName.from("remote_a1b2c3")),
      remoteAddress = Some(remote),
      repoName      = Some("repo"),
      branchFilter  = None,
      interval      = None,
      syncsOnCommit = false,
      lastError     = None,
      publicKey     = None,
      createdAt     = None,
      lastUpdateAt  = None,
    )

  private def populated: CreatePushMirror =
    CreatePushMirror(
      remoteAddress    = Address,
      remoteUsername   = Some("original-user"),
      remoteCredential = Some(credential("original-password")),
      interval         = Some("8h0m0s"),
      branchFilter     = Some("main"),
      syncOnCommit     = false,
      useSsh           = false,
    )

  private def populatedOn: CreatePushMirror = populated.copy(syncOnCommit = true, useSsh = true)

  private def credential(value: String): RemoteCredential = orFail(RemoteCredential.from(value))

  private def orFail[A](result: Either[ValidationError, A]): A =
    result match
      case Right(value) => value
      case Left(error)  => fail(s"invalid fixture: ${error.field} ${error.message}")
