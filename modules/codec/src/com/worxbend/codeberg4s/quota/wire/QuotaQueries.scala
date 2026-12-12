package com.worxbend.codeberg4s.quota.wire

import com.worxbend.codeberg4s.quota.QuotaSubject

/** The query strings the quota endpoints send. */
private[codeberg4s] object QuotaQueries:

  /** The query parameter `GET /user/quota/check` and `GET /orgs/{org}/quota/check` take their subject from. */
  val SubjectParameter: String = "subject"

  /** The `subject` parameter of the quota check, which the spec marks required and which is therefore always sent. */
  def quotaCheck(subject: QuotaSubject): List[(String, String)] =
    List(SubjectParameter -> subject.value)
