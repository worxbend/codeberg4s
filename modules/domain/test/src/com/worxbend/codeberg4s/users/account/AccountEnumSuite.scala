package com.worxbend.codeberg4s.users.account

import munit.FunSuite

/** The one closed vocabulary this group introduces.
  *
  * [[RepositoryOrder]] is enumerated by `spec/swagger.v1.json`, but adds one case the API does not declare —
  * [[RepositoryOrder.Default]], which is "send no `order_by`" and is the reason `wireValue` is an `Option`. The object
  * format and trust model a `CreateRepository` carries are `repositories.admin.ObjectFormat` and
  * `repositories.admin.TrustModel`, tested in `AdminVocabularySuite`.
  */
final class AccountEnumSuite extends FunSuite:

  test("each ordering owns its own wire spelling, so two swapped spellings fail"):
    assertEquals(RepositoryOrder.values.toVector.map(order => (order, order.wireValue)), AccountEnumSuite.WireTable)

  test("the default ordering sends nothing, which is how the instance's own ordering is asked for"):
    assertEquals(RepositoryOrder.Default.wireValue, None)

  test("the orderings this library spells are exactly the eighteen the spec enumerates"):
    assertEquals(RepositoryOrder.values.toVector.flatMap(_.wireValue).sorted, AccountEnumSuite.SpecOrderings)

  test("RepositoryOrder WireValues aligns with enum ordinals and every case's wireValue"):
    assertEquals(RepositoryOrder.WireValues.length, RepositoryOrder.values.length)
    RepositoryOrder.values.zipWithIndex.foreach: (order, index) =>
      assertEquals(order.ordinal, index)
    assertEquals(RepositoryOrder.values.toVector.map(_.wireValue), RepositoryOrder.WireValues.toVector)

object AccountEnumSuite:

  /** Every case in declaration order with the `order_by` it must send, written out by hand rather than derived. */
  private val WireTable: Vector[(RepositoryOrder, Option[String])] =
    Vector(
      RepositoryOrder.Default               -> None,
      RepositoryOrder.Name                  -> Some("name"),
      RepositoryOrder.Id                    -> Some("id"),
      RepositoryOrder.Newest                -> Some("newest"),
      RepositoryOrder.Oldest                -> Some("oldest"),
      RepositoryOrder.RecentUpdate          -> Some("recentupdate"),
      RepositoryOrder.LeastUpdate           -> Some("leastupdate"),
      RepositoryOrder.Alphabetically        -> Some("alphabetically"),
      RepositoryOrder.ReverseAlphabetically -> Some("reversealphabetically"),
      RepositoryOrder.Size                  -> Some("size"),
      RepositoryOrder.ReverseSize           -> Some("reversesize"),
      RepositoryOrder.GitSize               -> Some("gitsize"),
      RepositoryOrder.ReverseGitSize        -> Some("reversegitsize"),
      RepositoryOrder.LfsSize               -> Some("lfssize"),
      RepositoryOrder.ReverseLfsSize        -> Some("reverselfssize"),
      RepositoryOrder.MostStars             -> Some("moststars"),
      RepositoryOrder.FewestStars           -> Some("feweststars"),
      RepositoryOrder.MostForks             -> Some("mostforks"),
      RepositoryOrder.FewestForks           -> Some("fewestforks"),
    )

  /** The `order_by` enum of `userCurrentListRepos`, copied verbatim from `spec/swagger.v1.json` and sorted. */
  private val SpecOrderings: Vector[String] =
    Vector(
      "name",
      "id",
      "newest",
      "oldest",
      "recentupdate",
      "leastupdate",
      "reversealphabetically",
      "alphabetically",
      "reversesize",
      "size",
      "reversegitsize",
      "gitsize",
      "reverselfssize",
      "lfssize",
      "moststars",
      "feweststars",
      "mostforks",
      "fewestforks",
    ).sorted
