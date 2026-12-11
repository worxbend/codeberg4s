package com.worxbend.codeberg4s.repositories.actions

import com.worxbend.codeberg4s.core.RetryEligibility

/** The retry decisions that '''every''' Actions surface must make the same way, stated once.
  *
  * Like [[ActionDecoders]], this exists because the repository, organisation and user groups wrap the same endpoints
  * under different path prefixes, and a retry-safety decision held in three copies can drift one copy at a time.
  *
  * Declared `private[codeberg4s]`: it is shared machinery for the groups that wrap these endpoints, not part of the
  * published API.
  */
private[codeberg4s] object ActionRetries:

  /** Whether a variable update may be repeated, which depends on whether it moves the variable.
    *
    * Setting an existing name to a stated value leaves the same end state after any number of attempts, so it is
    * retried. A command carrying [[UpdateVariable.renamedTo]] is not: the first attempt moves the variable, and a
    * repeat after a lost response addresses a name that no longer exists — or one that something else has since taken.
    */
  def updateVariable(command: UpdateVariable): RetryEligibility =
    if command.renamedTo.isEmpty then RetryEligibility.AlwaysRetry else RetryEligibility.Never

  /** Whether a secret or variable delete may be repeated: it may not.
    *
    * A secret or variable is addressed by a '''reusable''' name, not by an id the server never hands out again. If the
    * first attempt succeeded, its response was lost, and the same name was set again in between, a retry deletes an
    * entry the caller never asked to delete — and a deleted secret cannot be read back to notice. A caller who knows no
    * one else writes these entries can re-issue the call themselves.
    */
  val deleteByName: RetryEligibility = RetryEligibility.Never
