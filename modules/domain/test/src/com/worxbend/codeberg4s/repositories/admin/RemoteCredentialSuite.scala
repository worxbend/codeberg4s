package com.worxbend.codeberg4s.repositories.admin

import com.worxbend.codeberg4s.CallContext
import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.HttpMethod
import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.Owner
import com.worxbend.codeberg4s.RepoName
import com.worxbend.codeberg4s.ValidationError
import com.worxbend.codeberg4s.repositories.RepoSlug
import com.worxbend.codeberg4s.repositories.Repository
import com.worxbend.codeberg4s.repositories.RepositoryId
import com.worxbend.codeberg4s.users.User

import munit.FunSuite

/** The redaction guarantee of [[RemoteCredential]], and of the two commands that hold one.
  *
  * This suite is the reason `RemoteCredential` is a final class rather than an opaque alias over `String`. An
  * `opaque type` has `Any` as its visible upper bound, so `toString` and interpolation would dispatch to `String`
  * outside the defining scope and print the credential — the assertions below are what makes "a remote credential
  * cannot reach a log" a property rather than a comment.
  *
  * The last two tests are the ones that matter operationally: a caller who logs a whole [[MigrateRepository]] or
  * [[CreatePushMirror]] — which is exactly what a debug line looks like — must not thereby log somebody else's GitHub
  * token. It mirrors `ActionSecrecySuite`, deliberately.
  */
final class RemoteCredentialSuite extends FunSuite:

  private val Material: String = "ghp_0123456789abcdefSECRET"

  test("a remote credential keeps its material verbatim"):
    assertEquals(credential(Material).reveal, Material)

  test("a remote credential is not trimmed, because a password may legitimately start with a space"):
    assertEquals(credential("  padded  ").reveal, "  padded  ")

  test("a remote credential accepts a newline, because a token pasted from a file may carry one"):
    assert(RemoteCredential.from("line\nline").isRight, "a multi-line credential must be accepted")

  test("a remote credential rejects an empty value, which is almost always an unset variable"):
    assertEquals(RemoteCredential.from("").swap.toOption.map(_.field), Some("remoteCredential"))

  test("the rejection message is fixed and never echoes input"):
    assertEquals(RemoteCredential.from(""), Left(ValidationError("remoteCredential", "must not be empty")))

  test("toString renders the mask, never the material"):
    assertEquals(credential(Material).toString, RemoteCredential.Redacted)

  test("string interpolation renders the mask, never the material"):
    val interpolated = s"${credential(Material)}"

    assert(!interpolated.contains("SECRET"), "interpolation leaked the credential")
    assertEquals(interpolated, RemoteCredential.Redacted)

  test("redacted renders the mask"):
    assertEquals(credential(Material).redacted, RemoteCredential.Redacted)

  test("credentials with the same material are equal, so a configuration value stays comparable"):
    assertEquals(credential(Material), credential(Material))
    assertEquals(credential(Material).hashCode(), credential(Material).hashCode())

  test("a remote credential's hash is not String.hashCode of the material"):
    assertNotEquals(credential(Material).hashCode(), Material.hashCode)

  test("credentials with different material are not equal"):
    assertNotEquals(credential(Material), credential("something else"))

  test("a credential is not equal to the bare string it wraps, so comparing one cannot unwrap it"):
    assert(!credential(Material).equals(Material), "a credential compared equal to its own material")
    assert(!credential(Material).equals(RemoteCredential.Redacted), "a credential compared equal to its mask")
    assert(!credential(Material).equals(Option(Material)), "a credential compared equal to a foreign value")

  test("a failure describing a call that carried a credential cannot print it, whatever built the failure"):
    val command = MigrateRepository
      .from("https://github.com/a/b.git", repo("b"))
      .authenticatedAs("octocat", credential(Material))
    val context = CallContext(
      operation  = "repositories.migrate",
      method     = HttpMethod.Post,
      uri        = "https://codeberg.org/api/v1/repos/migrate",
      requestId  = None,
      durationMs = 12L,
    )
    val failure = CodebergError.DecodingFailed(
      ctx     = context,
      snippet = s"$command",
      path    = JsonPath.of("clone_addr"),
      cause   = s"expected an object, and the request was $command",
    )

    assert(!failure.describe.contains("SECRET"), s"describe leaked the credential: ${failure.describe}")
    assert(failure.describe.contains(RemoteCredential.Redacted), "the mask should appear where the credential was")

  test("a rejected credential is described by its field alone, and the failure never carries material"):
    val failure = RemoteCredential.from("").swap.toOption.map(_.describe)

    assertEquals(failure, Some("invalid remoteCredential: must not be empty"))

  test("a migrate command holding a credential cannot print it"):
    val command = MigrateRepository
      .from("https://github.com/a/b.git", repo("b"))
      .authenticatedAs("octocat", credential(Material))
      .authenticatedWith(credential(Material))

    assert(!command.toString.contains("SECRET"), s"the generated toString leaked the credential: $command")
    assert(command.toString.contains(RemoteCredential.Redacted), "the mask should appear where the credential was")

  test("a push-mirror command holding a credential cannot print it either"):
    val command = CreatePushMirror.to("https://example.test/a/b.git").authenticatedAs("bot", credential(Material))

    assert(!command.toString.contains("SECRET"), s"the generated toString leaked the credential: $command")

  test("CreatePushMirror.toString masks credential-bearing remoteAddress while keeping the field intact"):
    Vector(
      "https://bot:SECRET@example.test/a/b.git" -> Vector("bot:", "SECRET"),
      "https://TOKEN@example.test/a/b.git"      -> Vector("TOKEN@"),
      "//bot:SECRET@example.test/a/b.git"       -> Vector("bot:", "SECRET"),
      "ssh://git:SECRET@example.test/a/b.git"   -> Vector("git:", "SECRET"),
      "ssh://git:p?SECRET@example.test/a/b.git" -> Vector("git:", "p?SECRET"),
      "ssh://git:p#SECRET@example.test/a/b.git" -> Vector("git:", "p#SECRET"),
      "git:SECRET@example.test:a/b.git"         -> Vector("git:", "SECRET"),
      "git:p#SECRET@example.test:a/b.git"       -> Vector("git:", "p#SECRET"),
      "alice@corp:SECRET@example.test:a/b.git"  -> Vector("alice@corp:", "SECRET"),
    ).foreach: (remote, leakedMarkers) =>
      val command  = CreatePushMirror.to(remote)
      val rendered = command.toString
      assertEquals(command.remoteAddress, remote)
      assert(rendered.contains(RemoteCredential.Redacted), s"expected mask in '$rendered'")
      leakedMarkers.foreach: marker =>
        assert(!rendered.contains(marker), s"credential marker '$marker' leaked in '$rendered'")

  test("CreatePushMirror.toString leaves credential-free SSH and HTTPS remotes readable"):
    Vector(
      "ssh://git@example.test/a/b.git",
      "git@example.test:a/b.git",
      "git@example.test:@org/repo.git",
      "git@example.test:repo@v2.git",
      "git@[::1]:@org/repo.git",
      "https://example.test/a/b.git",
    ).foreach: remote =>
      val rendered = CreatePushMirror.to(remote).toString
      assert(rendered.contains(remote), s"expected safe remote '$remote' in '$rendered'")

  test("MigrateRepository.toString masks credential-bearing cloneAddress and lfsEndpoint while keeping fields intact"):
    val cloneUrl = "https://octocat:CLONESECRET@github.com/a/b.git"
    val lfsUrl   = "https://lfsuser:LFSSECRET@lfs.example/a/b.git"
    val command  = MigrateRepository.from(cloneUrl, repo("b")).withLfsFrom(lfsUrl)
    val rendered = command.toString

    assertEquals(command.cloneAddress, cloneUrl)
    assertEquals(command.lfsEndpoint, Some(lfsUrl))
    assert(rendered.contains(s"MigrateRepository(${RemoteCredential.Redacted},"), rendered)
    assert(rendered.contains(s"Some(${RemoteCredential.Redacted})"), rendered)
    Vector("octocat:", "CLONESECRET", "lfsuser:", "LFSSECRET").foreach: marker =>
      assert(!rendered.contains(marker), s"credential marker '$marker' leaked in '$rendered'")

  test("MigrateRepository.toString leaves credential-free SSH remotes readable"):
    Vector(
      "ssh://git@github.com/a/b.git",
      "git@github.com:a/b.git",
    ).foreach: remote =>
      val lfs      = "https://lfs.example/a/b.git"
      val rendered = MigrateRepository.from(remote, repo("b")).withLfsFrom(lfs).toString
      assert(rendered.contains(remote), s"expected safe remote '$remote' in '$rendered'")
      assert(rendered.contains(lfs), s"expected safe lfsEndpoint '$lfs' in '$rendered'")

  test("Repository.toString masks credential-bearing cloneUrl and originalUrl across parents while keeping fields"):
    val parentClone    = "ssh://git:PARENTSECRET@upstream.test/a/parent.git"
    val parentOriginal = "//mirror:PARENTTOKEN@upstream.test/a/origin.git"
    val parentRepo     =
      sampleRepository(
        id          = 1L,
        cloneUrl    = Some(parentClone),
        sshUrl      = Some("ssh://git@upstream.test/a/parent.git"),
        originalUrl = Some(parentOriginal),
        parent      = None,
      )
    val childClone     = "https://bot:CHILDSECRET@codeberg.org/a/b.git"
    val childOriginal  = "https://CHILDTOKEN@github.com/a/b.git"
    val childRepo      =
      sampleRepository(
        id          = 2L,
        cloneUrl    = Some(childClone),
        sshUrl      = Some("git@codeberg.org:a/b.git"),
        originalUrl = Some(childOriginal),
        parent      = Some(parentRepo),
      )

    val rendered = childRepo.toString
    assertEquals(childRepo.cloneUrl, Some(childClone))
    assertEquals(childRepo.originalUrl, Some(childOriginal))
    assertEquals(childRepo.parent.flatMap(_.cloneUrl), Some(parentClone))
    assert(rendered.contains(RemoteCredential.Redacted), rendered)
    assert(rendered.contains("git@codeberg.org:a/b.git"), rendered)
    assert(rendered.contains("ssh://git@upstream.test/a/parent.git"), rendered)
    Vector("bot:", "CHILDSECRET", "CHILDTOKEN@", "PARENTSECRET", "PARENTTOKEN").foreach: marker =>
      assert(!rendered.contains(marker), s"credential marker '$marker' leaked in '$rendered'")

  test("Repository.toString leaves credential-free SSH remotes in cloneUrl, sshUrl, and originalUrl readable"):
    Vector(
      "ssh://git@codeberg.org/a/b.git",
      "git+ssh://git@codeberg.org/a/b.git",
      "ssh+git://git@codeberg.org/a/b.git",
      "git@codeberg.org:a/b.git",
    ).foreach: safeSsh =>
      val repoModel =
        sampleRepository(
          id          = 3L,
          cloneUrl    = Some("ssh://git@codeberg.org/a/b.git"),
          sshUrl      = Some(safeSsh),
          originalUrl = Some("git@github.com:a/b.git"),
          parent      = None,
        )
      val rendered  = repoModel.toString

      assert(rendered.contains("ssh://git@codeberg.org/a/b.git"), rendered)
      assert(rendered.contains(safeSsh), rendered)
      assert(rendered.contains("git@github.com:a/b.git"), rendered)

  test("Repository.toString redacts credential-bearing sshUrl while keeping the field intact"):
    Vector(
      "ssh://git:SSHSECRET@codeberg.org/a/b.git"     -> Vector("git:", "SSHSECRET"),
      "git+ssh://git:SSHSECRET@codeberg.org/a/b.git" -> Vector("git:", "SSHSECRET"),
      "git:SSHSECRET@codeberg.org:a/b.git"           -> Vector("git:", "SSHSECRET"),
      "git+https://SSHTOKEN@codeberg.org/a/b.git"    -> Vector("SSHTOKEN@"),
    ).foreach: (sshRemote, leakedMarkers) =>
      val repoModel =
        sampleRepository(
          id          = 4L,
          cloneUrl    = Some("https://codeberg.org/a/b.git"),
          sshUrl      = Some(sshRemote),
          originalUrl = None,
          parent      = None,
        )
      val rendered  = repoModel.toString

      assertEquals(repoModel.sshUrl, Some(sshRemote))
      assert(rendered.contains(s"Some(${RemoteCredential.Redacted})"), rendered)
      leakedMarkers.foreach: marker =>
        assert(!rendered.contains(marker), s"credential marker '$marker' leaked in '$rendered'")

  private def credential(value: String): RemoteCredential =
    RemoteCredential.from(value) match
      case Right(secret) => secret
      case Left(error)   => fail(s"invalid fixture: ${error.field} ${error.message}")

  private def repo(value: String): RepoName =
    RepoName.from(value) match
      case Right(name) => name
      case Left(error) => fail(s"invalid fixture: ${error.field} ${error.message}")

  private def owner(value: String): Owner =
    Owner.from(value) match
      case Right(handle) => handle
      case Left(error)   => fail(s"invalid fixture: ${error.field} ${error.message}")

  private def repoId(value: Long): RepositoryId =
    RepositoryId.from(value) match
      case Right(id)   => id
      case Left(error) => fail(s"invalid fixture: ${error.field} ${error.message}")

  private def sampleRepository(
      id: Long,
      cloneUrl: Option[String],
      sshUrl: Option[String],
      originalUrl: Option[String],
      parent: Option[Repository],
  ): Repository =
    val account                   = owner("a")
    val name                      = repo("b")
    val user                      =
      User(
        id                       = 10L,
        login                    = account,
        fullName                 = None,
        email                    = None,
        avatarUrl                = None,
        htmlUrl                  = None,
        language                 = None,
        location                 = None,
        pronouns                 = None,
        website                  = None,
        description              = None,
        visibility               = None,
        isAdmin                  = false,
        isActive                 = true,
        isRestricted             = false,
        isProhibitedFromLogin    = false,
        followersCount           = 0L,
        followingCount           = 0L,
        starredRepositoriesCount = 0L,
        createdAt                = None,
        lastLoginAt              = None,
      )
    Repository(
      id                   = repoId(id),
      slug                 = RepoSlug(account, name),
      fullName             = s"${account.value}/${name.value}",
      owner                = user,
      description          = None,
      htmlUrl              = None,
      cloneUrl             = cloneUrl,
      sshUrl               = sshUrl,
      originalUrl          = originalUrl,
      website              = None,
      defaultBranch        = None,
      language             = None,
      avatarUrl            = None,
      topics               = Vector.empty,
      sizeKb               = 0L,
      starsCount           = 0L,
      forksCount           = 0L,
      watchersCount        = 0L,
      openIssuesCount      = 0L,
      openPullRequestCount = 0L,
      releaseCount         = 0L,
      isPrivate            = false,
      isInternal           = false,
      isFork               = parent.isDefined,
      isTemplate           = false,
      isMirror             = false,
      isArchived           = false,
      isEmpty              = false,
      hasIssues            = true,
      hasWiki              = true,
      hasPullRequests      = true,
      hasProjects          = false,
      hasReleases          = true,
      hasPackages          = false,
      hasActions           = false,
      permissions          = None,
      parent               = parent,
      createdAt            = None,
      updatedAt            = None,
      archivedAt           = None,
    )

  test("a validation error from this type names only its own field"):
    val failure: Option[ValidationError] = RemoteCredential.from("").swap.toOption

    assertEquals(failure.map(_.field), Some("remoteCredential"))
