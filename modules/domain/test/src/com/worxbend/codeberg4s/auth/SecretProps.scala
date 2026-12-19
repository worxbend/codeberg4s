package com.worxbend.codeberg4s.auth

import com.worxbend.codeberg4s.ApiErrorBody
import com.worxbend.codeberg4s.CallContext
import com.worxbend.codeberg4s.CodebergConfig
import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.HttpMethod
import com.worxbend.codeberg4s.JsonPath
import com.worxbend.codeberg4s.Owner
import com.worxbend.codeberg4s.PropertyBase
import com.worxbend.codeberg4s.RepoName
import com.worxbend.codeberg4s.TransportCause
import com.worxbend.codeberg4s.TrimmedText
import com.worxbend.codeberg4s.ValidationError
import com.worxbend.codeberg4s.organizations.{TeamInvite, TeamInviteId, TeamInviteToken}
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.repositories.actions.{RegisteredRunner, RunnerId, RunnerRegistrationToken, SecretValue}
import com.worxbend.codeberg4s.repositories.admin.{
  CreatePushMirror,
  MigrateRepository,
  MirrorName,
  PushMirror,
  RemoteAuth,
  RemoteCredential
}
import com.worxbend.codeberg4s.repositories.hooks.{
  CreateHook,
  EditHook,
  HookConfig,
  HookContentType,
  HookEvent,
  HookId,
  HookSecret,
  HookType,
  Webhook
}
import com.worxbend.codeberg4s.repositories.{
  CommitSha,
  ContentEntry,
  ContentMeta,
  ContentPath,
  RepoSlug,
  Repository,
  RepositoryId
}
import com.worxbend.codeberg4s.users.User
import com.worxbend.codeberg4s.users.account.{ClientSecret, OAuth2Application, OAuth2ApplicationId}
import com.worxbend.codeberg4s.users.social.{AccessToken, AccessTokenId, AccessTokenName, CreatedAccessToken}

import org.scalacheck.Gen
import org.scalacheck.Prop
import org.scalacheck.Prop.AnyOperators
import org.scalacheck.Prop.forAll

/** The redaction guarantee, stated over every secret rather than over one example.
  *
  * `ApiToken` and `Password` exist for exactly one reason: a credential must not be able to reach a log line, an
  * exception message or a bug report by accident. Both types buy that guarantee with an overridden `toString` on a
  * final class — their Scaladoc explains why an `opaque type … = String` cannot, since outside its defining scope
  * `s"$token"` would dispatch to `String`'s own `toString` and print the secret.
  *
  * The central property below is the one that would catch that regression. It takes a generated secret, threads it
  * through every rendering path this library has — the wrapper itself, string interpolation, the enclosing `Auth` case,
  * a whole `CodebergConfig`, a collection holding one, and `CodebergError.describe` for an error built with the secret
  * interpolated into every free-form position an error has — and asserts that not one of those strings contains the
  * material. An example-based test can only check the paths someone thought of; this checks them for every secret, and
  * fails naming the path that leaked.
  *
  * Secrets are generated as 24 alphanumeric characters. That length matters: every other string in a rendering is a
  * short fixed literal, so a 24-character random value cannot appear in one by coincidence, and `contains` is therefore
  * a sound leak detector rather than a source of false alarms.
  */
final class SecretProps extends PropertyBase:

  private val secrets: Gen[String] =
    Gen.listOfN(24, Gen.oneOf(('a' to 'z') ++ ('A' to 'Z') ++ ('0' to '9'))).map(_.mkString)

  private val headerHostileText: Gen[String] =
    Gen.frequency(
      3 -> PropertyBase.hostileText,
      1 -> Gen.oneOf(
        "\u2003",
        "\u3000",
        "\u00a0",
        "\u2007",
        "\u202f",
        " \u2003\u00a0\u2007\u202f\n",
        "token☃secret",
        "tok日en",
        "token-é",
      ),
      1 ->
        Gen
          .nonEmptyListOf(
            Gen.oneOf('a', 'Z', '0', ' ', '\t', '\n', '\u0000', '\u2003', '\u00a0', '\u2007', '\u202f', '☃', 'é')
          )
          .map(_.mkString),
    )

  private def isUnicodeBlank(value: String): Boolean =
    !value.exists(c => c > ' ' && !c.isWhitespace && !Character.isSpaceChar(c))

  private def tokenOf(secret: String): ApiToken =
    ApiToken.from(secret) match
      case Right(token) => token
      case Left(error)  => fail(s"the generator produced an unusable token: ${error.message}")

  private def passwordOf(secret: String): Password =
    Password.from(secret) match
      case Right(password) => password
      case Left(error)     => fail(s"the generator produced an unusable password: ${error.message}")

  private def secretValueOf(secret: String): SecretValue =
    SecretValue.from(secret) match
      case Right(value) => value
      case Left(error)  => fail(s"the generator produced an unusable secret value: ${error.message}")

  private def runnerTokenOf(secret: String): RunnerRegistrationToken =
    RunnerRegistrationToken.from(secret) match
      case Right(token) => token
      case Left(error)  => fail(s"the generator produced an unusable runner token: ${error.message}")

  private def remoteCredentialOf(secret: String): RemoteCredential =
    RemoteCredential.from(secret) match
      case Right(credential) => credential
      case Left(error)       => fail(s"the generator produced an unusable remote credential: ${error.message}")

  private def hookSecretOf(secret: String): HookSecret =
    HookSecret.from(secret) match
      case Right(value) => value
      case Left(error)  => fail(s"the generator produced an unusable hook secret: ${error.message}")

  private def clientSecretOf(secret: String): ClientSecret =
    ClientSecret.from(secret) match
      case Right(value) => value
      case Left(error)  => fail(s"the generator produced an unusable client secret: ${error.message}")

  private def teamInviteTokenOf(secret: String): TeamInviteToken =
    TeamInviteToken.from(secret) match
      case Right(token) => token
      case Left(error)  => fail(s"the generator produced an unusable team invite token: ${error.message}")

  private def isPaddingControl(char: Char): Boolean =
    char match
      case '\t' | '\n' | '\u000b' | '\f' | '\r' => true
      case _ => false

  private def hasEdgeHardControl(value: String): Boolean =
    val leadingHard  = value.takeWhile(_ <= ' ').exists(c => c.isControl && !isPaddingControl(c))
    val trailingHard = value.reverseIterator.takeWhile(_ <= ' ').exists(c => c.isControl && !isPaddingControl(c))
    leadingHard || trailingHard

  /** A call context with the token interpolated into every field that carries free text.
    *
    * This is the accident the type is defending against: someone builds a context out of a configuration value without
    * thinking about it. Interpolation must render the mask, so the context is harmless.
    */
  private def contextAround(token: ApiToken): CallContext =
    CallContext(
      operation  = s"issues.list-$token",
      method     = HttpMethod.Get,
      uri        = s"https://codeberg.org/api/v1/repos/owner/name/issues?token=$token",
      requestId  = Some(s"$token"),
      durationMs = 12L,
    )

  /** Every case of the error ADT, each built with the token interpolated into every free-form position it has. */
  private def errorsAround(token: ApiToken): Vector[(String, CodebergError)] =
    val context        = contextAround(token)
    Vector(
      "Transport"        -> CodebergError.Transport(context, TransportCause.Unknown(s"$token")),
      "Api"              -> CodebergError.Api(
        context,
        401,
        ApiErrorBody(Some(s"$token"), Some(s"$token"), List(s"$token")),
        None,
      ),
      "DecodingFailed"   -> CodebergError.DecodingFailed(
        context,
        s"$token",
        JsonPath.of("auth", "token"),
        s"$token",
      ),
      "Validation"       -> ValidationError("apiToken", s"$token"),
      "RetriesExhausted" -> CodebergError.RetriesExhausted(
        context,
        3,
        CodebergError.Transport(context, TransportCause.Timeout(s"$token")),
      ),
      // The one case with no free-form position and no CallContext: its
      // rendering is built from two numbers. Listed anyway, so that the claim
      // "every case of the error ADT" stays a claim about the whole ADT and a
      // later case that does carry text is added beside a neighbour rather
      // than into a gap nobody notices.
      "WalkTruncated"    -> CodebergError.WalkTruncated(3, PageParams.First),
    )

  private def mustRight[A](label: String, result: Either[ValidationError, A]): A =
    result match
      case Right(value) => value
      case Left(error)  => fail(s"unexpected $label error: ${error.message}")

  private val sampleOwner: Owner                     = mustRight("Owner", Owner.from("worxbend"))
  private val sampleRepoName: RepoName               = mustRight("RepoName", RepoName.from("codeberg4s"))
  private val sampleRepoId: RepositoryId             = mustRight("RepositoryId", RepositoryId.from(1L))
  private val sampleMirrorName: MirrorName           = mustRight("MirrorName", MirrorName.from("remote_1"))
  private val sampleHookId: HookId                   = mustRight("HookId", HookId.from(1L))
  private val sampleAccessTokenId: AccessTokenId     = mustRight("AccessTokenId", AccessTokenId.from(1L))
  private val sampleAccessTokenName: AccessTokenName = mustRight("AccessTokenName", AccessTokenName.from("ci"))
  private val sampleSubmoduleMeta: ContentMeta       = ContentMeta(
    name           = "vendor",
    path           = mustRight("ContentPath", ContentPath.from("vendor")),
    sha            = mustRight("CommitSha", CommitSha.from("1bdb1938c1a2b1e9f0d3")),
    size           = 0L,
    lastCommitSha  = None,
    lastCommitWhen = None,
    url            = None,
    htmlUrl        = None,
    gitUrl         = None,
  )

  private def repositoryWithUrls(
      cloneUrl: Option[String],
      sshUrl: Option[String],
      originalUrl: Option[String],
  ): Repository =
    val user                   = User(
      id                       = 1L,
      login                    = sampleOwner,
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
      id                   = sampleRepoId,
      slug                 = RepoSlug(sampleOwner, sampleRepoName),
      fullName             = s"${sampleOwner.value}/${sampleRepoName.value}",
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
      isFork               = false,
      isTemplate           = false,
      isMirror             = false,
      isArchived           = false,
      isEmpty              = false,
      hasIssues            = false,
      hasWiki              = false,
      hasPullRequests      = false,
      hasProjects          = false,
      hasReleases          = false,
      hasPackages          = false,
      hasActions           = false,
      permissions          = None,
      parent               = None,
      createdAt            = None,
      updatedAt            = None,
      archivedAt           = None,
    )

  private def pushMirrorWithUrl(remote: String): PushMirror =
    PushMirror(
      remoteName    = sampleMirrorName,
      remoteAddress = Some(remote),
      repoName      = Some("codeberg4s"),
      branchFilter  = None,
      interval      = None,
      syncsOnCommit = false,
      lastError     = None,
      publicKey     = None,
      createdAt     = None,
      lastUpdateAt  = None,
    )

  private def webhookWithUrl(url: String, config: HookConfig): Webhook =
    Webhook(
      id            = sampleHookId,
      hookType      = Some(HookType.Forgejo),
      configuration = config,
      events        = Vector(HookEvent.Push),
      url           = Some(url),
      branchFilter  = None,
      isActive      = Some(true),
      createdAt     = None,
      updatedAt     = None,
    )

  /** Every way this library can turn a credential into text, named so a failure says which path leaked. */
  private def renderings(secret: String): Vector[(String, String)] =
    val token            = tokenOf(secret)
    val password         = passwordOf(secret)
    val secretValue      = secretValueOf(secret)
    val runnerToken      = runnerTokenOf(secret)
    val remoteCredential = remoteCredentialOf(secret)
    val hookSecret       = hookSecretOf(secret)
    val clientSecret     = clientSecretOf(secret)
    val teamInviteToken  = teamInviteTokenOf(secret)
    val runner           = RegisteredRunner(Some(RunnerId("1")), Some("uuid-1"), runnerToken)
    val oauthAppId       = mustRight("OAuth2ApplicationId", OAuth2ApplicationId.from(1L))
    val oauthApp         = OAuth2Application(
      id                   = oauthAppId,
      name                 = Some("app"),
      clientId             = Some("cid"),
      clientSecret         = Some(clientSecret),
      redirectUris         = Vector.empty,
      isConfidentialClient = true,
      createdAt            = None,
    )
    val teamInviteId     = mustRight("TeamInviteId", TeamInviteId.from(1L))
    val teamInvite       = TeamInvite(
      id        = teamInviteId,
      orgId     = Some(2L),
      teamId    = None,
      inviter   = None,
      invited   = None,
      email     = Some("invitee@example.org"),
      token     = Some(teamInviteToken),
      isExpired = false,
      createdAt = None,
      expiresAt = None,
    )
    val createdToken     = CreatedAccessToken(
      token   = token,
      details = AccessToken(
        id           = sampleAccessTokenId,
        name         = Some(sampleAccessTokenName),
        scopes       = Vector.empty,
        lastEight    = None,
        repositories = Vector.empty,
        createdAt    = None,
      ),
    )
    val hookUrls         = Vector(
      "https-userinfo"       -> s"https://bot:$secret@hooks.example/deliver",
      "https-query-password" -> s"https://bot:p?$secret@hooks.example/deliver",
      "https-hash-password"  -> s"https://bot:p#$secret@hooks.example/deliver",
      "https-token-query"    -> s"https://p?$secret@hooks.example/deliver",
      "relative-userinfo"    -> s"//bot:$secret@hooks.example/deliver",
      "relative-hash-pass"   -> s"//bot:p#$secret@hooks.example/deliver",
      "padded-https"         -> s"\u2003https://bot:$secret@hooks.example/deliver",
      "del-padded-https"     -> s"\u007fhttps://bot:$secret@hooks.example/deliver",
      "c1-padded-https"      -> s"\u0085https://bot:$secret@hooks.example/deliver",
      "nbsp-padded-https"    -> s"\u00a0https://bot:$secret@hooks.example/deliver",
      "nnbsp-padded-rel"     -> s"\u202f//bot:$secret@hooks.example/deliver",
      "bom-padded-https"     -> s"\ufeffhttps://bot:$secret@hooks.example/deliver",
      "ssh-userinfo"         -> s"ssh://git:$secret@hooks.example/deliver",
    )
    val remoteUrls       = Vector(
      "https-userinfo"       -> s"https://bot:$secret@codeberg.org/owner/repo.git",
      "https-query-password" -> s"https://bot:p?$secret@codeberg.org/owner/repo.git",
      "https-hash-password"  -> s"https://bot:p#$secret@codeberg.org/owner/repo.git",
      "https-pathless-query" -> s"https://bot:p?$secret@codeberg.org",
      "https-token-hash"     -> s"https://p#$secret@codeberg.org/owner/repo.git",
      "relative-userinfo"    -> s"//bot:$secret@codeberg.org/owner/repo.git",
      "git-https-token"      -> s"git+https://$secret@codeberg.org/owner/repo.git",
      "padded-https"         -> s"\u2003https://bot:$secret@codeberg.org/owner/repo.git",
      "del-padded-https"     -> s"\u007fhttps://bot:$secret@codeberg.org/owner/repo.git",
      "c1-padded-ssh"        -> s"\u0085ssh://git:$secret@codeberg.org/owner/repo.git",
      "nbsp-padded-https"    -> s"\u00a0https://bot:$secret@codeberg.org/owner/repo.git",
      "nnbsp-padded-rel"     -> s"\u202f//bot:$secret@codeberg.org/owner/repo.git",
      "bom-padded-https"     -> s"\ufeffhttps://bot:$secret@codeberg.org/owner/repo.git",
      "ssh-password"         -> s"ssh://git:$secret@codeberg.org/owner/repo.git",
      "ssh-query-password"   -> s"ssh://git:p?$secret@codeberg.org/owner/repo.git",
      "ssh-hash-password"    -> s"git+ssh://git:p#$secret@codeberg.org/owner/repo.git",
      "scp-password"         -> s"git:$secret@codeberg.org:owner/repo.git",
      "scp-hash-password"    -> s"git:p#$secret@codeberg.org:owner/repo.git",
      "scp-email-password"   -> s"alice@corp:$secret@codeberg.org:owner/repo.git",
    )
    val hookRenderings   = hookUrls.flatMap: (kind, url) =>
      val cfg = HookConfig.from(Map("url" -> url, "secret" -> secret, "authorization_header" -> secret))
      Vector(
        s"CreateHook($kind)" ->
          CreateHook
            .to(HookType.Forgejo, url, HookContentType.Json)
            .signedWith(hookSecret)
            .authorization(hookSecret)
            .toString,
        s"EditHook($kind)"   ->
          EditHook.Empty
            .configuredAs(cfg)
            .signedWith(hookSecret)
            .authorization(hookSecret)
            .toString,
        s"Webhook($kind)"    -> webhookWithUrl(url, cfg).toString,
      )
    val remoteRenderings = remoteUrls.flatMap: (kind, url) =>
      Vector(
        s"CreatePushMirror($kind)"       ->
          CreatePushMirror
            .to(url)
            .authenticatedAs("bot", remoteCredential)
            .toString,
        s"MigrateRepository($kind)"      ->
          MigrateRepository
            .from(url, sampleRepoName)
            .withLfsFrom(url)
            .authenticatedWith(remoteCredential)
            .toString,
        s"PushMirror($kind)"             -> pushMirrorWithUrl(url).toString,
        s"Repository.cloneUrl($kind)"    -> repositoryWithUrls(Some(url), None, None).toString,
        s"Repository.sshUrl($kind)"      -> repositoryWithUrls(None, Some(url), None).toString,
        s"Repository.originalUrl($kind)" -> repositoryWithUrls(None, None, Some(url)).toString,
        s"ContentEntry.Submodule($kind)" -> ContentEntry.Submodule(sampleSubmoduleMeta, Some(url)).toString,
      )
    Vector(
      "ApiToken.toString"                -> token.toString,
      "ApiToken interpolated"            -> s"$token",
      "ApiToken.redacted"                -> token.redacted,
      "Option[ApiToken]"                 -> Option(token).toString,
      "List[ApiToken]"                   -> List(token).toString,
      "Auth.Token"                       -> Auth.Token(token).toString,
      "CodebergConfig(token)"            -> CodebergConfig(Auth.Token(token)).toString,
      "CreatedAccessToken"               -> createdToken.toString,
      "Password.toString"                -> password.toString,
      "Password interpolated"            -> s"$password",
      "Password.redacted"                -> password.redacted,
      "Auth.Basic"                       -> Auth.Basic("someone", password).toString,
      "CodebergConfig(basic)"            -> CodebergConfig(Auth.Basic("someone", password)).toString,
      "Map[String, Password]"            -> Map("password" -> password).toString,
      "SecretValue.toString"             -> secretValue.toString,
      "SecretValue interpolated"         -> s"$secretValue",
      "SecretValue.redacted"             -> secretValue.redacted,
      "Option[SecretValue]"              -> Option(secretValue).toString,
      "List[SecretValue]"                -> List(secretValue).toString,
      "Map[String, SecretValue]"         -> Map("secret" -> secretValue).toString,
      "RunnerRegistrationToken.toString" -> runnerToken.toString,
      "RunnerRegistrationToken interp"   -> s"$runnerToken",
      "RunnerRegistrationToken.redacted" -> runnerToken.redacted,
      "Option[RunnerRegistrationToken]"  -> Option(runnerToken).toString,
      "RegisteredRunner"                 -> runner.toString,
      "RemoteCredential.toString"        -> remoteCredential.toString,
      "RemoteCredential interpolated"    -> s"$remoteCredential",
      "RemoteCredential.redacted"        -> remoteCredential.redacted,
      "Option[RemoteCredential]"         -> Option(remoteCredential).toString,
      "RemoteAuth.Token"                 -> RemoteAuth.Token(remoteCredential).toString,
      "RemoteAuth.Password"              -> RemoteAuth.Password("someone", remoteCredential).toString,
      "HookSecret.toString"              -> hookSecret.toString,
      "HookSecret interpolated"          -> s"$hookSecret",
      "HookSecret.redacted"              -> hookSecret.redacted,
      "Option[HookSecret]"               -> Option(hookSecret).toString,
      "Map[String, HookSecret]"          -> Map("hook" -> hookSecret).toString,
      "ClientSecret.toString"            -> clientSecret.toString,
      "ClientSecret interpolated"        -> s"$clientSecret",
      "ClientSecret.redacted"            -> clientSecret.redacted,
      "Option[ClientSecret]"             -> Option(clientSecret).toString,
      "OAuth2Application"                -> oauthApp.toString,
      "TeamInviteToken.toString"         -> teamInviteToken.toString,
      "TeamInviteToken interpolated"     -> s"$teamInviteToken",
      "TeamInviteToken.redacted"         -> teamInviteToken.redacted,
      "Option[TeamInviteToken]"          -> Option(teamInviteToken).toString,
      "TeamInvite"                       -> teamInvite.toString,
    ) ++ hookRenderings ++ remoteRenderings ++
      errorsAround(token).map((name, error) => s"CodebergError.$name.describe" -> error.describe)

  property("no rendering path this library has can emit the secret it was given".tag(Property)):
    forAll(secrets) { secret =>
      val leaked = renderings(secret).filter((_, rendered) => rendered.contains(secret))
      Prop
        .propBoolean(leaked.isEmpty)
        .label(s"the secret escaped through: ${leaked.map((name, _) => name).mkString(", ")}")
    }

  property("credential-free SSH and path-@ URLs remain visible across URL-redacting models".tag(Property)):
    val slugPart = Gen.nonEmptyListOf(Gen.oneOf(('a' to 'z') ++ ('0' to '9'))).map(_.mkString)
    forAll(slugPart, slugPart) { (org, repo) =>
      val pathAtUrl      = s"https://codeberg.org/@$org/$repo.git"
      val safeRemote     = Vector(
        pathAtUrl,
        s"ssh://git@codeberg.org/$org/$repo.git",
        s"git+ssh://git@codeberg.org/$org/$repo.git",
        s"git@codeberg.org:$org/$repo.git",
        s"git@codeberg.org:@$org/$repo.git",
        s"git@codeberg.org:$repo@v2.git",
        s"git@[::1]:@$org/$repo.git",
      )
      val hookVisible    = Vector(
        "CreateHook" -> CreateHook.to(HookType.Forgejo, pathAtUrl, HookContentType.Json).toString,
        "EditHook"   -> EditHook.Empty.configuredAs(HookConfig.of(pathAtUrl, HookContentType.Json)).toString,
        "Webhook"    -> webhookWithUrl(pathAtUrl, HookConfig.of(pathAtUrl, HookContentType.Json)).toString,
      ).forall((_, rendered) => rendered.contains(pathAtUrl))
      val remotesVisible = safeRemote.forall: safeUrl =>
        Vector(
          CreatePushMirror.to(safeUrl).toString,
          MigrateRepository.from(safeUrl, sampleRepoName).withLfsFrom(safeUrl).toString,
          pushMirrorWithUrl(safeUrl).toString,
          repositoryWithUrls(Some(safeUrl), Some(safeUrl), Some(safeUrl)).toString,
          ContentEntry.Submodule(sampleSubmoduleMeta, Some(safeUrl)).toString,
        ).forall(_.contains(safeUrl))
      Prop.propBoolean(hookVisible).label(s"path-@ url masked in hook model: $pathAtUrl") &&
      Prop.propBoolean(remotesVisible).label(s"safe remote masked for $org/$repo")
    }

  property("a credential renders as the mask and nothing else".tag(Property)):
    forAll(secrets) { secret =>
      (tokenOf(secret).toString ?= ApiToken.Redacted) &&
      (s"${tokenOf(secret)}" ?= ApiToken.Redacted) &&
      (passwordOf(secret).toString ?= Password.Redacted) &&
      (s"${passwordOf(secret)}" ?= Password.Redacted) &&
      (secretValueOf(secret).toString ?= SecretValue.Redacted) &&
      (s"${secretValueOf(secret)}" ?= SecretValue.Redacted) &&
      (runnerTokenOf(secret).toString ?= RunnerRegistrationToken.Redacted) &&
      (s"${runnerTokenOf(secret)}" ?= RunnerRegistrationToken.Redacted) &&
      (remoteCredentialOf(secret).toString ?= RemoteCredential.Redacted) &&
      (s"${remoteCredentialOf(secret)}" ?= RemoteCredential.Redacted) &&
      (hookSecretOf(secret).toString ?= HookSecret.Redacted) &&
      (s"${hookSecretOf(secret)}" ?= HookSecret.Redacted) &&
      (clientSecretOf(secret).toString ?= ClientSecret.Redacted) &&
      (s"${clientSecretOf(secret)}" ?= ClientSecret.Redacted) &&
      (teamInviteTokenOf(secret).toString ?= TeamInviteToken.Redacted) &&
      (s"${teamInviteTokenOf(secret)}" ?= TeamInviteToken.Redacted)
    }

  property("reveal is the only way to see the material".tag(Property)):
    forAll(secrets) { secret =>
      (tokenOf(secret).reveal ?= secret) &&
      (passwordOf(secret).reveal ?= secret) &&
      (secretValueOf(secret).reveal ?= secret) &&
      (runnerTokenOf(secret).reveal ?= secret) &&
      (remoteCredentialOf(secret).reveal ?= secret) &&
      (hookSecretOf(secret).reveal ?= secret) &&
      (clientSecretOf(secret).reveal ?= secret) &&
      (teamInviteTokenOf(secret).reveal ?= secret)
    }

  property("a token is accepted exactly when trimming leaves non-blank Latin-1 text free of control characters".tag(
    Property
  )):
    forAll(headerHostileText) { raw =>
      val trimmed  = raw.trim
      // A hard control is rejected on the raw value, so one that the trim would delete still counts.
      val accepted =
        !TrimmedText.hasHardControl(raw) &&
        !isUnicodeBlank(trimmed) &&
        !trimmed.exists(_.isControl) &&
        !trimmed.exists(_ > 0xFF)
      (ApiToken.from(raw).isRight ?= accepted).label(s"from '$raw'")
    }

  property("an accepted token reveals exactly the trimmed input".tag(Property)):
    forAll(headerHostileText) { raw =>
      ApiToken.from(raw) match
        case Left(_)      => Prop.passed
        case Right(token) => (token.reveal ?= raw.trim).label(s"from '$raw'")
    }

  property("a password is accepted exactly when it is non-empty and free of control characters".tag(Property)):
    forAll(PropertyBase.hostileText) { raw =>
      (Password.from(raw).isRight ?= (raw.nonEmpty && !raw.exists(_.isControl))).label(s"from '$raw'")
    }

  property("a basic username is accepted exactly when every username rule holds".tag(Property)):
    val password          = passwordOf("basic-username-property-secret")
    val usernameCandidate = Gen.frequency(
      2 -> PropertyBase.hostileText,
      2 -> headerHostileText,
      1 -> Gen.oneOf(
        "jörg",
        "  jörg\n",
        "user:pass",
        "\u2003",
        "\u3000",
        "\u00a0",
        "\u2007",
        "\u202f",
        " \u2003\u00a0\u202f\n"
      ),
    )
    forAll(usernameCandidate) { raw =>
      val trimmed  = raw.trim
      val accepted = !TrimmedText.hasHardControl(raw) &&
        !isUnicodeBlank(trimmed) &&
        !trimmed.contains(':') &&
        !trimmed.exists(_.isControl)
      val result   = Auth.basic(raw, password)
      val shape    = result match
        case Left(_)      => Prop.passed
        case Right(basic) => basic ?= Auth.Basic(trimmed, password)
      ((result.isRight ?= accepted) && shape).label(s"from '$raw'")
    }

  property("a password keeps the surrounding whitespace a token would have trimmed".tag(Property)):
    forAll(secrets, Gen.choose(0, 4), Gen.choose(0, 4)) { (secret, before, after) =>
      val padded = s"${" ".repeat(before)}$secret${" ".repeat(after)}"
      (Password.from(padded).map(_.reveal) ?= Right(padded)) &&
      (ApiToken.from(padded).map(_.reveal) ?= Right(secret))
    }

  property("permissive secrets accept any non-empty input verbatim including controls and whitespace".tag(Property)):
    forAll(PropertyBase.hostileText) { raw =>
      val sv = SecretValue.from(raw)
      val rc = RemoteCredential.from(raw)
      val hs = HookSecret.from(raw)
      (sv.isRight ?= raw.nonEmpty) &&
      (rc.isRight ?= raw.nonEmpty) &&
      (hs.isRight ?= raw.nonEmpty) &&
      sv.fold(_ => Prop.passed, _.reveal ?= raw) &&
      rc.fold(_ => Prop.passed, _.reveal ?= raw) &&
      hs.fold(_ => Prop.passed, _.reveal ?= raw)
    }

  property(
    "runner registration token is accepted exactly when trimming leaves non-blank text free of control characters".tag(
      Property
    )
  ):
    forAll(headerHostileText) { raw =>
      val trimmed  = raw.trim
      val accepted = !TrimmedText.hasHardControl(raw) && !isUnicodeBlank(trimmed) && !trimmed.exists(_.isControl)
      val parsed   = RunnerRegistrationToken.from(raw)
      (parsed.isRight ?= accepted).label(s"from '$raw'") &&
      parsed.fold(_ => Prop.passed, _.reveal ?= trimmed)
    }

  property("client secret accepts trimmed non-blank input without edge hard controls".tag(Property)):
    forAll(headerHostileText) { raw =>
      val trimmed  = raw.trim
      val accepted = !hasEdgeHardControl(raw) && !isUnicodeBlank(trimmed)
      val parsed   = ClientSecret.from(raw)
      (parsed.isRight ?= accepted).label(s"from '$raw'") &&
      parsed.fold(_ => Prop.passed, _.reveal ?= trimmed)
    }

  property(
    "team invite token is accepted exactly when trimming leaves non-blank text free of control characters".tag(Property)
  ):
    forAll(headerHostileText) { raw =>
      val trimmed  = raw.trim
      val accepted = !TrimmedText.hasHardControl(raw) && !isUnicodeBlank(trimmed) && !trimmed.exists(_.isControl)
      val parsed   = TeamInviteToken.from(raw)
      (parsed.isRight ?= accepted).label(s"from '$raw'") &&
      parsed.fold(_ => Prop.passed, _.reveal ?= trimmed)
    }

  property("trimmed credential tokens reject Unicode whitespace and space separators without echoing input".tag(
    Property
  )):
    val password     = passwordOf("unicode-blank-password")
    val unicodeBlank =
      for
        before <- PropertyBase.padding
        mid    <- Gen.nonEmptyListOf(Gen.oneOf(' ', '\u2003', '\u3000', '\u00a0', '\u2007', '\u202f')).map(_.mkString)
        after  <- PropertyBase.padding
      yield s"$before$mid$after"
    Prop.forAllNoShrink(unicodeBlank) { raw =>
      (ApiToken.from(raw) ?= Left(ValidationError("apiToken", "must not be blank"))) &&
      (Auth.basic(raw, password) ?= Left(ValidationError("username", "must not be blank"))) &&
      (RunnerRegistrationToken.from(raw) ?= Left(ValidationError("runnerRegistrationToken", "must not be blank"))) &&
      (ClientSecret.from(raw) ?= Left(ValidationError("clientSecret", "must not be blank"))) &&
      (TeamInviteToken.from(raw) ?= Left(ValidationError("teamInviteToken", "must not be blank")))
    }

  property("a rejected secret is never echoed in the message that rejected it".tag(Property)):
    forAll(secrets, PropertyBase.hardControl) { (secret, control) =>
      val hostile  = s"$control$secret"
      val messages = Vector(
        ApiToken.from(hostile).swap.toOption.map("apiToken" -> _),
        Password.from(hostile).swap.toOption.map("password" -> _),
        RunnerRegistrationToken.from(hostile).swap.toOption.map("runnerRegistrationToken" -> _),
        ClientSecret.from(hostile).swap.toOption.map("clientSecret" -> _),
        TeamInviteToken.from(hostile).swap.toOption.map("teamInviteToken" -> _),
      ).flatten
      (messages.size ?= 5).label("a leading hard control must be rejected by all five trimmed/control-checked types") &&
      Prop
        .propBoolean(messages.forall((_, error) => !error.message.contains(secret)))
        .label(s"messages were: ${messages.map((_, error) => error.message).mkString("; ")}")
    }

  property("credentials compare on their material and never across different credential types".tag(Property)):
    forAll(secrets, secrets, Gen.oneOf(true, false)) { (first, other, same) =>
      val second            = if same then first else other
      val firsts            = Vector[Any](
        tokenOf(first),
        passwordOf(first),
        secretValueOf(first),
        runnerTokenOf(first),
        remoteCredentialOf(first),
        hookSecretOf(first),
        clientSecretOf(first),
        teamInviteTokenOf(first),
      )
      val seconds           = Vector[Any](
        tokenOf(second),
        passwordOf(second),
        secretValueOf(second),
        runnerTokenOf(second),
        remoteCredentialOf(second),
        hookSecretOf(second),
        clientSecretOf(second),
        teamInviteTokenOf(second),
      )
      val sameTypeMatches   = firsts.zip(seconds).forall((a, b) => a.equals(b) == first.equals(second))
      val crossTypeDistinct =
        firsts.zipWithIndex.forall((a, i) => seconds.zipWithIndex.forall((b, j) => (i == j) || !a.equals(b)))
      val hashConsistent    =
        if first.equals(second) then firsts.zip(seconds).forall((a, b) => a.hashCode() == b.hashCode())
        else true

      Prop.propBoolean(sameTypeMatches).label("same-type equality did not match material equality") &&
      Prop.propBoolean(crossTypeDistinct).label("two distinct credential types compared equal") &&
      Prop.propBoolean(hashConsistent).label("equal credentials had different hashCodes")
    }
