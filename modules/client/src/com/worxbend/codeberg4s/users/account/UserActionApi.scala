package com.worxbend.codeberg4s.users.account

import com.worxbend.codeberg4s.CodebergError
import com.worxbend.codeberg4s.core.{ApiPipeline, Exec}
import com.worxbend.codeberg4s.paging.{Page, PageParams}
import com.worxbend.codeberg4s.repositories.actions.{
  ActionRunJob,
  ActionRunner,
  ActionScopeRequests,
  ActionSecret,
  ActionVariable,
  CreateVariable,
  RegisterRunner,
  RegisteredRunner,
  RunnerId,
  RunnerLabel,
  RunnerVisibility,
  SecretName,
  SecretValue,
  UpdateVariable,
  VariableName
}

import scala.concurrent.Future

/** The authenticated account's own Actions configuration: its runners, its secrets and its variables.
  *
  * Reached as `client.users.actions`. Both error rails are here (ADR-0005): the methods on this class fail the `Future`
  * with [[com.worxbend.codeberg4s.CodebergException]], and the same operations on [[UserActionApi.attempt]] return
  * library failures as an `Either` instead; defects and lifecycle failures still fail the `Future`, see
  * [[com.worxbend.codeberg4s.CodebergClient]]. The typed rail is derived from this one by
  * [[com.worxbend.codeberg4s.core.Exec.attempt]], so the two cannot disagree about what an operation does.
  *
  * ==This is the repository Actions surface, scoped to an account==
  *
  * `/user/actions` answers the same models as its `/repos/{owner}/{repo}/actions` twin — an `ActionRunner` is an
  * `ActionRunner`, a `Secret` is a `Secret` — so this class reuses
  * [[com.worxbend.codeberg4s.repositories.actions.ActionRunner]],
  * [[com.worxbend.codeberg4s.repositories.actions.ActionVariable]],
  * [[com.worxbend.codeberg4s.repositories.actions.SecretValue]] and the rest rather than defining twins of them. Only
  * the path differs. What a runner or a variable '''means''' does differ: one registered here belongs to the account
  * and is inherited by every repository it owns, which is why deleting one is a much larger act than deleting a
  * repository's own.
  *
  * Secret names and timestamps are listed by [[secrets]] (`GET /user/actions/secrets`); secret values are write-only
  * and never returned.
  *
  * ==Evidence==
  *
  * '''Every payload this class reads is derived from `spec/swagger.v1.json`, not from a captured response.''' The
  * harvest behind `modules/codec/test/resources/golden` was anonymous and every endpoint here requires a token, so no
  * fixture exists for any of them; see [[com.worxbend.codeberg4s.repositories.actions.RepositoryActionApi]], whose
  * models these are.
  *
  * ==Failures==
  *
  * Every operation here can produce the same four remote failures, so they are stated once rather than repeated on each
  * method; the per-method Scaladoc adds only what is specific to that endpoint.
  *
  *   - [[com.worxbend.codeberg4s.CodebergError.Api]] with status `401` when no credentials were configured or the token
  *     was rejected — every path in this group is `/user/…` and has no anonymous reading — `403` when the token lacks
  *     the scope or the instance has Actions disabled, and `404` when the named runner, secret or variable does not
  *     exist. `422` '''and''' `400` both mean the request was rejected as invalid; `docs/HAZARDS.md` §4 records Forgejo
  *     using `400` where a reader would expect `422`.
  *   - [[com.worxbend.codeberg4s.CodebergError.Transport]] when nothing reached the instance.
  *   - [[com.worxbend.codeberg4s.CodebergError.DecodingFailed]] when a `2xx` payload did not match the model; `path`
  *     names the offending field on ordinary reads, and is `$` with a fixed placeholder reason and
  *     [[com.worxbend.codeberg4s.core.ApiPipeline.redactedSnippet]] on [[registerRunner]], whose decoder is
  *     [[com.worxbend.codeberg4s.core.Decode.sensitive]].
  *   - [[com.worxbend.codeberg4s.CodebergError.RetriesExhausted]] when a retryable failure outlived the policy.
  *
  * For the two sensitive operations in this group — [[registerRunner]] and [[setSecret]] —
  * [[com.worxbend.codeberg4s.core.ApiPipeline]] also withholds non-2xx server error fields
  * ([[com.worxbend.codeberg4s.ApiErrorBody.Empty]]), transport cause details, and
  * [[com.worxbend.codeberg4s.CallContext.requestId]] (status, operation, timing, and withheld byte count remain).
  *
  * [[com.worxbend.codeberg4s.CodebergError.Validation]] is '''not''' produced by any operation here. Every argument is
  * an already-validated type, so a value that would forge a path or a query parameter is rejected by its own smart
  * constructor before a client is ever involved.
  *
  * ==Retries==
  *
  * Reads use [[com.worxbend.codeberg4s.core.RetryEligibility.IdempotentOnly]]. Writes are decided per endpoint and each
  * decision is justified where it is made:
  *
  *   - every `POST` ([[registerRunner]], [[createVariable]]) uses
  *     [[com.worxbend.codeberg4s.core.RetryEligibility.Never]], because Forgejo offers no idempotency key;
  *   - [[deleteRunner]] and [[setSecret]] use [[com.worxbend.codeberg4s.core.RetryEligibility.AlwaysRetry]] (runner ids
  *     are never reused, and [[setSecret]] sets a named resource to a stated value);
  *   - [[deleteSecret]] and [[deleteVariable]] use [[com.worxbend.codeberg4s.core.RetryEligibility.Never]] (via
  *     `ActionRetries.deleteByName`), because reusable names risk deleting a resource recreated in between;
  *   - [[updateVariable]] decides per call via `ActionRetries.updateVariable`: retried for a plain value change, and
  *     [[com.worxbend.codeberg4s.core.RetryEligibility.Never]] when renaming.
  *
  * ==Secrets==
  *
  * A secret's value goes in and never comes out. [[setSecret]] takes a
  * [[com.worxbend.codeberg4s.repositories.actions.SecretValue]], which masks itself in every rendering path, and
  * [[secrets]] returns only [[com.worxbend.codeberg4s.repositories.actions.ActionSecret]] metadata (name and creation
  * timestamp).
  *
  * @param pipeline
  *   the shared request pipeline; the only thing here that reaches the network
  */
final class UserActionApi private[codeberg4s] (pipeline: ApiPipeline[Future])(using exec: Exec[Future]):

  /** The same operations, with failures as values instead of as a failed `Future`. */
  val attempt: UserActionApi.Attempt = UserActionApi.Attempt(this)

  // --- runners --------------------------------------------------------------

  /** Lists the runners the account can dispatch to — `GET /user/actions/runners`.
    *
    * '''Paging.''' Ends where the response's `Link` header says it ends, never where a short page suggests it does —
    * Forgejo clamps `limit` to its own maximum while echoing the requested value (`docs/HAZARDS.md` §5). A page past
    * the end is `200` with `[]`, not a `404`.
    *
    * '''Failures.''' The group contract above.
    *
    * @param visibility
    *   whether to include runners inherited from the instance, or only the account's own — see
    *   [[com.worxbend.codeberg4s.repositories.actions.RunnerVisibility]] for why this is not a `Boolean`
    */
  def runners(visibility: RunnerVisibility, params: PageParams): Future[Page[ActionRunner]] =
    ActionScopeRequests.runners(
      pipeline,
      UserActionApi.ListRunnersOperation,
      UserActionApi.actionsPath,
      visibility,
      params,
    )

  /** Reads one of the account's runners — `GET /user/actions/runners/{runner_id}`.
    *
    * '''Failures.''' The group contract above.
    */
  def runner(id: RunnerId): Future[ActionRunner] =
    ActionScopeRequests.runner(pipeline, UserActionApi.GetRunnerOperation, UserActionApi.actionsPath, id)

  /** Registers a runner against the account — `POST /user/actions/runners`.
    *
    * '''Never retried.''' Runner names are explicitly not unique, so a repeat registers a second runner and issues a
    * second token. A transport failure therefore leaves the caller genuinely unsure whether a runner exists, which is
    * the honest state of affairs and better than two — [[runners]] resolves it.
    *
    * '''The result carries a credential.''' [[com.worxbend.codeberg4s.repositories.actions.RegisteredRunner.token]] is
    * what the runner binary authenticates with; it masks itself in every rendering path, but it is still a secret that
    * has to reach exactly one machine.
    *
    * '''An account-level runner is inherited.''' Every repository the account owns can dispatch to it, so this is a
    * broader grant than registering the same machine against one repository.
    *
    * '''Failures.''' The group contract above, with sensitive diagnostic withholding: because the decoder is
    * [[com.worxbend.codeberg4s.core.Decode.sensitive]], [[com.worxbend.codeberg4s.core.ApiPipeline]] withholds
    * `DecodingFailed` excerpts/paths/reasons, non-2xx server error fields, transport details, and
    * [[com.worxbend.codeberg4s.CallContext.requestId]].
    */
  def registerRunner(command: RegisterRunner): Future[RegisteredRunner] =
    ActionScopeRequests.registerRunner(
      pipeline,
      UserActionApi.RegisterRunnerOperation,
      UserActionApi.actionsPath,
      command,
    )

  /** Deletes one of the account's runners — `DELETE /user/actions/runners/{runner_id}`.
    *
    * '''Retried''', because the request names one instance-wide identifier the server never reuses — a runner id is a
    * database row id — so the end state after any number of attempts is the one attempt would have produced, and
    * nothing is created. The one cost a caller has to know: if the first attempt succeeded and its response was lost,
    * the retry addresses something that no longer exists and answers `404`. A `404` from a delete therefore means "it
    * is gone", not necessarily "it was never there".
    *
    * '''Answers `204`.''' Nothing comes back.
    *
    * '''Failures.''' The group contract above.
    */
  def deleteRunner(id: RunnerId): Future[Unit] =
    ActionScopeRequests.deleteRunner(pipeline, UserActionApi.DeleteRunnerOperation, UserActionApi.actionsPath, id)

  /** Finds the account's jobs waiting for a runner with the given labels — `GET /user/actions/runners/jobs`.
    *
    * '''Not paged, and that is the endpoint's decision.''' The spec declares no `page` or `limit` for this operation,
    * so the whole result arrives at once and it is a `Vector` rather than a [[com.worxbend.codeberg4s.paging.Page]] — a
    * page reporting a window nobody chose would be a lie about what was requested.
    *
    * '''Labels are comma-joined into one parameter''', which is the encoding Forgejo declares and which has no escape.
    * That is why the elements are [[com.worxbend.codeberg4s.repositories.actions.RunnerLabel]], which rejects a comma
    * at construction. An empty vector sends no filter and asks for every job.
    *
    * '''Failures.''' The group contract above.
    */
  def searchRunnerJobs(labels: Vector[RunnerLabel]): Future[Vector[ActionRunJob]] =
    ActionScopeRequests.runnerJobs(
      pipeline,
      UserActionApi.SearchRunnerJobsOperation,
      UserActionApi.actionsPath,
      labels,
    )

  // --- secrets --------------------------------------------------------------

  /** Lists the account's Actions secrets (names and timestamps only, never values) — `GET /user/actions/secrets`.
    *
    * '''Paging.''' Ends where the response's `Link` header says it ends; a page past the end is `200` with `[]`.
    *
    * '''Failures.''' The group contract above.
    */
  def secrets(params: PageParams): Future[Page[ActionSecret]] =
    ActionScopeRequests.secrets(pipeline, UserActionApi.ListSecretsOperation, UserActionApi.actionsPath, params)

  /** Creates or replaces one of the account's secrets — `PUT /user/actions/secrets/{secretname}`.
    *
    * '''One method for both, because the API has one endpoint for both.''' Forgejo answers `201` when the secret was
    * created and `204` when it was replaced, and both are success as far as
    * [[com.worxbend.codeberg4s.core.StatusMapping]] is concerned. Neither carries a body, so there is nothing to return
    * and — since [[secrets]] lists only names and creation timestamps, never values — no way to tell whether a secret
    * was created or replaced from this response alone.
    *
    * '''Retried''', because the call is an assignment: it names one secret and states the value it should hold, so
    * applying it twice leaves the account exactly as applying it once would and creates nothing. A secret name is
    * reusable, so a retry after a lost success may be assigning to a secret that was deleted and recreated in between —
    * and the end state is still the one the caller asked for, which is what makes this different from a delete.
    *
    * '''The value is written down exactly once''', in
    * [[com.worxbend.codeberg4s.repositories.actions.wire.SecretOptionDto]], and reaches nothing but the request bytes.
    *
    * '''Failures.''' The group contract above, with sensitive diagnostic withholding: because the request carries a
    * secret value, [[com.worxbend.codeberg4s.core.ApiPipeline]] withholds non-2xx server error fields, transport
    * details, and [[com.worxbend.codeberg4s.CallContext.requestId]]. A `400` means Forgejo rejected the name — it
    * refuses one starting with a digit and one using a reserved `GITHUB_` or `GITEA_` prefix.
    */
  def setSecret(secret: SecretName, value: SecretValue): Future[Unit] =
    ActionScopeRequests.setSecret(pipeline, UserActionApi.SetSecretOperation, UserActionApi.actionsPath, secret, value)

  /** Deletes one of the account's secrets — `DELETE /user/actions/secrets/{secretname}`.
    *
    * '''Never retried''', and this is the decision that differs from [[setSecret]]. What the request names is a
    * '''reusable''' name, not an identifier the server never hands out again: if the first attempt succeeded, its
    * response was lost, and the same name was set again in between, the retry deletes a secret the caller never asked
    * to delete — and a secret that is gone cannot be read back to notice. An assignment survives that race because it
    * ends in the requested state; a deletion does not, so this library will not repeat it. A caller who knows no one
    * else writes their secrets can re-issue the call themselves.
    *
    * '''Answers `204`.'''
    *
    * '''Failures.''' The group contract above.
    */
  def deleteSecret(secret: SecretName): Future[Unit] =
    ActionScopeRequests.deleteSecret(pipeline, UserActionApi.DeleteSecretOperation, UserActionApi.actionsPath, secret)

  // --- variables ------------------------------------------------------------

  /** Lists the account's variables — `GET /user/actions/variables`.
    *
    * '''Values included''', unlike a secret — a variable is configuration, not a credential. See
    * [[com.worxbend.codeberg4s.repositories.actions.ActionVariable]], and note that an account-level variable is
    * readable by every workflow in every repository the account owns.
    *
    * '''Paging.''' As [[runners]].
    *
    * '''Failures.''' The group contract above.
    */
  def variables(params: PageParams): Future[Page[ActionVariable]] =
    ActionScopeRequests.variables(pipeline, UserActionApi.ListVariablesOperation, UserActionApi.actionsPath, params)

  /** Reads one of the account's variables — `GET /user/actions/variables/{variablename}`.
    *
    * '''Failures.''' The group contract above.
    */
  def variable(name: VariableName): Future[ActionVariable] =
    ActionScopeRequests.variable(pipeline, UserActionApi.GetVariableOperation, UserActionApi.actionsPath, name)

  /** Creates one of the account's variables — `POST /user/actions/variables/{variablename}`.
    *
    * '''Never retried''', because it is a `POST` and this library never repeats one. The practical effect of a repeat
    * would be a `400` rather than a duplicate — the name is a path segment, so there is only ever one variable under it
    * — but that is Forgejo's behaviour to change, not a promise this library makes on its behalf. [[updateVariable]] is
    * the call that is safe to repeat.
    *
    * '''Answers `201` or `204`, with no body either way''', so there is nothing to return; [[variable]] reads back what
    * was stored.
    *
    * '''Failures.''' The group contract above. A `400` is what an already-existing name produces.
    */
  def createVariable(name: VariableName, command: CreateVariable): Future[Unit] =
    ActionScopeRequests.createVariable(
      pipeline,
      UserActionApi.CreateVariableOperation,
      UserActionApi.actionsPath,
      name,
      command,
    )

  /** Updates one of the account's variables, optionally moving it to a new name —
    * `PUT /user/actions/variables/{variablename}`.
    *
    * '''Whether this is retried depends on the command, and that is deliberate.''' Setting an existing name to a stated
    * value is an assignment and is retried, on the same argument [[setSecret]] gives. A command carrying
    * [[com.worxbend.codeberg4s.repositories.actions.UpdateVariable.renamedTo]] is '''not''': the first attempt moves
    * the variable, and a repeat addresses a name that no longer exists. Choosing per call rather than per endpoint is
    * the only way to be right about both.
    *
    * '''Answers `201` or `204`, with no body either way'''; [[variable]] reads back what was stored, at the new name if
    * the command moved it.
    *
    * '''Failures.''' The group contract above. A `404` means the variable does not exist — this endpoint updates, it
    * does not create.
    */
  def updateVariable(name: VariableName, command: UpdateVariable): Future[Unit] =
    ActionScopeRequests.updateVariable(
      pipeline,
      UserActionApi.UpdateVariableOperation,
      UserActionApi.actionsPath,
      name,
      command,
    )

  /** Deletes one of the account's variables — `DELETE /user/actions/variables/{variablename}`.
    *
    * '''Never retried''', for the reason [[deleteSecret]] gives: the name is reusable, so a retry after a lost success
    * can destroy a variable that was recreated in between. Unlike a secret, a variable can at least be read back —
    * [[variable]] and [[variables]] are how a caller resolves the uncertainty a transport failure leaves.
    *
    * '''Answers `201` or `204`''', which is what the spec declares for a deletion; both are success.
    *
    * '''Failures.''' The group contract above.
    */
  def deleteVariable(name: VariableName): Future[Unit] =
    ActionScopeRequests.deleteVariable(pipeline, UserActionApi.DeleteVariableOperation, UserActionApi.actionsPath, name)

/** The requests this group issues, its operation ids, and its typed rail. */
object UserActionApi:

  /** The stable operation id of [[UserActionApi.runners]]. Safe to alert on. */
  val ListRunnersOperation: String = "users.account.actions.runners.list"

  /** The stable operation id of the single-runner read on [[UserActionApi]]. */
  val GetRunnerOperation: String = "users.account.actions.runners.get"

  /** The stable operation id of [[UserActionApi.registerRunner]]. */
  val RegisterRunnerOperation: String = "users.account.actions.runners.register"

  /** The stable operation id of [[UserActionApi.deleteRunner]]. */
  val DeleteRunnerOperation: String = "users.account.actions.runners.delete"

  /** The stable operation id of [[UserActionApi.searchRunnerJobs]]. */
  val SearchRunnerJobsOperation: String = "users.account.actions.runners.jobs.search"

  /** The stable operation id of [[UserActionApi.secrets]]. */
  val ListSecretsOperation: String = "users.account.actions.secrets.list"

  /** The stable operation id of [[UserActionApi.setSecret]]. */
  val SetSecretOperation: String = "users.account.actions.secrets.set"

  /** The stable operation id of [[UserActionApi.deleteSecret]]. */
  val DeleteSecretOperation: String = "users.account.actions.secrets.delete"

  /** The stable operation id of [[UserActionApi.variables]]. */
  val ListVariablesOperation: String = "users.account.actions.variables.list"

  /** The stable operation id of the single-variable read on [[UserActionApi]]. */
  val GetVariableOperation: String = "users.account.actions.variables.get"

  /** The stable operation id of [[UserActionApi.createVariable]]. */
  val CreateVariableOperation: String = "users.account.actions.variables.create"

  /** The stable operation id of [[UserActionApi.updateVariable]]. */
  val UpdateVariableOperation: String = "users.account.actions.variables.update"

  /** The stable operation id of [[UserActionApi.deleteVariable]]. */
  val DeleteVariableOperation: String = "users.account.actions.variables.delete"

  /** The typed rail of [[UserActionApi]]: every operation, with [[com.worxbend.codeberg4s.CodebergError]] as a value.
    *
    * Obtained as `client.users.actions.attempt`. Each method is the convenience-rail method with its failure channel
    * materialised and nothing else, so an operation exists on exactly one of the rails only if it is missing from both.
    */
  final class Attempt private[codeberg4s] (rail: UserActionApi)(using exec: Exec[Future]):

    /** [[UserActionApi.runners]] with its failure as a value. */
    def runners(
        visibility: RunnerVisibility,
        params: PageParams,
    ): Future[Either[CodebergError, Page[ActionRunner]]] =
      exec.attempt(rail.runners(visibility, params))

    /** The single-runner read on [[UserActionApi]], with its failure as a value. */
    def runner(id: RunnerId): Future[Either[CodebergError, ActionRunner]] =
      exec.attempt(rail.runner(id))

    /** [[UserActionApi.registerRunner]] with its failure as a value. */
    def registerRunner(command: RegisterRunner): Future[Either[CodebergError, RegisteredRunner]] =
      exec.attempt(rail.registerRunner(command))

    /** [[UserActionApi.deleteRunner]] with its failure as a value. */
    def deleteRunner(id: RunnerId): Future[Either[CodebergError, Unit]] =
      exec.attempt(rail.deleteRunner(id))

    /** [[UserActionApi.searchRunnerJobs]] with its failure as a value. */
    def searchRunnerJobs(labels: Vector[RunnerLabel]): Future[Either[CodebergError, Vector[ActionRunJob]]] =
      exec.attempt(rail.searchRunnerJobs(labels))

    /** [[UserActionApi.secrets]] with its failure as a value. */
    def secrets(params: PageParams): Future[Either[CodebergError, Page[ActionSecret]]] =
      exec.attempt(rail.secrets(params))

    /** [[UserActionApi.setSecret]] with its failure as a value. */
    def setSecret(secret: SecretName, value: SecretValue): Future[Either[CodebergError, Unit]] =
      exec.attempt(rail.setSecret(secret, value))

    /** [[UserActionApi.deleteSecret]] with its failure as a value. */
    def deleteSecret(secret: SecretName): Future[Either[CodebergError, Unit]] =
      exec.attempt(rail.deleteSecret(secret))

    /** [[UserActionApi.variables]] with its failure as a value. */
    def variables(params: PageParams): Future[Either[CodebergError, Page[ActionVariable]]] =
      exec.attempt(rail.variables(params))

    /** The single-variable read on [[UserActionApi]], with its failure as a value. */
    def variable(name: VariableName): Future[Either[CodebergError, ActionVariable]] =
      exec.attempt(rail.variable(name))

    /** [[UserActionApi.createVariable]] with its failure as a value. */
    def createVariable(name: VariableName, command: CreateVariable): Future[Either[CodebergError, Unit]] =
      exec.attempt(rail.createVariable(name, command))

    /** [[UserActionApi.updateVariable]] with its failure as a value. */
    def updateVariable(name: VariableName, command: UpdateVariable): Future[Either[CodebergError, Unit]] =
      exec.attempt(rail.updateVariable(name, command))

    /** [[UserActionApi.deleteVariable]] with its failure as a value. */
    def deleteVariable(name: VariableName): Future[Either[CodebergError, Unit]] =
      exec.attempt(rail.deleteVariable(name))

  /** Binary-compatibility forwarder retained for 0.1.1 callers; delegates to
    * [[com.worxbend.codeberg4s.repositories.actions.ActionRetries.updateVariable]].
    */
  private[account] def updateVariableEligibility(
      command: UpdateVariable
  ): com.worxbend.codeberg4s.core.RetryEligibility =
    com.worxbend.codeberg4s.repositories.actions.ActionRetries.updateVariable(command)

  private val actionsPath: List[String] = AccountRequests.path("actions")
