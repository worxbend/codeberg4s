package com.worxbend.codeberg4s.repositories.gitdata.wire

import com.worxbend.codeberg4s.codec.PagingQuery
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.repositories.CommitSha
import com.worxbend.codeberg4s.repositories.gitdata.{CommitInclude, CommitStatusQuery, RefName}

/** The query strings the raw-git endpoints send.
  *
  * Rendering lives beside the DTOs rather than in the API class, exactly as
  * [[com.worxbend.codeberg4s.issues.wire.IssueQueries]] argues: `recursive`, `stat`, `verification`, `files`, `sort`,
  * `state` and `ref` are wire spellings, and a wire spelling is written once. Parameter order is fixed so a recorded
  * request is comparable between runs.
  *
  * '''Only parameters the caller set are emitted''', with one deliberate exception: [[treeWindow]] always sends both
  * halves of the window. `golden/MANIFEST.md` records that a limit without a page is silently ignored by Forgejo, which
  * is how a client accidentally pulls an unbounded collection.
  */
private[codeberg4s] object GitDataQueries:

  /** The separator Forgejo's multi-blob read expects between object ids in its `shas` parameter. */
  private val ShaSeparator: String = ","

  /** The `shas` parameter of `GET /repos/{owner}/{repo}/git/blobs`. */
  def blobs(shas: Vector[CommitSha]): List[(String, String)] =
    List("shas" -> shas.map(_.value).mkString(ShaSeparator))

  /** The window of `GET /repos/{owner}/{repo}/git/trees/{sha}`, which spells the size `per_page`.
    *
    * '''This endpoint is the odd one out.''' Most paged routes take `limit` (the wiki revision listing takes only
    * `page`); the tree route declares `per_page` and ignores it entirely, which is why the window comes from
    * [[com.worxbend.codeberg4s.codec.PagingQuery.perPageWindow]] and not from the usual
    * [[com.worxbend.codeberg4s.codec.PagingQuery.window]].
    *
    * @param recursive
    *   whether to descend into subtrees; emitted only when `true`, since `false` is the instance's own default
    */
  def treeWindow(params: PageParams, recursive: Boolean): List[(String, String)] =
    Option.when(recursive)("recursive" -> "true").toList ++
      PagingQuery.perPageWindow(params)

  /** The `stat`, `verification` and `files` parameters of `GET /repos/{owner}/{repo}/git/commits/{sha}`.
    *
    * Each is emitted only when the caller took a position on it — see
    * [[com.worxbend.codeberg4s.repositories.gitdata.CommitInclude]] on why absent is not `false`. Only `stat` is
    * spelled here; `verification` and `files` come from [[noteInclude]], so the two routes cannot drift on the same
    * `CommitInclude`.
    */
  def commitInclude(include: CommitInclude): List[(String, String)] =
    include.stat.map(wanted => "stat" -> wanted.toString).toList ++ noteInclude(include)

  /** The `verification` and `files` parameters of `GET /repos/{owner}/{repo}/git/notes/{sha}`.
    *
    * The notes route declares no `stat` parameter, so
    * [[com.worxbend.codeberg4s.repositories.gitdata.CommitInclude.stat]] is dropped rather than sent to a route that
    * does not know it.
    */
  def noteInclude(include: CommitInclude): List[(String, String)] =
    List(
      include.verification.map(wanted => "verification" -> wanted.toString),
      include.files.map(wanted        => "files" -> wanted.toString),
    ).flatten

  /** The `sort` and `state` filters of `GET /repos/{owner}/{repo}/commits/{ref}/statuses`. */
  def commitStatuses(query: CommitStatusQuery): List[(String, String)] =
    List(
      query.sort.map(ordering => "sort" -> ordering.wireValue),
      query.state.map(wanted  => "state" -> wanted.wireName),
    ).flatten

  /** The optional `ref` parameter of `/raw`, `/media`, `/editorconfig` and `/contents`.
    *
    * A query parameter rather than a path segment, so `refs/heads/main` travels as one value, slashes and all, and that
    * is correct here — the opposite of what [[com.worxbend.codeberg4s.repositories.gitdata.RefName.segments]] exists
    * for. Absent means the repository's default branch.
    */
  def atRef(ref: Option[RefName]): List[(String, String)] =
    ref.map(name => "ref" -> name.value).toList
