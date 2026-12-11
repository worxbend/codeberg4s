package com.worxbend.codeberg4s.users.account

import com.worxbend.codeberg4s.client.WireDecode
import com.worxbend.codeberg4s.codec.Json
import com.worxbend.codeberg4s.core.Decode
import com.worxbend.codeberg4s.organizations.Team
import com.worxbend.codeberg4s.organizations.wire.TeamDto
import com.worxbend.codeberg4s.repositories.Repository
import com.worxbend.codeberg4s.repositories.wire.RepositoryDto
import com.worxbend.codeberg4s.users.account.wire.{EmailDto, OAuth2ApplicationDto, UserSettingsDto}

/** Every response shape the five API classes of this package can receive, decoded once and shared.
  *
  * The instances are stateless and immutable, so they are built as `val`s rather than per call, exactly as
  * [[com.worxbend.codeberg4s.repositories.RepositoryDecoders]] does.
  *
  * ==Most of these read someone else's model, on purpose==
  *
  * `/user/repos` answers the same `Repository` as the repository-scoped routes and `/user/teams` answers `Team`. Only
  * the path differs, so this object reaches for the existing DTOs rather than defining a second set — `docs/LEDGER.md`
  * treats a fork of a shared model as a review-blocking defect, and two decoders for one payload would drift the first
  * time Forgejo added a field. Three groups go one step further and are decoded by an object every surface shares, so
  * they appear nowhere below: `/user/hooks` by [[com.worxbend.codeberg4s.repositories.hooks.WebhookDecoders]],
  * `/user/quota` by [[com.worxbend.codeberg4s.quota.QuotaDecoders]], and the `/user/actions` runner, variable, job and
  * registration payloads by [[com.worxbend.codeberg4s.repositories.actions.ActionDecoders]].
  *
  * The shapes that genuinely are new to this group — an OAuth2 application, an email address and the account's settings
  * — live in [[com.worxbend.codeberg4s.users.account.wire]].
  */
private[account] object UserAccountDecoders:

  /** One OAuth2 application. Treat reads as sensitive too: an untrusted response may carry `client_secret`. */
  val application: Decode[OAuth2Application] =
    Decode.sensitive(WireDecode.single(Json.decoder[OAuth2ApplicationDto])(_.toDomain))

  /** The same object as [[application]], from the responses that '''do''' carry `client_secret`.
    *
    * Those are the `201` of a registration and the `200` of an update — the spec does not say whether an update
    * re-issues the secret, so this treats it as though it does, which is the safe direction to be wrong in. Marked
    * [[com.worxbend.codeberg4s.core.Decode.sensitive]], so a payload that does not decode reports
    * [[com.worxbend.codeberg4s.core.ApiPipeline.redactedSnippet]] rather than an excerpt containing the one copy of
    * that credential.
    */
  val issuedApplication: Decode[OAuth2Application] =
    application

  /** A bare array of OAuth2 applications, with credential-bearing diagnostics withheld as for [[application]]. */
  val applications: Decode[Vector[OAuth2Application]] =
    Decode.sensitive(WireDecode.vector(Json.decoder[Vector[OAuth2ApplicationDto]]))

  /** A bare array of email objects, which is what both the listing and the `201` of an add return. */
  val emails: Decode[Vector[Email]] =
    WireDecode.vector(Json.decoder[Vector[EmailDto]])

  /** The account's settings object, returned by both the read and the update. */
  val settings: Decode[UserSettings] =
    WireDecode.single(Json.decoder[UserSettingsDto])(_.toDomain)

  /** One repository object, as the creation returns it. */
  val repository: Decode[Repository] =
    WireDecode.single(Json.decoder[RepositoryDto])(_.toDomain)

  /** A bare array of repository objects, as the account's repository listing returns it. */
  val repositories: Decode[Vector[Repository]] =
    WireDecode.vector(Json.decoder[Vector[RepositoryDto]])

  /** A bare array of team objects, as the account's team listing returns it. */
  val teams: Decode[Vector[Team]] =
    WireDecode.vector(Json.decoder[Vector[TeamDto]])
