package com.worxbend.codeberg4s.issues

import com.worxbend.codeberg4s.HttpMethod
import com.worxbend.codeberg4s.core.CodebergRequest
import com.worxbend.codeberg4s.core.CodebergRequest.{read, remove, write}
import com.worxbend.codeberg4s.issues.wire.{CreateLabelOptionDto, EditLabelOptionDto}

/** The label CRUD requests that repository and organisation label APIs share.
  *
  * Each function takes the caller's operation id and its scope's `labels` path prefix (`/repos/{owner}/{repo}/labels`
  * or `/orgs/{org}/labels`) and fixes the HTTP method, path segments and rendered body in one place.
  */
private[codeberg4s] object LabelScopeRequests:

  /** The path segment under which a repository, issue or organisation exposes its labels. */
  val LabelsSegment: String = "labels"

  /** Appends the label identifier segment to a `labels` collection path. */
  def labelPath(labelsPath: List[String], id: LabelId): List[String] =
    labelsPath :+ id.value.toString

  def get(op: String, labelsPath: List[String], id: LabelId): CodebergRequest =
    read(op, labelPath(labelsPath, id), Nil)

  def create(op: String, labelsPath: List[String], command: CreateLabel): CodebergRequest =
    write(op, HttpMethod.Post, labelsPath, CreateLabelOptionDto.render(command))

  def edit(op: String, labelsPath: List[String], id: LabelId, command: EditLabel): CodebergRequest =
    write(op, HttpMethod.Patch, labelPath(labelsPath, id), EditLabelOptionDto.render(command))

  def delete(op: String, labelsPath: List[String], id: LabelId): CodebergRequest =
    remove(op, labelPath(labelsPath, id))
