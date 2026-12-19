package com.worxbend.codeberg4s.repositories

import com.worxbend.codeberg4s.codec.PagingQuery
import com.worxbend.codeberg4s.core.{ApiPipeline, CodebergRequest, Exec, RetryEligibility}
import com.worxbend.codeberg4s.paging.{Page, PageParams}
import com.worxbend.codeberg4s.repositories.access.RepositoryAccessApi
import com.worxbend.codeberg4s.repositories.actions.RepositoryActionApi
import com.worxbend.codeberg4s.repositories.admin.RepositoryAdminApi
import com.worxbend.codeberg4s.repositories.gitdata.wire.GitDataQueries
import com.worxbend.codeberg4s.repositories.gitdata.{RefName, RepositoryGitApi}
import com.worxbend.codeberg4s.repositories.hooks.{
  RepositoryFlagApi,
  RepositoryHookApi,
  RepositoryIssueConfigApi,
  RepositoryWikiApi
}
import com.worxbend.codeberg4s.repositories.publishing.{PublishingRequests, RepositoryPublishingApi, Topic}
import com.worxbend.codeberg4s.repositories.wire.RepositoryQueries
import com.worxbend.codeberg4s.{CodebergError, Owner, RepoName, RepositoryRequests}

import scala.concurrent.Future

/** Repository endpoints.
  *
  * Reached as `client.repos`. Both error rails are here (ADR-0005): the methods on this class fail the `Future` with
  * [[com.worxbend.codeberg4s.CodebergException]], and the same operations on [[RepositoryApi.attempt]] return library
  * failures as an `Either` instead; defects and lifecycle failures still fail the `Future`, see
  * [[com.worxbend.codeberg4s.CodebergClient]]. The typed rail is derived from this one by
  * [[com.worxbend.codeberg4s.core.Exec.attempt]], so the two cannot disagree about what an operation does.
  *
  * Arguments are [[Owner]], [[RepoName]], [[BranchName]], [[ContentPath]] and [[ReleaseId]] rather than `String` and
  * `Long`, so a value that would forge a request path is rejected by its own smart constructor before a client is ever
  * involved — which is why no operation here produces [[com.worxbend.codeberg4s.CodebergError.Validation]] for its
  * arguments.
  *
  * '''Listing operations return one [[com.worxbend.codeberg4s.paging.Page]], never a whole collection.''' The page
  * knows whether another exists, and it knows that from the response's `Link` header rather than from how many items
  * arrived: Forgejo silently clamps `limit` to its own maximum while echoing the requested value, so a short page is
  * not evidence of the end of the collection (`docs/HAZARDS.md` §5). Walking the pages is the caller's decision, and
  * `page.nextPage` is what it is made with.
  */
final class RepositoryApi private[codeberg4s] (pipeline: ApiPipeline[Future])(using exec: Exec[Future]):

  /** The same operations, with failures as values instead of as a failed `Future`. */
  val attempt: RepositoryApi.Attempt = RepositoryApi.Attempt(this)

  /** Forgejo Actions: runners, secrets, variables, workflow runs, jobs and artifacts. */
  val actions: RepositoryActionApi = RepositoryActionApi(pipeline)

  /** Raw git data: blobs, trees, refs, annotated tags, notes, statuses, diffs and archives. */
  val git: RepositoryGitApi = RepositoryGitApi(pipeline)

  /** Releases, release assets, tags, topics, forks and template generation. */
  val publishing: RepositoryPublishingApi = RepositoryPublishingApi(pipeline)

  /** Webhooks and git hooks. */
  val hooks: RepositoryHookApi = RepositoryHookApi(pipeline)

  /** The repository wiki. */
  val wiki: RepositoryWikiApi = RepositoryWikiApi(pipeline)

  /** Repository flags, where the instance enables them. */
  val flags: RepositoryFlagApi = RepositoryFlagApi(pipeline)

  /** The issue config and issue templates a repository declares. */
  val issueConfig: RepositoryIssueConfigApi = RepositoryIssueConfigApi(pipeline)

  /** Branch and tag protection, collaborators, teams and deploy keys. */
  val access: RepositoryAccessApi = RepositoryAccessApi(pipeline)

  /** Repository lifecycle: create, edit, delete, migrate, transfer, mirrors and file writes. */
  val admin: RepositoryAdminApi = RepositoryAdminApi(pipeline)

  /** Reads one repository — `GET /repos/{owner}/{repo}`.
    *
    * '''Failures.''' The returned `Future` fails with [[com.worxbend.codeberg4s.CodebergException]] carrying
    * [[com.worxbend.codeberg4s.CodebergError.Api]] with status `404` when the repository does not exist '''or''' is
    * private to credentials the client does not have — Forgejo does not distinguish the two, on purpose — `403` when
    * the token lacks the scope, and `401` when a token was required and none was sent.
    * [[com.worxbend.codeberg4s.CodebergError.Transport]] means nothing reached the instance,
    * [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] means the payload carried no `id`, `name` or `owner`, and
    * [[com.worxbend.codeberg4s.CodebergError.RetriesExhausted]] means a retryable failure outlived the policy. `GET` is
    * safe, so the call is retried under [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]].
    *
    * @param owner
    *   the user or organisation that owns the repository
    * @param name
    *   the repository name, without the owner
    */
  def get(owner: Owner, name: RepoName): Future[Repository] =
    pipeline.call(RepositoryApi.getRequest(owner, name), RetryEligibility.IdempotentOnly)(using
      RepositoryDecoders.repository)

  /** Searches repositories across the instance — `GET /repos/search`.
    *
    * Results are what the credentials can see: anonymously, public repositories only. The response is the `{"ok",
    * "data"}` envelope rather than a bare array (`docs/HAZARDS.md` §3), which is handled here and invisible to callers.
    *
    * '''Failures.''' [[com.worxbend.codeberg4s.CodebergError.Api]] with `422` when the instance rejects the query,
    * `429` when the search rate limit is hit, and `401`/`403` on an instance that requires a token to search.
    * [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] means an element of `data` carried no `id`, `name` or
    * `owner`, reported at `$.data[n]`. [[com.worxbend.codeberg4s.CodebergError.Transport]] and
    * [[com.worxbend.codeberg4s.CodebergError.RetriesExhausted]] as for [[get]]. Retried under
    * [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]].
    *
    * @param query
    *   what to search for and how to narrow it; [[RepositorySearchQuery.Empty]] asks for everything visible, page by
    *   page. Percent-encoding of the keyword happens at the transport boundary
    * @param params
    *   the page to fetch and how many results it may hold
    */
  def search(query: RepositorySearchQuery, params: PageParams): Future[Page[Repository]] =
    pipeline.callPage(RepositoryApi.searchRequest(query, params), params)(using RepositoryDecoders.searchResults)

  /** Lists a repository's branches — `GET /repos/{owner}/{repo}/branches`.
    *
    * '''Failures.''' As [[get]], plus [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] when a branch carries no
    * `name` or no `commit`, reported at `$[n]`. Retried under
    * [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]].
    *
    * @param owner
    *   the user or organisation that owns the repository
    * @param name
    *   the repository name, without the owner
    * @param params
    *   the page to fetch and how many branches it may hold
    */
  def branches(owner: Owner, name: RepoName, params: PageParams): Future[Page[Branch]] =
    pipeline.callPage(RepositoryApi.branchesRequest(owner, name, params), params)(using RepositoryDecoders.branches)

  /** Reads one branch — `GET /repos/{owner}/{repo}/branches/{branch}`.
    *
    * A branch name containing `/` is sent as several path segments rather than percent-encoded whole, because that is
    * what Forgejo's route expects; see [[BranchName]].
    *
    * '''Failures.''' As [[get]]: `404` covers both "no such branch" and "no such repository", and the two are not
    * distinguishable from the response. Retried under [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]].
    *
    * @param owner
    *   the user or organisation that owns the repository
    * @param name
    *   the repository name, without the owner
    * @param branch
    *   the branch name
    */
  def getBranch(owner: Owner, name: RepoName, branch: BranchName): Future[Branch] =
    pipeline.call(RepositoryApi.branchRequest(owner, name, branch), RetryEligibility.IdempotentOnly)(using
      RepositoryDecoders.branch)

  /** Lists a repository's tags — `GET /repos/{owner}/{repo}/tags`.
    *
    * Lightweight and annotated tags are listed together; [[Tag.message]] is the only thing distinguishing them.
    *
    * '''Failures.''' As [[get]], plus [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] when a tag carries no
    * `name` or no `id`, reported at `$[n]`. Retried under
    * [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]].
    *
    * @param owner
    *   the user or organisation that owns the repository
    * @param name
    *   the repository name, without the owner
    * @param params
    *   the page to fetch and how many tags it may hold
    */
  def tags(owner: Owner, name: RepoName, params: PageParams): Future[Page[Tag]] =
    pipeline.callPage(RepositoryApi.tagsRequest(owner, name, params), params)(using RepositoryDecoders.tags)

  /** Lists commits on the repository's default branch — `GET /repos/{owner}/{repo}/commits`.
    *
    * The commit history of an active repository is long: `forgejo/forgejo` is past forty thousand commits, so this is
    * the operation where treating a page as the whole collection hurts most.
    *
    * This overload sends no filter and lists the default branch from its tip; the other takes a [[CommitQuery]] to
    * start elsewhere, follow one path, or leave a ref's commits out.
    *
    * '''Failures.''' As [[get]], plus [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] when a commit carries no
    * `sha` or a nested object is unusable, reported at the failing path such as `$[3].commit.tree.sha`. An empty
    * repository answers `409`, which arrives as [[com.worxbend.codeberg4s.CodebergError.Api]] — it has no commits to
    * list rather than not existing. Retried under [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]].
    *
    * @param owner
    *   the user or organisation that owns the repository
    * @param name
    *   the repository name, without the owner
    * @param params
    *   the page to fetch and how many commits it may hold
    */
  def commits(owner: Owner, name: RepoName, params: PageParams): Future[Page[Commit]] =
    commits(owner, name, CommitQuery.Empty, params)

  /** Lists commits from a chosen ref, along a path, or excluding a ref — `GET /repos/{owner}/{repo}/commits` with
    * `sha`, `path` and `not`.
    *
    * The spec's `sha` parameter takes a branch or tag as readily as a commit, which is why [[CommitQuery.startingAt]]
    * takes a [[com.worxbend.codeberg4s.repositories.gitdata.RefName]]; `not` is the `^ref` of `git log`, and `path`
    * narrows the history to commits touching a file or directory. Each is sent only when set — see [[CommitQuery]] — so
    * [[CommitQuery.Empty]] is exactly the three-argument overload.
    *
    * '''Failures.''' As the three-argument overload; a `sha` or `not` naming nothing is a `404`.
    *
    * @param query
    *   where to start, what to follow and what to leave out; [[CommitQuery.Empty]] for the default branch's history
    * @param params
    *   the page to fetch and how many commits it may hold
    */
  def commits(owner: Owner, name: RepoName, query: CommitQuery, params: PageParams): Future[Page[Commit]] =
    pipeline.callPage(RepositoryApi.commitsRequest(owner, name, query, params), params)(using RepositoryDecoders.commits)

  /** Lists a repository's releases — `GET /repos/{owner}/{repo}/releases`.
    *
    * Drafts are included only for credentials that may see them; an anonymous call lists published releases.
    *
    * '''Failures.''' As [[get]], plus [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] when a release carries
    * no `id` or no `tag_name`, reported at `$[n]`. Retried under
    * [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]].
    *
    * @param owner
    *   the user or organisation that owns the repository
    * @param name
    *   the repository name, without the owner
    * @param params
    *   the page to fetch and how many releases it may hold
    */
  def releases(owner: Owner, name: RepoName, params: PageParams): Future[Page[Release]] =
    pipeline.callPage(RepositoryApi.releasesRequest(owner, name, params), params)(using RepositoryDecoders.releases)

  /** Reads one release by its identifier — `GET /repos/{owner}/{repo}/releases/{id}`.
    *
    * Addressed by [[ReleaseId]] and not by tag; to read a release by tag (`GET
    * /repos/{owner}/{repo}/releases/tags/{tag}`), use
    * [[com.worxbend.codeberg4s.repositories.publishing.RepositoryPublishingApi.releaseByTag]]
    * (`client.repos.publishing.releaseByTag`).
    *
    * '''Failures.''' As [[get]]; `404` covers a release that does not exist, one that is a draft the caller may not
    * see, and a repository that does not exist. Retried under
    * [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]].
    *
    * @param owner
    *   the user or organisation that owns the repository
    * @param name
    *   the repository name, without the owner
    * @param id
    *   the release's instance-local identifier
    */
  def getRelease(owner: Owner, name: RepoName, id: ReleaseId): Future[Release] =
    pipeline.call(RepositoryApi.releaseRequest(owner, name, id), RetryEligibility.IdempotentOnly)(using
      RepositoryDecoders.release)

  /** Lists a repository's topics — `GET /repos/{owner}/{repo}/topics`.
    *
    * The body is `{"topics": [...]}` rather than an array, which is handled here. The endpoint declares `page` and
    * `limit`, so the result is a page like every other listing — with one difference in how it ends. Forgejo sets
    * `X-Total-Count` on this route and never a `Link` header, and the envelope carries no count of its own, so the next
    * page is derived from the header total by the rule [[com.worxbend.codeberg4s.core.Pages]] states: offered while
    * `page × topics.size < total`, and never from the number of names against the `limit` asked for. Before the total
    * was read, a repository with more topics than one page reported its first page as its last.
    *
    * '''Failures.''' As [[get]], plus [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] when the body is not a
    * JSON object at all, or when one of the names inside the envelope is not a valid
    * [[com.worxbend.codeberg4s.repositories.publishing.Topic]] — blank, or carrying something that could not go back
    * into a request path. The failing element is reported by position, as `$.topics[2]`. Retried under
    * [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]].
    *
    * @param owner
    *   the user or organisation that owns the repository
    * @param name
    *   the repository name, without the owner
    * @param params
    *   the page to fetch and how many topics it may hold
    */
  def topics(owner: Owner, name: RepoName, params: PageParams): Future[Page[Topic]] =
    pipeline.callPage(RepositoryApi.topicsRequest(owner, name, params), params)(using RepositoryDecoders.topics)

  /** Reads a file or a directory — `GET /repos/{owner}/{repo}/contents/{filepath}`.
    *
    * '''This endpoint answers with two different JSON shapes and the specification only admits one of them.''' A file
    * comes back as an object and a directory as an array; the result is a [[RepositoryContent]] so the caller branches
    * on an ADT rather than on a guess. See that type and `docs/HAZARDS.md` §3 for the measurement.
    *
    * A file's bytes arrive base64-encoded in [[ContentEntry.File.content]] and are decoded on demand. Forgejo refuses
    * to inline a blob past its configured `default_max_blob_size`, and answers `403` when asked to.
    *
    * '''Failures.''' As [[get]], plus [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] when the body is neither
    * shape, when an entry names a `type` this library does not know, or when an entry carries no `name`, `path` or
    * `sha`. Retried under [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]].
    *
    * @param owner
    *   the user or organisation that owns the repository
    * @param name
    *   the repository name, without the owner
    * @param path
    *   the repository-relative path of the file or directory; it is sent as several path segments, see [[ContentPath]]
    */
  def getContents(owner: Owner, name: RepoName, path: ContentPath): Future[RepositoryContent] =
    getContents(owner, name, path, None)

  /** Reads a file or a directory at a ref — `GET /repos/{owner}/{repo}/contents/{filepath}?ref=…`.
    *
    * The three-argument overload with the spec's `ref` query added: the branch, tag or commit to read at. It is a query
    * parameter and not a path segment, so a `refs/heads/main` reaches the wire as one value, slashes intact, exactly as
    * on [[com.worxbend.codeberg4s.repositories.gitdata.RepositoryFileApi.getRawFile]]; absent, nothing is sent and the
    * repository's default branch answers. Everything else — the two body shapes, the failures, the retry — is as the
    * three-argument overload says.
    *
    * @param ref
    *   the branch, tag or commit to read at, absent for the repository's default branch
    */
  def getContents(owner: Owner, name: RepoName, path: ContentPath, ref: Option[RefName]): Future[RepositoryContent] =
    pipeline.call(RepositoryApi.contentsRequest(owner, name, path, ref), RetryEligibility.IdempotentOnly)(using
      RepositoryDecoders.contents)

  /** Lists the repositories forked from this one — `GET /repos/{owner}/{repo}/forks`.
    *
    * Each element is a full repository whose [[Repository.parent]] is the repository asked about, which is what
    * `golden/repository/forks-list.json` shows.
    *
    * '''Failures.''' As [[get]], plus [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] when a fork carries no
    * `id`, `name` or `owner`, reported at `$[n]`. Retried under
    * [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]].
    *
    * @param owner
    *   the user or organisation that owns the repository
    * @param name
    *   the repository name, without the owner
    * @param params
    *   the page to fetch and how many forks it may hold
    */
  def forks(owner: Owner, name: RepoName, params: PageParams): Future[Page[Repository]] =
    pipeline.callPage(RepositoryApi.forksRequest(owner, name, params), params)(using RepositoryDecoders.repositories)

/** The requests this group issues, and its typed rail. */
object RepositoryApi:

  /** The stable operation id [[RepositoryApi.get]] copies into every failure's [[com.worxbend.codeberg4s.CallContext]].
    * Safe to alert on.
    */
  val GetOperation: String = "repos.get"

  /** The stable operation id of [[RepositoryApi.search]]. */
  val SearchOperation: String = "repos.search"

  /** The stable operation id of [[RepositoryApi.branches]]. */
  val ListBranchesOperation: String = "repos.branches.list"

  /** The stable operation id of [[RepositoryApi.getBranch]]. */
  val GetBranchOperation: String = "repos.branches.get"

  /** The stable operation id of [[RepositoryApi.tags]]. */
  val ListTagsOperation: String = "repos.tags.list"

  /** The stable operation id of [[RepositoryApi.commits]]. */
  val ListCommitsOperation: String = "repos.commits.list"

  /** The stable operation id of [[RepositoryApi.releases]]. */
  val ListReleasesOperation: String = "repos.releases.list"

  /** The stable operation id of [[RepositoryApi.getRelease]]. */
  val GetReleaseOperation: String = "repos.releases.get"

  /** The stable operation id of [[RepositoryApi.topics]]. */
  val ListTopicsOperation: String = "repos.topics.list"

  /** The stable operation id of [[RepositoryApi.getContents]]. */
  val GetContentsOperation: String = "repos.contents.get"

  /** The stable operation id of [[RepositoryApi.forks]]. */
  val ListForksOperation: String = "repos.forks.list"

  /** The typed rail of [[RepositoryApi]]: every operation, with [[com.worxbend.codeberg4s.CodebergError]] as a value.
    *
    * Obtained as `client.repos.attempt`. Each method is the convenience-rail method with its failure channel
    * materialised, so an operation exists on exactly one of the rails only if it is missing from both.
    */
  final class Attempt private[codeberg4s] (rail: RepositoryApi)(using exec: Exec[Future]):

    /** [[RepositoryApi.get]] with its failure as a value. The returned `Future` never fails with a
      * [[com.worxbend.codeberg4s.CodebergException]].
      */
    def get(owner: Owner, name: RepoName): Future[Either[CodebergError, Repository]] =
      exec.attempt(rail.get(owner, name))

    /** [[RepositoryApi.search]] with its failure as a value. */
    def search(query: RepositorySearchQuery, params: PageParams): Future[Either[CodebergError, Page[Repository]]] =
      exec.attempt(rail.search(query, params))

    /** [[RepositoryApi.branches]] with its failure as a value. */
    def branches(owner: Owner, name: RepoName, params: PageParams): Future[Either[CodebergError, Page[Branch]]] =
      exec.attempt(rail.branches(owner, name, params))

    /** [[RepositoryApi.getBranch]] with its failure as a value. */
    def getBranch(owner: Owner, name: RepoName, branch: BranchName): Future[Either[CodebergError, Branch]] =
      exec.attempt(rail.getBranch(owner, name, branch))

    /** [[RepositoryApi.tags]] with its failure as a value. */
    def tags(owner: Owner, name: RepoName, params: PageParams): Future[Either[CodebergError, Page[Tag]]] =
      exec.attempt(rail.tags(owner, name, params))

    /** The three-argument [[RepositoryApi.commits]] with its failure as a value. */
    def commits(owner: Owner, name: RepoName, params: PageParams): Future[Either[CodebergError, Page[Commit]]] =
      exec.attempt(rail.commits(owner, name, params))

    /** The four-argument [[RepositoryApi.commits]] with its failure as a value. */
    def commits(
        owner: Owner,
        name: RepoName,
        query: CommitQuery,
        params: PageParams,
    ): Future[Either[CodebergError, Page[Commit]]] =
      exec.attempt(rail.commits(owner, name, query, params))

    /** [[RepositoryApi.releases]] with its failure as a value. */
    def releases(owner: Owner, name: RepoName, params: PageParams): Future[Either[CodebergError, Page[Release]]] =
      exec.attempt(rail.releases(owner, name, params))

    /** [[RepositoryApi.getRelease]] with its failure as a value. */
    def getRelease(owner: Owner, name: RepoName, id: ReleaseId): Future[Either[CodebergError, Release]] =
      exec.attempt(rail.getRelease(owner, name, id))

    /** [[RepositoryApi.topics]] with its failure as a value. */
    def topics(owner: Owner, name: RepoName, params: PageParams): Future[Either[CodebergError, Page[Topic]]] =
      exec.attempt(rail.topics(owner, name, params))

    /** The three-argument [[RepositoryApi.getContents]] with its failure as a value. */
    def getContents(
        owner: Owner,
        name: RepoName,
        path: ContentPath,
    ): Future[Either[CodebergError, RepositoryContent]] =
      exec.attempt(rail.getContents(owner, name, path))

    /** The four-argument [[RepositoryApi.getContents]] with its failure as a value. */
    def getContents(
        owner: Owner,
        name: RepoName,
        path: ContentPath,
        ref: Option[RefName],
    ): Future[Either[CodebergError, RepositoryContent]] =
      exec.attempt(rail.getContents(owner, name, path, ref))

    /** [[RepositoryApi.forks]] with its failure as a value. */
    def forks(owner: Owner, name: RepoName, params: PageParams): Future[Either[CodebergError, Page[Repository]]] =
      exec.attempt(rail.forks(owner, name, params))

  private def getRequest(owner: Owner, name: RepoName): CodebergRequest =
    CodebergRequest.read(GetOperation, RepositoryRequests.repositoryPath(owner, name), Nil)

  private def searchRequest(query: RepositorySearchQuery, params: PageParams): CodebergRequest =
    CodebergRequest.read(
      SearchOperation,
      RepositoryRequests.reposPath :+ "search",
      RepositoryQueries.search(query, params)
    )

  private def branchesRequest(owner: Owner, name: RepoName, params: PageParams): CodebergRequest =
    CodebergRequest.read(ListBranchesOperation, RepositoryRequests.branchesPath(owner, name), PagingQuery.window(params))

  private def branchRequest(owner: Owner, name: RepoName, branch: BranchName): CodebergRequest =
    CodebergRequest.read(GetBranchOperation, RepositoryRequests.branchesPath(owner, name) ++ branch.segments, Nil)

  private def tagsRequest(owner: Owner, name: RepoName, params: PageParams): CodebergRequest =
    CodebergRequest.read(ListTagsOperation, PublishingRequests.tagsPath(owner, name), PagingQuery.window(params))

  private def commitsRequest(owner: Owner, name: RepoName, query: CommitQuery, params: PageParams): CodebergRequest =
    CodebergRequest.read(
      ListCommitsOperation,
      RepositoryRequests.commitsPath(owner, name),
      RepositoryQueries.commits(query.sha, query.path, query.not) ++ PagingQuery.window(params),
    )

  private def releasesRequest(owner: Owner, name: RepoName, params: PageParams): CodebergRequest =
    CodebergRequest.read(ListReleasesOperation, PublishingRequests.releasesPath(owner, name), PagingQuery.window(params))

  private def releaseRequest(owner: Owner, name: RepoName, id: ReleaseId): CodebergRequest =
    CodebergRequest.read(GetReleaseOperation, PublishingRequests.releasePath(owner, name, id), Nil)

  private def topicsRequest(owner: Owner, name: RepoName, params: PageParams): CodebergRequest =
    CodebergRequest.read(ListTopicsOperation, PublishingRequests.topicsPath(owner, name), PagingQuery.window(params))

  private def contentsRequest(owner: Owner, name: RepoName, path: ContentPath, ref: Option[RefName]): CodebergRequest =
    CodebergRequest.read(
      GetContentsOperation,
      RepositoryRequests.contentsPath(owner, name) ++ path.segments,
      GitDataQueries.atRef(ref),
    )

  private def forksRequest(owner: Owner, name: RepoName, params: PageParams): CodebergRequest =
    CodebergRequest.read(
      ListForksOperation,
      RepositoryRequests.repositoryPath(owner, name) :+ "forks",
      PagingQuery.window(params)
    )
