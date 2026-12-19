package com.worxbend.codeberg4s.repositories.wire

import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.codec.GoldenFixtures
import com.worxbend.codeberg4s.codec.Json
import com.worxbend.codeberg4s.codec.WireModel
import com.worxbend.codeberg4s.repositories.admin.RemoteCredential
import com.worxbend.codeberg4s.repositories.{Repository, RepositoryPermissions}
import com.worxbend.codeberg4s.wire.SearchEnvelopeDto

import munit.FunSuite

import java.time.Instant

/** Decodes every golden fixture whose payload is a `Repository` — the two single-repository captures, the three list
  * captures, the fork list and the search envelope. Thirteen repository objects in total, which is what makes the
  * absent-versus-null assertions below evidence rather than opinion.
  */
final class RepositoryDtoSuite extends FunSuite with GoldenFixtures:

  private def decodeRepo(fixture: String): RepositoryDto =
    Json.decode[RepositoryDto](golden(fixture)) match
      case Right(dto)    => dto
      case Left(failure) => fail(s"$fixture did not decode: ${failure.path.render} ${failure.message}")

  private def decodeList(fixture: String): Vector[RepositoryDto] =
    Json.decode[Vector[RepositoryDto]](golden(fixture)) match
      case Right(dtos)   => dtos
      case Left(failure) => fail(s"$fixture did not decode: ${failure.path.render} ${failure.message}")

  private def domainRepo(fixture: String): Repository =
    decodeRepo(fixture).toDomain match
      case Right(repository) => repository
      case Left(failure)     => fail(s"$fixture did not convert: ${failure.path.render} ${failure.message}")

  /** Wire keys of every Boolean the domain carries, in the order [[domainFlags]] reads them. */
  private val flagKeys: Vector[String] = Vector(
    "private",
    "internal",
    "fork",
    "template",
    "mirror",
    "archived",
    "empty",
    "has_issues",
    "has_wiki",
    "has_pull_requests",
    "has_projects",
    "has_releases",
    "has_packages",
    "has_actions",
  )

  private val alternatingFlags: Vector[Boolean] = flagKeys.indices.map(index => (index % 2).equals(0)).toVector

  private def domainFlags(repository: Repository): Vector[Boolean] = Vector(
    repository.isPrivate,
    repository.isInternal,
    repository.isFork,
    repository.isTemplate,
    repository.isMirror,
    repository.isArchived,
    repository.isEmpty,
    repository.hasIssues,
    repository.hasWiki,
    repository.hasPullRequests,
    repository.hasProjects,
    repository.hasReleases,
    repository.hasPackages,
    repository.hasActions,
  )

  /** A repository whose counts, URLs and timestamps are all distinct, so a swap between any two shows. */
  private def fullPayload(flags: Vector[Boolean]): String =
    val flagFields = flagKeys.zip(flags).map((key, value) => s""""$key":$value""").mkString(",")
    s"""{"id":11,"name":"vault","full_name":"keeper/vault-full","owner":{"id":12,"login":"keeper"},
       |"description":"the description","html_url":"https://example.org/html",
       |"clone_url":"https://example.org/clone.git","ssh_url":"ssh://example.org/ssh.git",
       |"original_url":"https://example.org/original","website":"https://example.org/website",
       |"avatar_url":"https://example.org/avatar.png","language":"Scala","default_branch":"trunk",
       |"topics":["alpha","beta"],"size":1,"stars_count":2,"forks_count":3,"watchers_count":4,
       |"open_issues_count":5,"open_pr_counter":6,"release_counter":7,
       |"permissions":{"admin":true,"push":false,"pull":true},
       |"created_at":"2024-01-01T00:00:00Z","updated_at":"2024-02-02T00:00:00Z",
       |"archived_at":"2024-03-03T00:00:00Z",$flagFields}""".stripMargin

  private def convertPayload(payload: String): Repository =
    Json.decode[RepositoryDto](payload).flatMap(_.toDomain) match
      case Right(repository) => repository
      case Left(failure)     => fail(s"the payload did not convert: ${failure.path.render} ${failure.message}")

  test("golden /repos/forgejo/forgejo decodes field for field"):
    val dto = decodeRepo("repository/repo-single.json")

    assertEquals(dto.id, Some(73144L))
    assertEquals(dto.name, Some("forgejo"))
    assertEquals(dto.fullName, Some("forgejo/forgejo"))
    assertEquals(dto.description, Some("Beyond coding. We forge."))
    assertEquals(dto.owner.flatMap(_.login), Some("forgejo"))
    assertEquals(dto.isPrivate, Some(false))
    assertEquals(dto.fork, Some(false))
    assertEquals(dto.empty, Some(false))
    assertEquals(dto.size, Some(364707L))
    assertEquals(dto.language, Some("Go"))
    assertEquals(dto.defaultBranch, Some("forgejo"))
    assertEquals(dto.starsCount, Some(5233L))
    assertEquals(dto.forksCount, Some(892L))
    assertEquals(dto.watchersCount, Some(187L))
    assertEquals(dto.openIssuesCount, Some(1423L))
    assertEquals(dto.openPrCounter, Some(167L))
    assertEquals(dto.releaseCounter, Some(113L))
    assertEquals(dto.objectFormatName, Some("sha1"))
    assertEquals(dto.defaultMergeStyle, Some("squash"))
    assertEquals(dto.topics, Vector("forge", "forgejo", "git", "self-hosted"))

  test("the embedded permissions and internal tracker objects decode"):
    val dto = decodeRepo("repository/repo-single.json")

    assertEquals(dto.permissions, Some(PermissionDto(Some(false), Some(false), Some(true))))
    assertEquals(dto.internalTracker.flatMap(_.enableTimeTracker), Some(false))
    assertEquals(dto.internalTracker.flatMap(_.allowOnlyContributorsToTrackTime), Some(true))
    assertEquals(dto.internalTracker.flatMap(_.enableIssueDependencies), Some(true))

  test("an explicit null parent decodes as absence"):
    assertEquals(decodeRepo("repository/repo-single.json").parent, None)

  test("the field Forgejo sends as an empty string is absent"):
    assertEquals(decodeRepo("repository/repo-single.json").link, None)
    assertEquals(decodeRepo("repository/repo-single.json").mirrorInterval, None)

  test("golden /repos/forgejo/forgejo converts to the domain"):
    val repository = domainRepo("repository/repo-single.json")

    assertEquals(repository.id.value, 73144L)
    assertEquals(repository.slug.value, "forgejo/forgejo")
    assertEquals(repository.fullName, "forgejo/forgejo")
    assertEquals(repository.owner.login.value, "forgejo")
    assertEquals(repository.owner.id, 70422L)
    assertEquals(repository.starsCount, 5233L)
    assertEquals(repository.sizeKb, 364707L)
    assertEquals(repository.openPullRequestCount, 167L)
    assertEquals(repository.releaseCount, 113L)
    assertEquals(repository.topics.map(_.value), Vector("forge", "forgejo", "git", "self-hosted"))
    assertEquals(repository.permissions, Some(RepositoryPermissions(admin = false, push = false, pull = true)))
    assertEquals(repository.parent, None)
    assertEquals(repository.isPrivate, false)
    assertEquals(repository.isArchived, false)
    assertEquals(repository.hasIssues, true)
    assertEquals(repository.hasWiki, false)
    assertEquals(repository.createdAt, Some(Instant.parse("2022-11-06T06:24:57Z")))

  test("every count, URL, flag and timestamp lands on its own domain field"):
    val repository = convertPayload(fullPayload(alternatingFlags))

    assertEquals(repository.id.value, 11L)
    assertEquals(repository.slug.value, "keeper/vault")
    assertEquals(repository.fullName, "keeper/vault-full")
    assertEquals(repository.owner.login.value, "keeper")
    assertEquals(repository.owner.id, 12L)
    assertEquals(repository.description, Some("the description"))
    assertEquals(repository.htmlUrl, Some("https://example.org/html"))
    assertEquals(repository.cloneUrl, Some("https://example.org/clone.git"))
    assertEquals(repository.sshUrl, Some("ssh://example.org/ssh.git"))
    assertEquals(repository.originalUrl, Some("https://example.org/original"))
    assertEquals(repository.website, Some("https://example.org/website"))
    assertEquals(repository.avatarUrl, Some("https://example.org/avatar.png"))
    assertEquals(repository.language, Some("Scala"))
    assertEquals(repository.defaultBranch.map(_.value), Some("trunk"))
    assertEquals(repository.topics.map(_.value), Vector("alpha", "beta"))
    assertEquals(repository.sizeKb, 1L)
    assertEquals(repository.starsCount, 2L)
    assertEquals(repository.forksCount, 3L)
    assertEquals(repository.watchersCount, 4L)
    assertEquals(repository.openIssuesCount, 5L)
    assertEquals(repository.openPullRequestCount, 6L)
    assertEquals(repository.releaseCount, 7L)
    assertEquals(domainFlags(repository), alternatingFlags)
    assertEquals(repository.permissions, Some(RepositoryPermissions(admin = true, push = false, pull = true)))
    assertEquals(repository.parent, None)
    assertEquals(repository.createdAt, Some(Instant.parse("2024-01-01T00:00:00Z")))
    assertEquals(repository.updatedAt, Some(Instant.parse("2024-02-02T00:00:00Z")))
    assertEquals(repository.archivedAt, Some(Instant.parse("2024-03-03T00:00:00Z")))

  test("the inverted flag pattern lands on the same domain fields"):
    val inverted = alternatingFlags.map(!_)

    assertEquals(domainFlags(convertPayload(fullPayload(inverted))), inverted)

  test("the epoch sentinel Forgejo sends for a repository that was never archived is absence"):
    val dto = decodeRepo("repository/repo-single.json")

    assertEquals(dto.archivedAt, Some("1970-01-01T01:00:00+01:00"))
    assertEquals(dto.mirrorUpdated, Some("0001-01-01T00:00:00Z"))
    assertEquals(domainRepo("repository/repo-single.json").archivedAt, None)

  test("golden /repos/codeberg/Community decodes and converts"):
    val repository = domainRepo("repository/repo-single-community.json")

    assertEquals(repository.id.value, 1L)
    assertEquals(repository.slug.value, "Codeberg/Community")
    assertEquals(repository.fullName, "Codeberg/Community")
    assertEquals(repository.owner.login.value, "Codeberg")
    assertEquals(repository.defaultBranch.map(_.value), Some("main"))
    assertEquals(repository.starsCount, 395L)
    assertEquals(repository.topics.map(_.value), Vector("codeberg", "community"))
    assertEquals(repository.description, Some("Discussion of community- and platform-related issues"))
    assertEquals(repository.createdAt, Some(Instant.parse("2018-06-29T10:48:58Z")))

  test("golden /users/earl-warren/repos decodes as a bare list and every element converts"):
    val dtos = decodeList("user/user-repos-list.json")

    assertEquals(dtos.size, 3)
    assertEquals(dtos.head.fullName, Some("earl-warren/website"))
    assert(dtos.map(_.toDomain).forall(_.isRight), "every listed repository converts")

  test("a repository that omits internal_tracker entirely still decodes"):
    val dtos = decodeList("user/user-repos-list.json")

    assertEquals(dtos(1).fullName, Some("earl-warren/woodpecker-forgejo"))
    assertEquals(dtos(1).internalTracker, None)
    assert(dtos(1).toDomain.isRight, "an omitted settings object must not cost the repository")

  test("golden /orgs/forgejo/repos decodes as a bare list"):
    val dtos = decodeList("organization/org-repos-list.json")

    assertEquals(dtos.size, 3)
    assertEquals(dtos.head.fullName, Some("forgejo/gitea-open-letter"))
    assert(dtos.map(_.toDomain).forall(_.isRight), "every listed repository converts")

  test("golden /repos/search decodes through the envelope, not as a bare array"):
    Json.decode[SearchEnvelopeDto[RepositoryDto]](golden("repository/search.json")) match
      case Right(envelope) =>
        assertEquals(envelope.ok, Some(true))
        assertEquals(envelope.data.size, 3)
        assertEquals(envelope.data.head.id, Some(211684L))
        assertEquals(envelope.data.head.fullName, Some("rindeal/__openpgp-proof-forgejo"))
        assert(envelope.data.map(_.toDomain).forall(_.isRight), "every search hit converts")
      case Left(failure)   => fail(s"repository search did not decode: ${failure.path.render} ${failure.message}")

  test("a search body decoded as a bare array fails, which is why the envelope exists"):
    assert(Json.decode[Vector[RepositoryDto]](golden("repository/search.json")).isLeft)

  test("golden /repos/forgejo/forgejo/forks carries a populated parent, and the recursion decodes"):
    val dtos = decodeList("repository/forks-list.json")

    assertEquals(dtos.size, 2)
    assertEquals(dtos.head.fullName, Some("caesar/forgejo"))
    assertEquals(dtos.head.fork, Some(true))
    assertEquals(dtos.head.parent.flatMap(_.fullName), Some("forgejo/forgejo"))
    assertEquals(dtos.head.parent.flatMap(_.id), Some(73144L))
    assertEquals(dtos.head.parent.flatMap(_.owner).flatMap(_.login), Some("forgejo"))
    assertEquals(dtos.head.parent.flatMap(_.parent), None)

  test("a fork's parent converts into the domain repository's parent"):
    val fork = decodeList("repository/forks-list.json").head.toDomain

    fork match
      case Right(repository) =>
        assertEquals(repository.slug.value, "caesar/forgejo")
        assertEquals(repository.isFork, true)
        assertEquals(repository.parent.map(_.slug.value), Some("forgejo/forgejo"))
        assertEquals(repository.parent.flatMap(_.parent), None)
      case Left(failure)     => fail(s"a fork must convert: ${failure.path.render} ${failure.message}")

  test("an absent field and an explicit null produce the same DTO"):
    val absent = Json.decode[RepositoryDto]("""{"id":1,"name":"r","owner":{"id":2,"login":"o"}}""")

    val explicitNull =
      Json.decode[RepositoryDto](
        """{"id":1,"name":"r","owner":{"id":2,"login":"o"},"parent":null,"repo_transfer":null,
          |"topics":null,"permissions":null,"internal_tracker":null,"description":null,
          |"archived":null,"created_at":null,"stars_count":null,"language":null}""".stripMargin
      )

    assertEquals(absent, explicitNull)

  test("a null topics array is an empty vector, never a crash"):
    Json.decode[RepositoryDto]("""{"id":1,"name":"r","owner":{"id":2,"login":"o"},"topics":null}""")
      .flatMap(_.toDomain) match
      case Right(repository) => assertEquals(repository.topics.map(_.value), Vector.empty[String])
      case Left(failure)     => fail(s"a null array must not fail: ${failure.path.render} ${failure.message}")

  test("an id Forgejo could never have issued fails rather than reaching a request path"):
    Json.decode[RepositoryDto]("""{"id":0,"name":"r","owner":{"id":2,"login":"o"}}""").flatMap(_.toDomain) match
      case Left(failure)     => assertEquals(failure.path.render, "$.id")
      case Right(repository) => fail(s"expected a failure, converted $repository")

  test("a topic that could not go back into a request path is dropped, and the repository still converts"):
    // The one array in the module that departs from first-failure-wins; the
    // DTO's Scaladoc argues why. In short: topics are shown, not sent back from
    // here, and Forgejo's own grammar cannot produce a value Topic.from
    // rejects, so failing a page over one is protecting nothing.
    Json.decode[RepositoryDto](
      """{"id":1,"name":"r","owner":{"id":2,"login":"o"},"topics":["ok","bad/topic","  ","..","also-ok"]}"""
    ).flatMap(_.toDomain) match
      case Right(repository) => assertEquals(repository.topics.map(_.value), Vector("ok", "also-ok"))
      case Left(failure) => fail(s"a bad topic must not fail the repository: ${failure.path.render} ${failure.message}")

  test("one bad topic on one repository does not cost a listing the other repositories"):
    val page =
      """[{"id":1,"name":"a","owner":{"id":2,"login":"o"},"topics":["forge"]},""" +
        """{"id":3,"name":"b","owner":{"id":2,"login":"o"},"topics":["ok","bad/topic"]},""" +
        """{"id":4,"name":"c","owner":{"id":2,"login":"o"},"topics":[]}]"""

    Json.decode[Vector[RepositoryDto]](page).flatMap(WireModel.all(JsonPath.Root, _)) match
      case Right(repositories) =>
        assertEquals(repositories.map(_.slug.value), Vector("o/a", "o/b", "o/c"))
        assertEquals(repositories.map(_.topics.map(_.value)), Vector(Vector("forge"), Vector("ok"), Vector.empty))
      case Left(failure)       => fail(s"the page must convert: ${failure.path.render} ${failure.message}")

  test("a default branch that could not be addressed fails the repository"):
    Json.decode[RepositoryDto]("""{"id":1,"name":"r","owner":{"id":2,"login":"o"},"default_branch":".."}""")
      .flatMap(_.toDomain) match
      case Left(failure)     => assertEquals(failure.path.render, "$.default_branch")
      case Right(repository) => fail(s"expected a failure, converted $repository")

  test("a repository reduced to the fields an embedded object carries still converts"):
    Json.decode[RepositoryDto]("""{"id":5,"name":"tiny","owner":{"id":6,"login":"someone"}}""")
      .flatMap(_.toDomain) match
      case Right(repository) =>
        assertEquals(repository.slug.value, "someone/tiny")
        assertEquals(repository.fullName, "someone/tiny")
        assertEquals(repository.starsCount, 0L)
        assertEquals(repository.topics.map(_.value), Vector.empty[String])
        assertEquals(repository.permissions, None)
        assertEquals(repository.hasIssues, false)
      case Left(failure)     => fail(s"a reduced repository must convert: ${failure.path.render} ${failure.message}")

  test("a repository without an id cannot be converted"):
    Json.decode[RepositoryDto]("""{"name":"r","owner":{"id":2,"login":"o"}}""").flatMap(_.toDomain) match
      case Left(failure)     => assertEquals(failure.path.render, "$.id")
      case Right(repository) => fail(s"expected a failure, converted $repository")

  test("a repository without an owner cannot be converted"):
    Json.decode[RepositoryDto]("""{"id":1,"name":"r"}""").flatMap(_.toDomain) match
      case Left(failure)     => assertEquals(failure.path.render, "$.owner")
      case Right(repository) => fail(s"expected a failure, converted $repository")

  test("a repository whose owner has no login cannot address itself"):
    Json.decode[RepositoryDto]("""{"id":1,"name":"r","owner":{"id":2}}""").flatMap(_.toDomain) match
      case Left(failure)     => assertEquals(failure.path.render, "$.owner.login")
      case Right(repository) => fail(s"expected a failure, converted $repository")

  test("a name that would forge a request path is rejected by the smart constructor"):
    Json.decode[RepositoryDto]("""{"id":1,"name":"a/../b","owner":{"id":2,"login":"o"}}""").flatMap(_.toDomain) match
      case Left(failure)     =>
        assertEquals(failure.path.render, "$.name")
        assert(failure.message.contains("slash"), failure.message)
      case Right(repository) => fail(s"expected a failure, converted $repository")

  test("a failure inside a list element reports the element's own path"):
    val dtos = decodeList("repository/forks-list.json")

    dtos.head.toDomainAt(JsonPath.Root.index(0)).map(_.slug.value) match
      case Right(slug)   => assertEquals(slug, "caesar/forgejo")
      case Left(failure) => fail(s"unexpected failure: ${failure.path.render} ${failure.message}")

    Json.decode[RepositoryDto]("""{"name":"r"}""").flatMap(_.toDomainAt(JsonPath.Root.index(4))) match
      case Left(failure)     => assertEquals(failure.path.render, "$[4].id")
      case Right(repository) => fail(s"expected a failure, converted $repository")

  test("a truncated repository body is a DecodeFailure, not an exception"):
    assert(Json.decode[RepositoryDto]("""{"id":1,"name":"for""").isLeft)
    assert(Json.decode[RepositoryDto]("<html>502 Bad Gateway</html>").isLeft)
    assert(Json.decode[RepositoryDto]("").isLeft)

  test("RepositoryDto.toString and Repository.toString mask credential-bearing URLs while preserving decoded fields"):
    val childClone     = "https://bot:CHILDSECRET@codeberg.org/o/r.git"
    val childOriginal  = "https://CHILDTOKEN@github.com/o/r.git"
    val childWiki      = "https://wikibot:WIKISECRET@codeberg.org/o/r.wiki.git"
    val childSsh       = "git@codeberg.org:o/r.git"
    val parentClone    = "ssh://git:PARENTSECRET@upstream.test/o/parent.git"
    val parentOriginal = "//mirror:PARENTTOKEN@upstream.test/o/parent-origin.git"
    val parentWiki     = "git:PARENTWIKI@upstream.test:o/parent.wiki.git"
    val parentSsh      = "ssh://git@upstream.test/o/parent.git"

    val payload =
      s"""{
         |  "id": 10,
         |  "name": "r",
         |  "owner": {"id": 2, "login": "o"},
         |  "ssh_url": "$childSsh",
         |  "clone_url": "$childClone",
         |  "original_url": "$childOriginal",
         |  "wiki_clone_url": "$childWiki",
         |  "parent": {
         |    "id": 9,
         |    "name": "parent",
         |    "owner": {"id": 2, "login": "o"},
         |    "ssh_url": "$parentSsh",
         |    "clone_url": "$parentClone",
         |    "original_url": "$parentOriginal",
         |    "wiki_clone_url": "$parentWiki"
         |  }
         |}""".stripMargin

    val dto = Json.decode[RepositoryDto](payload) match
      case Right(value)  => value
      case Left(failure) => fail(s"expected repository payload to decode: ${failure.message}")

    assertEquals(dto.cloneUrl, Some(childClone))
    assertEquals(dto.originalUrl, Some(childOriginal))
    assertEquals(dto.wikiCloneUrl, Some(childWiki))
    assertEquals(dto.parent.flatMap(_.cloneUrl), Some(parentClone))
    assertEquals(dto.parent.flatMap(_.originalUrl), Some(parentOriginal))
    assertEquals(dto.parent.flatMap(_.wikiCloneUrl), Some(parentWiki))

    val dtoRendered = dto.toString
    assert(dtoRendered.contains(RemoteCredential.Redacted), dtoRendered)
    assert(dtoRendered.contains(childSsh), dtoRendered)
    assert(dtoRendered.contains(parentSsh), dtoRendered)
    Vector(
      "bot:",
      "CHILDSECRET",
      "CHILDTOKEN@",
      "wikibot:",
      "WIKISECRET",
      "PARENTSECRET",
      "PARENTTOKEN",
      "PARENTWIKI",
    ).foreach: marker =>
      assert(!dtoRendered.contains(marker), s"credential marker '$marker' leaked in DTO toString: $dtoRendered")

    val repository = dto.toDomain match
      case Right(value)  => value
      case Left(failure) => fail(s"expected repository to convert: ${failure.path.render} ${failure.message}")

    assertEquals(repository.cloneUrl, Some(childClone))
    assertEquals(repository.originalUrl, Some(childOriginal))
    assertEquals(repository.parent.flatMap(_.cloneUrl), Some(parentClone))
    assertEquals(repository.parent.flatMap(_.originalUrl), Some(parentOriginal))

    val repoRendered = repository.toString
    assert(repoRendered.contains(RemoteCredential.Redacted), repoRendered)
    assert(repoRendered.contains(childSsh), repoRendered)
    assert(repoRendered.contains(parentSsh), repoRendered)
    Vector("bot:", "CHILDSECRET", "CHILDTOKEN@", "PARENTSECRET", "PARENTTOKEN").foreach: marker =>
      assert(!repoRendered.contains(marker), s"credential marker '$marker' leaked in domain toString: $repoRendered")

  test("RepositoryDto.toString and Repository.toString leave credential-free SSH URLs readable"):
    val cloneSsh    = "ssh://git@codeberg.org/o/r.git"
    val originalSsh = "git@github.com:o/r.git"
    val wikiSsh     = "ssh://git@codeberg.org/o/r.wiki.git"
    val payload     =
      s"""{
         |  "id": 11,
         |  "name": "r",
         |  "owner": {"id": 2, "login": "o"},
         |  "clone_url": "$cloneSsh",
         |  "original_url": "$originalSsh",
         |  "wiki_clone_url": "$wikiSsh"
         |}""".stripMargin

    val dto = Json.decode[RepositoryDto](payload) match
      case Right(value)  => value
      case Left(failure) => fail(s"expected repository payload to decode: ${failure.message}")

    val dtoRendered = dto.toString
    assert(dtoRendered.contains(cloneSsh), dtoRendered)
    assert(dtoRendered.contains(originalSsh), dtoRendered)
    assert(dtoRendered.contains(wikiSsh), dtoRendered)

    val repository = dto.toDomain match
      case Right(value)  => value
      case Left(failure) => fail(s"expected repository to convert: ${failure.path.render} ${failure.message}")

    val repoRendered = repository.toString
    assert(repoRendered.contains(cloneSsh), repoRendered)
    assert(repoRendered.contains(originalSsh), repoRendered)

  test(
    "RepositoryDto.toString masks credential-bearing sshUrl and wikiSshUrl while keeping credential-free SSH readable"
  ):
    val credSsh     = "ssh://git:SSHSECRET@codeberg.org/o/r.git"
    val credWikiSsh = "git:WIKISSHSECRET@codeberg.org:o/r.wiki.git"
    val safeSsh     = "git@codeberg.org:o/parent.git"
    val safeWikiSsh = "ssh://git@codeberg.org/o/parent.wiki.git"
    val payload     =
      s"""{
         |  "id": 12,
         |  "name": "r",
         |  "owner": {"id": 2, "login": "o"},
         |  "ssh_url": "$credSsh",
         |  "wiki_ssh_url": "$credWikiSsh",
         |  "parent": {
         |    "id": 13,
         |    "name": "parent",
         |    "owner": {"id": 2, "login": "o"},
         |    "ssh_url": "$safeSsh",
         |    "wiki_ssh_url": "$safeWikiSsh"
         |  }
         |}""".stripMargin

    val dto = Json.decode[RepositoryDto](payload) match
      case Right(value)  => value
      case Left(failure) => fail(s"expected repository payload to decode: ${failure.message}")

    assertEquals(dto.sshUrl, Some(credSsh))
    assertEquals(dto.wikiSshUrl, Some(credWikiSsh))

    val rendered = dto.toString
    assert(rendered.contains(RemoteCredential.Redacted), rendered)
    assert(!rendered.contains("SSHSECRET"), s"ssh_url credential leaked: $rendered")
    assert(!rendered.contains("WIKISSHSECRET"), s"wiki_ssh_url credential leaked: $rendered")
    assert(rendered.contains(safeSsh), rendered)
    assert(rendered.contains(safeWikiSsh), rendered)

  test(
    "InternalTrackerDto decodes standalone objects, treats null/absent/wrong-kind leniently, and rejects non-objects"
  ):
    val populated =
      """{"enable_time_tracker":true,"allow_only_contributors_to_track_time":false,"enable_issue_dependencies":true}"""
    assertEquals(
      Json.decode[InternalTrackerDto](populated),
      Right(InternalTrackerDto(Some(true), Some(false), Some(true))),
    )
    assertEquals(
      Json.decode[InternalTrackerDto]("{}"),
      Json.decode[InternalTrackerDto](
        """{"enable_time_tracker":null,"allow_only_contributors_to_track_time":null,"enable_issue_dependencies":null}"""
      ),
    )
    assertEquals(
      Json.decode[InternalTrackerDto](
        """{"enable_time_tracker":"yes","allow_only_contributors_to_track_time":1,"enable_issue_dependencies":[]}"""
      ),
      Right(InternalTrackerDto(None, None, None)),
    )
    assert(Json.decode[InternalTrackerDto]("[]").isLeft)
    assert(Json.decode[InternalTrackerDto]("null").isLeft)

  test("a non-empty topics array whose elements all fail Topic.from converts to Vector.empty"):
    Json.decode[RepositoryDto](
      """{"id":1,"name":"r","owner":{"id":2,"login":"o"},"topics":["bad/topic","  ",".."]}"""
    ).flatMap(_.toDomain) match
      case Right(repository) => assertEquals(repository.topics.map(_.value), Vector.empty[String])
      case Left(failure) => fail(s"expected repository conversion to succeed: ${failure.path.render} ${failure.message}")
