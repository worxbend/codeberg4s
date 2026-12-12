package com.worxbend.codeberg4s.repositories

import com.worxbend.codeberg4s.ClientSuiteHarness
import com.worxbend.codeberg4s.CodebergClient
import com.worxbend.codeberg4s.CodebergConfig
import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.Owner
import com.worxbend.codeberg4s.RepoName
import com.worxbend.codeberg4s.RepositoryRequests
import com.worxbend.codeberg4s.auth.Auth
import com.worxbend.codeberg4s.issues.IssueRequests
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.paging.PageSize
import com.worxbend.codeberg4s.repositories.gitdata.RefName

import sttp.client4.Backend
import sttp.client4.testing.RecordingBackend
import sttp.model.Header

import munit.FunSuite

import scala.concurrent.Future

/** The repository endpoints end to end over a `BackendStub`: nothing here opens a socket.
  *
  * The subject is the wiring — the request each operation dials, how a page is assembled, and that both rails report
  * the same failure. Decoding itself is `modules/codec`'s business and is asserted there against the golden captures,
  * so the bodies below are small and hand-written.
  */
final class RepositoryApiSuite extends FunSuite with ClientSuiteHarness:

  private val Handle: Owner = orFail(Owner.from("forgejo"))

  private val Name: RepoName = orFail(RepoName.from("forgejo"))

  private val FirstPage: PageParams = PageParams.First

  private val Keyword: RepositorySearchQuery = orFail(RepositorySearchQuery.of("forgejo"))

  // --- request shapes -------------------------------------------------------

  test("search dials /repos/search carrying q, page and limit"):
    dialling(RepositoryApiSuite.SearchBody)(_.repos.search(Keyword, FirstPage)): uri =>
      assertEquals(uri, "https://forge.example/api/v1/repos/search?q=forgejo&page=1&limit=30")

  test("branches dials the branches collection with the requested window"):
    val second = PageParams(FirstPage.page.next, orFail(PageSize.from(50)))

    dialling("[]")(_.repos.branches(Handle, Name, second)): uri =>
      assertEquals(uri, "https://forge.example/api/v1/repos/forgejo/forgejo/branches?page=2&limit=50")

  test("getBranch sends a slashed branch name as real path segments, because Forgejo routes it that way"):
    val branch = orFail(BranchName.from("v16.0/forgejo"))

    dialling(RepositoryApiSuite.BranchBody)(_.repos.getBranch(Handle, Name, branch)): uri =>
      assertEquals(uri, "https://forge.example/api/v1/repos/forgejo/forgejo/branches/v16.0/forgejo")

  test("getContents sends a nested file path as real path segments"):
    val path = orFail(ContentPath.from("models/user.go"))

    dialling(RepositoryApiSuite.FileBody)(_.repos.getContents(Handle, Name, path)): uri =>
      assertEquals(uri, "https://forge.example/api/v1/repos/forgejo/forgejo/contents/models/user.go")

  test("getContents sends a ref as one query value, slashes intact, and nothing when none was given"):
    val path = orFail(ContentPath.from("models/user.go"))
    val ref  = orFail(RefName.from("refs/heads/main"))

    dialling(RepositoryApiSuite.FileBody)(_.repos.getContents(Handle, Name, path, Some(ref))): uri =>
      assertEquals(
        uri,
        "https://forge.example/api/v1/repos/forgejo/forgejo/contents/models/user.go?ref=refs/heads/main",
      )

  test("commits with a query sends sha, path and not ahead of the window, and the plain overload sends none"):
    val query = CommitQuery.Empty
      .startingAt(orFail(RefName.from("release/v1")))
      .touching(orFail(ContentPath.from("docs/HAZARDS.md")))
      .excluding(orFail(RefName.from("main")))

    dialling("[]")(_.repos.commits(Handle, Name, query, FirstPage)): uri =>
      assertEquals(
        uri,
        "https://forge.example/api/v1/repos/forgejo/forgejo/commits" +
          "?sha=release/v1&path=docs/HAZARDS.md&not=main&page=1&limit=30",
      )

  test("getRelease dials the release by its identifier"):
    val id = orFail(ReleaseId.from(11189746L))

    dialling(RepositoryApiSuite.ReleaseBody)(_.repos.getRelease(Handle, Name, id)): uri =>
      assertEquals(uri, "https://forge.example/api/v1/repos/forgejo/forgejo/releases/11189746")

  test("tags dials the tags collection"):
    dialling("[]")(_.repos.tags(Handle, Name, FirstPage)): uri =>
      assertEquals(uri, "https://forge.example/api/v1/repos/forgejo/forgejo/tags?page=1&limit=30")

  test("commits dials the commits collection"):
    dialling("[]")(_.repos.commits(Handle, Name, FirstPage)): uri =>
      assertEquals(uri, "https://forge.example/api/v1/repos/forgejo/forgejo/commits?page=1&limit=30")

  test("releases dials the releases collection"):
    dialling("[]")(_.repos.releases(Handle, Name, FirstPage)): uri =>
      assertEquals(uri, "https://forge.example/api/v1/repos/forgejo/forgejo/releases?page=1&limit=30")

  test("forks dials the forks collection"):
    dialling("[]")(_.repos.forks(Handle, Name, FirstPage)): uri =>
      assertEquals(uri, "https://forge.example/api/v1/repos/forgejo/forgejo/forks?page=1&limit=30")

  test("topics dials the topics collection"):
    dialling(RepositoryApiSuite.TopicsBody)(_.repos.topics(Handle, Name, FirstPage)): uri =>
      assertEquals(uri, "https://forge.example/api/v1/repos/forgejo/forgejo/topics?page=1&limit=30")

  // --- paging ---------------------------------------------------------------

  test("a page takes its next page from the Link header and never from how many items arrived"):
    val headers = List(
      Header("Link", """<https://forge.example/api/v1/repos/forgejo/forgejo/tags?page=2&limit=50>; rel="next""""),
      Header("X-Total-Count", "113"),
    )

    onStub(responding(200, RepositoryApiSuite.OneTag, headers)): client =>
      client.repos.tags(Handle, Name, PageParams(FirstPage.page, orFail(PageSize.from(50)))).map: page =>
        assertEquals(page.size, 1, "one item against a window of fifty")
        assertEquals(page.nextPage.map(_.value), Some(2), "a short page is not the last page")
        assertEquals(page.isLast, false)
        assertEquals(page.totalCount, Some(113))

  test("a response with no Link header is the last page"):
    onStub(responding(200, RepositoryApiSuite.OneTag, Nil)): client =>
      client.repos.tags(Handle, Name, FirstPage).map: page =>
        assertEquals(page.isLast, true)
        assertEquals(page.totalCount, None, "an absent x-total-count is unknown, not zero")

  test("a page past the end is an empty page rather than a failure"):
    onStub(responding(200, "[]", Nil)): client =>
      client.repos.branches(Handle, Name, FirstPage).map: page =>
        assertEquals(page.items, Vector.empty[Branch])
        assertEquals(page.isLast, true)

  test("the requested window is kept on the page, so the caller can resume"):
    onStub(responding(200, "[]", Nil)): client =>
      client.repos.branches(Handle, Name, FirstPage).map(page => assertEquals(page.params, FirstPage))

  // --- payloads -------------------------------------------------------------

  test("search unwraps the ok/data envelope into repositories"):
    onStub(responding(200, RepositoryApiSuite.SearchBody, Nil)): client =>
      client.repos.search(Keyword, FirstPage).map: page =>
        assertEquals(page.items.map(_.slug.value), Vector("forgejo/forgejo"))

  test("topics unwraps the topics envelope into a page of names"):
    onStub(responding(200, RepositoryApiSuite.TopicsBody, Nil)): client =>
      client.repos.topics(Handle, Name, FirstPage).map: page =>
        assertEquals(page.items.map(_.value), Vector("forge", "git"))

  test("topics takes its next page from X-Total-Count, because Forgejo sends no Link on this route"):
    val headers = List(Header("X-Total-Count", "5"))

    onStub(responding(200, RepositoryApiSuite.TopicsBody, headers)): client =>
      client.repos.topics(Handle, Name, FirstPage).map: page =>
        assertEquals(page.items.size, 2)
        assertEquals(page.totalCount, Some(5))
        assertEquals(page.nextPage.map(_.value), Some(2))

  test("a topics page that covers the total is the last page"):
    val headers = List(Header("X-Total-Count", "2"))

    onStub(responding(200, RepositoryApiSuite.TopicsBody, headers)): client =>
      client.repos.topics(Handle, Name, FirstPage).map(page => assertEquals(page.isLast, true))

  test("a topic name that could not go back into a request path is a decoding failure"):
    onStub(responding(200, """{"topics": ["forge", "bad/name"]}""", Nil)): client =>
      client.repos.attempt.topics(Handle, Name, FirstPage).map:
        case Left(CodebergError.DecodingFailed(_, _, path, _)) => assertEquals(path.render, "$.topics[1]")
        case other                                             => fail(s"expected a decoding failure, got $other")

  test("getContents answers the object arm as a file"):
    onStub(responding(200, RepositoryApiSuite.FileBody, Nil)): client =>
      client.repos.getContents(Handle, Name, orFail(ContentPath.from("README.md"))).map:
        case RepositoryContent.File(entry) => assertEquals(entry.meta.name, "README.md")
        case other                         => fail(s"expected a file, got $other")

  test("getContents answers the array arm as a directory, on the same call"):
    onStub(responding(200, RepositoryApiSuite.DirectoryBody, Nil)): client =>
      client.repos.getContents(Handle, Name, orFail(ContentPath.from("models"))).map:
        case RepositoryContent.Directory(entries) => assertEquals(entries.map(_.kind.wireName), Vector("file", "dir"))
        case other                                => fail(s"expected a directory, got $other")

  test("a body that is neither arm becomes DecodingFailed rather than an escaping codec exception"):
    onStub(responding(200, "\"nonsense\"", Nil)): client =>
      client.repos.attempt.getContents(Handle, Name, orFail(ContentPath.from("README.md"))).map:
        case Left(CodebergError.DecodingFailed(_, _, path, _)) => assertEquals(path.render, "$")
        case other                                             => fail(s"expected a decoding failure, got $other")

  test("getBranch maps its payload to a domain branch"):
    onStub(responding(200, RepositoryApiSuite.BranchBody, Nil)): client =>
      client.repos.getBranch(Handle, Name, orFail(BranchName.from("forgejo"))).map: branch =>
        assertEquals(branch.name.value, "forgejo")
        assertEquals(branch.commit.sha.value, "647de8b3279b0ce6e9721cc651e431981725edf1")

  // --- failures -------------------------------------------------------------

  test("a 404 on getRelease reaches both rails as the very same Api failure"):
    val id = orFail(ReleaseId.from(42L))

    onStub(responding(404, RepositoryApiSuite.NotFoundBody, Nil)): client =>
      for
        raised <- client.repos.getRelease(Handle, Name, id).failed
        typed  <- client.repos.attempt.getRelease(Handle, Name, id)
      yield assertRailsAgreeOn(raised, typed, RepositoryApi.GetReleaseOperation)

  test("a 422 on search reaches both rails as the very same Api failure"):
    onStub(responding(422, RepositoryApiSuite.InvalidQueryBody, Nil)): client =>
      for
        raised <- client.repos.search(Keyword, FirstPage).failed
        typed  <- client.repos.attempt.search(Keyword, FirstPage)
      yield assertRailsAgreeOn(raised, typed, RepositoryApi.SearchOperation)

  test("a failing listing carries its own operation id, so alerts can tell the endpoints apart"):
    onStub(responding(404, RepositoryApiSuite.NotFoundBody, Nil)): client =>
      client.repos.attempt.commits(Handle, Name, FirstPage).map: result =>
        assertEquals(operationOf(result), RepositoryApi.ListCommitsOperation)

  test("RepositoryRequests and IssueRequests expose the shared repository sub-collection prefixes"):
    assertEquals(RepositoryRequests.branchesPath(Handle, Name), List("repos", "forgejo", "forgejo", "branches"))
    assertEquals(RepositoryRequests.commitsPath(Handle, Name), List("repos", "forgejo", "forgejo", "commits"))
    assertEquals(RepositoryRequests.contentsPath(Handle, Name), List("repos", "forgejo", "forgejo", "contents"))
    assertEquals(IssueRequests.issuesPath(Handle, Name), List("repos", "forgejo", "forgejo", "issues"))

  test("repos.attempt mirrors forward remaining operations and match Future rail failures"):
    val base   = "https://forge.example/api/v1/repos/forgejo/forgejo"
    val branch = orFail(BranchName.from("forgejo"))
    val path   = orFail(ContentPath.from("README.md"))
    val ref    = orFail(RefName.from("refs/heads/main"))

    for
      _ <- verifyAttemptParity(
             RepositoryApi.apply,
             200,
             s"[${RepositoryApiSuite.BranchBody}]",
             "GET",
             s"$base/branches",
             RepositoryApi.ListBranchesOperation,
             404,
             RepositoryApiSuite.NotFoundBody,
           )(_.branches(Handle, Name, FirstPage))(_.attempt.branches(Handle, Name, FirstPage))(p =>
             assertEquals(p.items.map(_.name.value), Vector("forgejo"))
           )
      _ <- verifyAttemptParity(
             RepositoryApi.apply,
             200,
             RepositoryApiSuite.BranchBody,
             "GET",
             s"$base/branches/forgejo",
             RepositoryApi.GetBranchOperation,
             404,
             RepositoryApiSuite.NotFoundBody,
           )(_.getBranch(Handle, Name, branch))(_.attempt.getBranch(Handle, Name, branch))(b =>
             assertEquals(b.name.value, "forgejo")
           )
      _ <- verifyAttemptParity(
             RepositoryApi.apply,
             200,
             RepositoryApiSuite.OneTag,
             "GET",
             s"$base/tags",
             RepositoryApi.ListTagsOperation,
             404,
             RepositoryApiSuite.NotFoundBody,
           )(_.tags(Handle, Name, FirstPage))(_.attempt.tags(Handle, Name, FirstPage))(p =>
             assertEquals(p.items.size, 1)
           )
      _ <- verifyAttemptParity(
             RepositoryApi.apply,
             200,
             "[]",
             "GET",
             s"$base/commits",
             RepositoryApi.ListCommitsOperation,
             404,
             RepositoryApiSuite.NotFoundBody,
           )(_.commits(Handle, Name, CommitQuery.Empty, FirstPage))(
             _.attempt.commits(Handle, Name, CommitQuery.Empty, FirstPage)
           )(p => assert(p.items.isEmpty))
      _ <- verifyAttemptParity(
             RepositoryApi.apply,
             200,
             s"[${RepositoryApiSuite.ReleaseBody}]",
             "GET",
             s"$base/releases",
             RepositoryApi.ListReleasesOperation,
             404,
             RepositoryApiSuite.NotFoundBody,
           )(_.releases(Handle, Name, FirstPage))(_.attempt.releases(Handle, Name, FirstPage))(p =>
             assertEquals(p.items.size, 1)
           )
      _ <- verifyAttemptParity(
             RepositoryApi.apply,
             200,
             RepositoryApiSuite.FileBody,
             "GET",
             s"$base/contents/README.md",
             RepositoryApi.GetContentsOperation,
             404,
             RepositoryApiSuite.NotFoundBody,
           )(_.getContents(Handle, Name, path, Some(ref)))(_.attempt.getContents(Handle, Name, path, Some(ref))):
             case RepositoryContent.File(entry) => assertEquals(entry.meta.name, "README.md")
             case other                         => fail(s"expected a file, got $other")
      _ <- verifyAttemptParity(
             RepositoryApi.apply,
             200,
             "[]",
             "GET",
             s"$base/forks",
             RepositoryApi.ListForksOperation,
             404,
             RepositoryApiSuite.NotFoundBody,
           )(_.forks(Handle, Name, FirstPage))(_.attempt.forks(Handle, Name, FirstPage))(p =>
             assert(p.items.isEmpty)
           )
    yield ()

  // --- assertions -----------------------------------------------------------

  /** Both rails report the same failure, and it names `operation`. */
  private def assertRailsAgreeOn[A](raised: Throwable, typed: Either[CodebergError, A], operation: String): Unit =
    assertRailsAgree(raised, typed)
    assertEquals(operationOf(typed), operation)

  // --- fixtures -------------------------------------------------------------

  /** Runs `call` against a recording backend and hands the dialled URI to `check`. */
  private def dialling[A](body: String)(call: CodebergClient => Future[A])(
      check: String => Unit
  ): Future[Unit] =
    val backend = RecordingBackend(responding(200, body, Nil))

    onStub(backend)(client => call(client).map(_ => check(dialled(backend))))

  private def onStub[A](backend: Backend[Future])(use: CodebergClient => Future[A]): Future[A] =
    val client = CodebergClient.usingBackend(
      CodebergConfig(Auth.Anonymous).copy(baseUri = Instance),
      backend,
    )

    use(client).transform: outcome =>
      client.close()
      outcome

/** The response bodies this suite stubs, kept out of the test bodies so each test reads as one behaviour. */
object RepositoryApiSuite:

  /** The `{"ok", "data"}` shape of `golden/repository/search.json`, reduced to the keys asserted on. */
  private val SearchBody: String =
    """{"ok": true, "data": [
      |  {"id": 73144, "name": "forgejo", "full_name": "forgejo/forgejo",
      |   "owner": {"id": 1, "login": "forgejo"}, "topics": null}
      |]}""".stripMargin

  /** The shape of `golden/repository/branch-single.json`, reduced. */
  private val BranchBody: String =
    """{
      |  "name": "forgejo",
      |  "commit": {
      |    "id": "647de8b3279b0ce6e9721cc651e431981725edf1",
      |    "message": "Update module\n",
      |    "author": {"name": "Renovate Bot", "email": "bot@kriese.eu", "username": "viceice-bot"},
      |    "added": null, "removed": null, "modified": null
      |  },
      |  "protected": true,
      |  "required_approvals": 1,
      |  "status_check_contexts": [],
      |  "effective_branch_protection_name": ""
      |}""".stripMargin

  /** One element of `golden/repository/tags-list.json`. */
  private val OneTag: String =
    """[{"name": "v16.0.2", "id": "d7471ea487788c5d6f711a61436a45bf47601948",
      |  "commit": {"sha": "d7471ea487788c5d6f711a61436a45bf47601948"},
      |  "archive_download_count": {"zip": 5, "tar_gz": 119}}]""".stripMargin

  /** The shape of `golden/repository/release-latest.json`, reduced. */
  private val ReleaseBody: String =
    """{"id": 11189746, "tag_name": "v16.0.2", "name": "v16.0.2", "draft": false, "prerelease": false,
      |  "assets": [], "target_commitish": ""}""".stripMargin

  /** The object arm of the contents union. */
  private val FileBody: String =
    """{"name": "README.md", "path": "README.md", "sha": "e6f1b6c3d1bf880d606379609238c57fe60016db",
      |  "type": "file", "size": 5, "encoding": "base64", "content": "aGVsbG8=", "target": null,
      |  "submodule_git_url": null}""".stripMargin

  /** The array arm of the same union, on the same operation. */
  private val DirectoryBody: String =
    """[
      |  {"name": "user.go", "path": "models/user.go", "sha": "08ec82aed143bc7f33e9ef617abf211b4ace6174",
      |   "type": "file", "size": 520, "content": null, "encoding": null},
      |  {"name": "issues", "path": "models/issues", "sha": "99c5da8e4c82a1febe3b2f64def3609f4f7a740d",
      |   "type": "dir", "size": 0}
      |]""".stripMargin

  /** The `{"topics"}` envelope of `golden/repository/topics.json`. */
  private val TopicsBody: String = """{"topics": ["forge", "git"]}"""

  /** `golden/error/404-repo-not-found.json`, in one line. */
  private val NotFoundBody: String =
    """{"message": "The target couldn't be found.", "url": "https://codeberg.org/api/swagger", "errors": []}"""

  /** A 422 of the shape `docs/HAZARDS.md` §4 captured: a raw Go error and no `errors` array. */
  private val InvalidQueryBody: String =
    """{"message": "invalid sort type", "url": "https://codeberg.org/api/swagger"}"""
