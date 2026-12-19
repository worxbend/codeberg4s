package com.worxbend.codeberg4s.issues

/** What `PUT /repos/{owner}/{repo}/issues/{index}/lock` sends when locking an issue.
  *
  * Derived from `IssueLockOption` in `spec/swagger.v1.json`, which carries a single optional `reason` string. A lock
  * without a reason sends `{}` — see [[LockIssue.Empty]].
  *
  * @param reason
  *   the optional lock reason (for example `"off-topic"`, `"resolved"`, `"spam"`, `"too heated"`); kept as a raw string
  *   because the spec declares `type: string` with no `enum` constraint
  */
final case class LockIssue(reason: Option[String]):

  /** Attaches a reason to this lock request. */
  def withReason(text: String): LockIssue = copy(reason = Some(text))

  /** Drops any reason, locking the issue without one. */
  def withoutReason: LockIssue = copy(reason = None)

object LockIssue:

  /** Lock an issue with no stated reason. */
  val Empty: LockIssue = LockIssue(None)

  /** Lock an issue with the given reason. */
  def withReason(reason: String): LockIssue = LockIssue(Some(reason))
