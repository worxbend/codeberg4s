package com.worxbend.codeberg4s.repositories.admin

import com.worxbend.codeberg4s.organizations.TeamId
import com.worxbend.codeberg4s.{Owner, RepoName}

/** Everything `POST /repos/migrate` may be told, as one value.
  *
  * Derived from `MigrateRepoOptions` in `spec/swagger.v1.json`, which declares `clone_addr` and `repo_name` required
  * and eighteen optional properties. No golden capture of this request exists.
  *
  * ==This request carries a credential for somebody else's forge==
  *
  * [[auth]] holds a [[RemoteCredential]] and it is the reason this type exists rather than a bag of strings: the value
  * is a GitHub token or a GitLab password, it travels in a request body, and it must never appear in a log line, a
  * [[com.worxbend.codeberg4s.CallContext]] or a [[com.worxbend.codeberg4s.CodebergError]]. `RemoteCredential`'s own
  * `toString` is the mask, so [[RemoteAuth]] masks [[auth]], and this type's `toString` also masks any
  * credential-bearing URL in [[cloneAddress]] or [[lfsEndpoint]]. Still, authenticate with the `authenticatedAs` and
  * `authenticatedWith` builders instead of embedding a credential in a URL, because the raw field values stay intact
  * for wire rendering.
  *
  * The credential is one field of one [[RemoteAuth]], not a password field beside a token field. Two fields let
  * `authenticatedAs(user, password).authenticatedWith(token)` send `auth_password` and `auth_token` in the same body
  * and left Forgejo to choose between them; with one field the later builder replaces the earlier, and a body carries
  * one form of authentication or none.
  *
  * ==Mirror or copy==
  *
  * Without [[asMirror]] Forgejo takes a one-time copy and the result is an ordinary repository. With it, the result is
  * a pull mirror that keeps re-fetching on [[mirrorInterval]] and refuses local pushes. Converting a mirror back to an
  * ordinary repository afterwards is `RepositoryAdminApi.convert`, and it is one-way.
  *
  * ==The content flags need a service that has the content==
  *
  * [[includesIssues]], [[includesLabels]], [[includesMilestones]], [[includesPullRequests]] and [[includesReleases]]
  * are only meaningful when [[service]] names a forge Forgejo can talk to over an API. With [[MigrationService.Git]] —
  * a bare Git remote — there is nothing but commits to fetch, and the flags are ignored.
  *
  * @param cloneAddress
  *   the URL to fetch from. Required by Forgejo. Any embedded credential (`https://user:token@host/...`) is masked by
  *   `toString`, though callers should prefer `authenticatedAs` or `authenticatedWith`
  * @param repoName
  *   what the new repository will be called. Required by Forgejo
  * @param repoOwner
  *   the user or organisation that will own it. Absent means the authenticated account
  * @param description
  *   the new repository's description
  * @param service
  *   which kind of forge is at [[cloneAddress]] — see [[MigrationService]]
  * @param auth
  *   how to authenticate to the remote, when it needs authenticating to — a username and password, or a token; see
  *   [[RemoteAuth]] for which Forgejo wants for which service. Write-only — see [[RemoteCredential]]
  * @param isPrivate
  *   whether the new repository is private
  * @param isMirror
  *   whether to keep fetching, rather than take one copy — see the note above
  * @param mirrorInterval
  *   how often the mirror re-fetches, in Go's duration spelling such as `8h0m0s`. Only with [[isMirror]]
  * @param lfs
  *   fetch Git LFS objects as well
  * @param lfsEndpoint
  *   where to fetch LFS objects from, when it is not the default for [[cloneAddress]]. Any embedded credential is
  *   masked by `toString`
  * @param includesIssues
  *   copy issues. See the note above
  * @param includesLabels
  *   copy labels
  * @param includesMilestones
  *   copy milestones
  * @param includesPullRequests
  *   copy pull requests
  * @param includesReleases
  *   copy releases
  * @param includesWiki
  *   copy the wiki
  */
final case class MigrateRepository(
    cloneAddress: String,
    repoName: RepoName,
    repoOwner: Option[Owner],
    description: Option[String],
    service: Option[MigrationService],
    auth: Option[RemoteAuth],
    isPrivate: Boolean,
    isMirror: Boolean,
    mirrorInterval: Option[String],
    lfs: Boolean,
    lfsEndpoint: Option[String],
    includesIssues: Boolean,
    includesLabels: Boolean,
    includesMilestones: Boolean,
    includesPullRequests: Boolean,
    includesReleases: Boolean,
    includesWiki: Boolean,
):

  /** Places the new repository under `owner` instead of the authenticated account. */
  def ownedBy(owner: Owner): MigrateRepository = copy(repoOwner = Some(owner))

  /** Describes the new repository. */
  def describedAs(text: String): MigrateRepository = copy(description = Some(text))

  /** States which kind of forge is being migrated from. */
  def usingService(kind: MigrationService): MigrateRepository = copy(service = Some(kind))

  /** Authenticates to the remote as `user` with `password`, replacing any token set before. The credential never leaves
    * the request body.
    */
  def authenticatedAs(user: String, password: RemoteCredential): MigrateRepository =
    copy(auth = Some(RemoteAuth.Password(user, password)))

  /** Authenticates to the remote with a token rather than a password, replacing any password set before. Write-only, as
    * [[authenticatedAs]] is.
    */
  def authenticatedWith(remoteToken: RemoteCredential): MigrateRepository =
    copy(auth = Some(RemoteAuth.Token(remoteToken)))

  /** Creates the new repository private. */
  def asPrivate: MigrateRepository = copy(isPrivate = true)

  /** Keeps the new repository fetching from the remote, rather than copying once. See the type note. */
  def asMirror: MigrateRepository = copy(isMirror = true)

  /** Sets how often the mirror re-fetches, in Go's duration spelling such as `8h0m0s`. */
  def every(duration: String): MigrateRepository = copy(mirrorInterval = Some(duration))

  /** Fetches Git LFS objects too. */
  def withLfs: MigrateRepository = copy(lfs = true)

  /** Fetches Git LFS objects from a specific endpoint. */
  def withLfsFrom(endpoint: String): MigrateRepository = copy(lfs = true, lfsEndpoint = Some(endpoint))

  /** Copies issues. Needs an API-capable [[service]] — see the type note. */
  def withIssues: MigrateRepository = copy(includesIssues = true)

  /** Copies labels. */
  def withLabels: MigrateRepository = copy(includesLabels = true)

  /** Copies milestones. */
  def withMilestones: MigrateRepository = copy(includesMilestones = true)

  /** Copies pull requests. */
  def withPullRequests: MigrateRepository = copy(includesPullRequests = true)

  /** Copies releases. */
  def withReleases: MigrateRepository = copy(includesReleases = true)

  /** Copies the wiki. */
  def withWiki: MigrateRepository = copy(includesWiki = true)

  /** Asks for every content flag at once, leaving the credentials, the mirror settings and LFS alone. */
  def withEverything: MigrateRepository =
    copy(
      includesIssues       = true,
      includesLabels       = true,
      includesMilestones   = true,
      includesPullRequests = true,
      includesReleases     = true,
      includesWiki         = true,
    )

  /** Renders the fields with any credential-bearing `cloneAddress` or `lfsEndpoint` masked, so logging a migration
    * command cannot leak embedded URL credentials.
    */
  override def toString: String =
    val safeCloneAddress = PushMirror.redactRemoteAddress(cloneAddress)
    val safeLfsEndpoint  = PushMirror.redactRemoteAddress(lfsEndpoint)
    s"MigrateRepository($safeCloneAddress,$repoName,$repoOwner,$description,$service,$auth,$isPrivate,$isMirror," +
      s"$mirrorInterval,$lfs,$safeLfsEndpoint,$includesIssues,$includesLabels,$includesMilestones," +
      s"$includesPullRequests,$includesReleases,$includesWiki)"

object MigrateRepository:

  /** Starts a command from the two things Forgejo insists on.
    *
    * Cannot fail. `cloneAddress` is not validated: Forgejo accepts `https://`, `git://`, `ssh://` and local-path forms
    * and decides for itself which of them this instance permits, so a smart constructor here could only reject
    * something that would have worked.
    *
    * @param cloneAddress
    *   the URL to fetch from
    * @param repoName
    *   what the new repository will be called
    */
  def from(cloneAddress: String, repoName: RepoName): MigrateRepository =
    MigrateRepository(
      cloneAddress         = cloneAddress,
      repoName             = repoName,
      repoOwner            = None,
      description          = None,
      service              = None,
      auth                 = None,
      isPrivate            = false,
      isMirror             = false,
      mirrorInterval       = None,
      lfs                  = false,
      lfsEndpoint          = None,
      includesIssues       = false,
      includesLabels       = false,
      includesMilestones   = false,
      includesPullRequests = false,
      includesReleases     = false,
      includesWiki         = false,
    )

/** How a migration authenticates to the forge it is copying from.
  *
  * Forgejo's `MigrateRepoOptions` offers three properties for this — `auth_username`, `auth_password` and `auth_token`
  * — and which of them a migration should fill depends on the [[MigrationService]]: a token for the forges Forgejo
  * talks to over an API, a username and password for a bare remote over HTTP basic authentication. The two forms are
  * alternatives, so they are two cases of one type rather than three optional fields: a [[MigrateRepository]] carries
  * one of them or neither, and a body that named both — which the previous shape allowed and Forgejo resolved however
  * it liked — cannot be built.
  *
  * Both cases hold a [[RemoteCredential]], so the `toString` either generates is masked and a command may be logged
  * whole. Both are write-only, for the reason that type gives.
  */
enum RemoteAuth:

  /** A username and password, for a remote that takes HTTP basic authentication. Sends `auth_username` and
    * `auth_password`.
    */
  case Password(username: String, password: RemoteCredential)

  /** A token for the remote's API. Sends `auth_token`. */
  case Token(token: RemoteCredential)

/** Everything `POST /repos/{owner}/{repo}/transfer` may be told, as one value.
  *
  * Derived from `TransferRepoOption` in `spec/swagger.v1.json`, which declares `new_owner` required and `team_ids`
  * optional. No golden capture of this request exists.
  *
  * ==A transfer is a proposal, not a move==
  *
  * Forgejo answers `202`, not `200`: the repository stays where it is, marked as pending transfer, until the receiving
  * side calls `RepositoryAdminApi.acceptTransfer` or `RepositoryAdminApi.rejectTransfer`. A caller who transfers to an
  * organisation they own may find the transfer completes immediately instead, because Forgejo skips the confirmation
  * when the same account is on both sides. Neither outcome is distinguishable from the `202` alone; read the repository
  * back to find out which happened.
  *
  * @param newOwner
  *   the user or organisation that will receive the repository
  * @param teamIds
  *   the teams to grant access to afterwards. Only meaningful when [[newOwner]] is an organisation; Forgejo rejects
  *   them otherwise
  */
final case class TransferRepository(newOwner: Owner, teamIds: Vector[TeamId]):

  /** Grants `team` access to the repository once the transfer completes. */
  def grantedTo(team: TeamId): TransferRepository = copy(teamIds = teamIds.appended(team))

object TransferRepository:

  /** Starts a transfer to `newOwner`, granting no team access.
    *
    * Cannot fail: the argument is an already-validated type.
    */
  def to(newOwner: Owner): TransferRepository =
    TransferRepository(newOwner = newOwner, teamIds = Vector.empty)
