package com.worxbend.codeberg4s.issues.wire

import com.worxbend.codeberg4s.codec.{Json, JsonValue, Timestamps, WireValues}
import com.worxbend.codeberg4s.issues.{CreateMilestone, EditMilestone, IssueStateChange}

import scala.collection.immutable.VectorBuilder

import java.time.Instant

/** Forgejo's `CreateMilestoneOption` and `EditMilestoneOption` request models — the bodies of
  * `POST /repos/{owner}/{repo}/milestones` and `PATCH /repos/{owner}/{repo}/milestones/{id}`.
  *
  * An object rather than a case class, for the reason [[CreateIssueOptionDto]] gives. Derived from
  * `spec/swagger.v1.json`; no golden capture of either request exists.
  *
  * The two models declare the same four properties, which is why one file renders both. They differ only in how the
  * spec types `state` — an `enum` on create, a bare string on edit — and both accept the two words
  * [[com.worxbend.codeberg4s.issues.IssueStateChange]] emits, so nothing here has to know the difference.
  *
  * ==What is not emitted==
  *
  * On a create, `title` is always sent and everything else only when the caller set it, so the instance's own defaults
  * survive. On an edit, '''nothing''' is unconditional: that is the contract of a `PATCH`, and it is why an
  * [[com.worxbend.codeberg4s.issues.EditMilestone.Empty]] renders as `{}` rather than as a request that blanks the
  * milestone.
  */
private[codeberg4s] object MilestoneOptionDto:

  // The four wire keys both renderers write; only the Option shape around them differs.
  private val TitleKey: String       = "title"
  private val DescriptionKey: String = "description"
  private val DueOnKey: String       = "due_on"
  private val StateKey: String       = "state"

  /** Renders `command` as the JSON body to `POST`. */
  def renderCreate(command: CreateMilestone): String =
    renderFields(Some(command.title), command.description, command.dueOn, command.state)

  /** Renders `command` as the JSON body to `PATCH`; `{}` when it changes nothing. */
  def renderEdit(command: EditMilestone): String =
    renderFields(command.title, command.description, command.dueOn, command.state)

  private def renderFields(
      title: Option[String],
      description: Option[String],
      dueOn: Option[Instant],
      state: Option[IssueStateChange],
  ): String =
    val builder = VectorBuilder[(String, JsonValue)]()
    WireValues.appendStr(builder, TitleKey, title)
    WireValues.appendStr(builder, DescriptionKey, description)
    WireValues.appendStrOf(builder, DueOnKey, dueOn)(Timestamps.render)
    WireValues.appendStrOf(builder, StateKey, state)(_.wireValue)
    Json.render(JsonValue.Obj(builder.result()))
