package com.worxbend.codeberg4s.repositories.wire

import com.worxbend.codeberg4s.codec.PagingQuery
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.repositories.gitdata.RefName
import com.worxbend.codeberg4s.repositories.{ContentPath, RepositorySearchQuery}
import com.worxbend.codeberg4s.syntax.discard

/** The query strings this group's endpoints send.
  *
  * Rendering lives beside the DTOs rather than in the API class for the reason
  * [[com.worxbend.codeberg4s.issues.wire.IssueQueries]] gives: `q`, `includeDesc`, `uid`, `is_private` and the rest are
  * wire spellings, and rule 4 of [[com.worxbend.codeberg4s.codec.WireConventions]] says a wire spelling is written
  * exactly once. It also means the shape of a request can be asserted on directly, without a stub backend.
  *
  * '''Only parameters the caller set are emitted.''' Repository search has no filter whose absent value this library
  * can supply: `is_private`, `template` and `archived` each default to "both kinds", and inventing a value for them
  * would narrow a search the caller did not narrow.
  *
  * Parameter order is fixed rather than incidental. Forgejo does not care, but a stable order makes a recorded request
  * comparable between runs.
  */
private[codeberg4s] object RepositoryQueries:

  private val TrueFlag: String = "true"

  /** The parameters of `GET /repos/search`, in the order the spec declares them, then the paging window.
    *
    * '''The three switches emit only a `true`.''' `topic`, `includeDesc` and `exclusive` behave without them exactly as
    * they behave with a `false`, so sending three explicit falsehoods would add nothing but noise to the query string;
    * see [[com.worxbend.codeberg4s.repositories.RepositorySearchQuery]].
    *
    * '''The three three-valued filters and `private` emit whichever `Boolean` the caller chose''', including `false`.
    * `is_private`, `template` and `archived` each mean "only the others" when false, which is a request that has no
    * other spelling; `private=false` excludes the private repositories the instance would include by default, see
    * [[com.worxbend.codeberg4s.repositories.RepositorySearchQuery.includePrivate]].
    */
  def search(query: RepositorySearchQuery, params: PageParams): List[(String, String)] =
    val queryParams              = List.newBuilder[(String, String)]
    query.text match
      case Some(keywords) => queryParams.addOne("q" -> keywords).discard
      case None           => ()
    if query.topicOnly then queryParams.addOne("topic" -> TrueFlag).discard
    if query.includeDescription then queryParams.addOne("includeDesc" -> TrueFlag).discard
    query.ownerId.foreach(id              => queryParams.addOne("uid" -> id.toString).discard)
    query.priorityOwnerId.foreach(id      => queryParams.addOne("priority_owner_id" -> id.toString).discard)
    query.teamId.foreach(id               => queryParams.addOne("team_id" -> id.toString).discard)
    query.starredById.foreach(id          => queryParams.addOne("starredBy" -> id.toString).discard)
    query.includePrivate.foreach(included => queryParams.addOne("private" -> included.toString).discard)
    query.onlyPrivate.foreach(only        => queryParams.addOne("is_private" -> only.toString).discard)
    query.onlyTemplate.foreach(only       => queryParams.addOne("template" -> only.toString).discard)
    query.onlyArchived.foreach(only       => queryParams.addOne("archived" -> only.toString).discard)
    query.mode.foreach(kind               => queryParams.addOne("mode" -> kind.wireValue).discard)
    if query.exclusive then queryParams.addOne("exclusive" -> TrueFlag).discard
    query.sort.foreach(attribute          => queryParams.addOne("sort" -> attribute.wireValue).discard)
    query.order.foreach(direction         => queryParams.addOne("order" -> direction.wireValue).discard)
    queryParams.addAll(PagingQuery.window(params)).discard
    queryParams.result()

  /** The `sha`, `path` and `not` filters of `GET /repos/{owner}/{repo}/commits`, in the order the spec declares them.
    *
    * Each is emitted only when the caller set it: an absent `sha` lists the default branch, an absent `path` every
    * commit, an absent `not` excludes nothing, and an empty value for any of them is a request Forgejo has to reject. A
    * ref reaches the wire whole — `refs/heads/main` as one value, slashes intact — because these are query parameters
    * and not the wildcard path segments [[com.worxbend.codeberg4s.repositories.gitdata.RefName.segments]] exists for;
    * the same holds for the path, which is one value rather than several segments.
    *
    * Taken as three optionals rather than as one query value because the query type that groups them lives in the
    * client module, where the codec cannot see it; the paging window is appended by the caller (unlike [[search]],
    * which takes `PageParams` and appends it itself).
    */
  def commits(sha: Option[RefName], path: Option[ContentPath], not: Option[RefName]): List[(String, String)] =
    val builder     = List.newBuilder[(String, String)]
    sha.foreach(ref     => builder.addOne("sha" -> ref.value).discard)
    path.foreach(target => builder.addOne("path" -> target.value).discard)
    not.foreach(ref     => builder.addOne("not" -> ref.value).discard)
    builder.result()
