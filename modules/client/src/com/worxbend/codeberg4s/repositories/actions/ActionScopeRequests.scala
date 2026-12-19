package com.worxbend.codeberg4s.repositories.actions

import com.worxbend.codeberg4s.HttpMethod
import com.worxbend.codeberg4s.codec.PagingQuery
import com.worxbend.codeberg4s.core.CodebergRequest
import com.worxbend.codeberg4s.paging.PageParams
import com.worxbend.codeberg4s.repositories.actions.wire.{
  ActionQueries,
  RegisterRunnerOptionDto,
  SecretOptionDto,
  VariableOptionDto
}

/** The runner, secret and variable requests that '''every''' Actions surface sends, built once and shared.
  *
  * Like [[ActionDecoders]] and [[ActionRetries]], this exists because the repository, organisation and user groups wrap
  * the same endpoints under different path prefixes, and a request shape held in three copies can drift one copy at a
  * time. Each function takes the caller's operation id and its scope's `actions` prefix —
  * `/repos/{owner}/{repo}/actions`, `/orgs/{org}/actions` or `/user/actions` — and fixes everything below it: the HTTP
  * method, the path segments, the query and the body.
  *
  * Declared `private[codeberg4s]`: it is shared machinery for the groups that wrap these endpoints, not part of the
  * published API.
  */
private[codeberg4s] object ActionScopeRequests:

  def runners(op: String, actions: List[String], visibility: RunnerVisibility, params: PageParams): CodebergRequest =
    CodebergRequest.read(op, runnersPath(actions), ActionQueries.runners(visibility) ++ PagingQuery.window(params))

  def runner(op: String, actions: List[String], id: RunnerId): CodebergRequest =
    CodebergRequest.read(op, runnersPath(actions) :+ id.value, Nil)

  def registerRunner(op: String, actions: List[String], command: RegisterRunner): CodebergRequest =
    CodebergRequest.write(op, HttpMethod.Post, runnersPath(actions), RegisterRunnerOptionDto.render(command))

  def deleteRunner(op: String, actions: List[String], id: RunnerId): CodebergRequest =
    CodebergRequest.remove(op, runnersPath(actions) :+ id.value)

  def runnerJobs(op: String, actions: List[String], labels: Vector[RunnerLabel]): CodebergRequest =
    CodebergRequest.read(op, runnersPath(actions) :+ "jobs", ActionQueries.runnerJobs(labels))

  def secrets(op: String, actions: List[String], params: PageParams): CodebergRequest =
    CodebergRequest.read(op, secretsPath(actions), PagingQuery.window(params))

  def setSecret(op: String, actions: List[String], secret: SecretName, value: SecretValue): CodebergRequest =
    CodebergRequest.write(op, HttpMethod.Put, secretsPath(actions) :+ secret.value, SecretOptionDto.render(value))

  def deleteSecret(op: String, actions: List[String], secret: SecretName): CodebergRequest =
    CodebergRequest.remove(op, secretsPath(actions) :+ secret.value)

  def variables(op: String, actions: List[String], params: PageParams): CodebergRequest =
    CodebergRequest.read(op, variablesPath(actions), PagingQuery.window(params))

  def variable(op: String, actions: List[String], name: VariableName): CodebergRequest =
    CodebergRequest.read(op, variablesPath(actions) :+ name.value, Nil)

  def createVariable(op: String, actions: List[String], name: VariableName, command: CreateVariable): CodebergRequest =
    CodebergRequest.write(
      op,
      HttpMethod.Post,
      variablesPath(actions) :+ name.value,
      VariableOptionDto.renderCreate(command)
    )

  def updateVariable(op: String, actions: List[String], name: VariableName, command: UpdateVariable): CodebergRequest =
    CodebergRequest.write(
      op,
      HttpMethod.Put,
      variablesPath(actions) :+ name.value,
      VariableOptionDto.renderUpdate(command)
    )

  def deleteVariable(op: String, actions: List[String], name: VariableName): CodebergRequest =
    CodebergRequest.remove(op, variablesPath(actions) :+ name.value)

  private def runnersPath(actions: List[String]): List[String] = actions :+ "runners"

  private def secretsPath(actions: List[String]): List[String] = actions :+ "secrets"

  private def variablesPath(actions: List[String]): List[String] = actions :+ "variables"
