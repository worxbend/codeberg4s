package com.worxbend.codeberg4s.repositories.publishing

import com.worxbend.codeberg4s.repositories.ReleaseId
import com.worxbend.codeberg4s.{Owner, RepoName, RepositoryRequests}

/** The release, tag and topic path prefixes shared by every API that addresses those collections.
  *
  * [[RepositoryPublishingApi]] addresses the release record and [[ReleaseAssetApi]] addresses the files hanging off it,
  * both starting at the same `/repos/{owner}/{repo}/releases` collection, and the read-only listings of
  * [[com.worxbend.codeberg4s.repositories.RepositoryApi]] address the same releases, tags and topics. Holding the
  * prefixes here rather than once per companion means a change to how one of these collections is addressed cannot be
  * applied to one caller and forgotten on another.
  *
  * The request shapes these paths are handed to live in the companion of
  * [[com.worxbend.codeberg4s.core.CodebergRequest]], shared with the whole library.
  */
private[repositories] object PublishingRequests:

  /** The `/repos/{owner}/{repo}/releases` collection. */
  def releasesPath(owner: Owner, name: RepoName): List[String] =
    RepositoryRequests.repositoryPath(owner, name) :+ "releases"

  /** The `/repos/{owner}/{repo}/releases/{id}` prefix. */
  def releasePath(owner: Owner, name: RepoName, id: ReleaseId): List[String] =
    releasesPath(owner, name) :+ id.value.toString

  /** The `/repos/{owner}/{repo}/tags` collection. */
  def tagsPath(owner: Owner, name: RepoName): List[String] =
    RepositoryRequests.repositoryPath(owner, name) :+ "tags"

  /** The `/repos/{owner}/{repo}/topics` collection. */
  def topicsPath(owner: Owner, name: RepoName): List[String] =
    RepositoryRequests.repositoryPath(owner, name) :+ "topics"
