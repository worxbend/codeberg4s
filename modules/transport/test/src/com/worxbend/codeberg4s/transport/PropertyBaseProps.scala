package com.worxbend.codeberg4s.transport

import munit.{ScalaCheckSuite, Tag}
import org.scalacheck.rng.Seed
import org.scalacheck.{Gen, Test}

/** Shared wiring for the `transport` module's ScalaCheck suites.
  *
  * '''The tag.''' Every property in this module carries [[Property]], whose value is the exact string `"Property"`.
  * `verify.sh` runs the unit gate with `--exclude-tags=Property` and munit's tag filter compares against the tag's
  * value, so any other spelling silently leaves these suites inside the routine run. The tag is applied by
  * [[munitTests]] below rather than trusted to every author, so a property written without `.tag(Property)` is still
  * excluded.
  *
  * '''The seed.''' Pinned, so a counterexample found on one machine is reproducible on the next. The module's test
  * modules do not share code, so this trait mirrors the ones in `domain`, `core`, `codec` and `client`.
  */
trait PropertyBase extends ScalaCheckSuite:

  /** The tag excluded by `verify.sh`. Put it on every property in this module. */
  protected val Property: Tag = Tag(PropertyBase.TagName)

  /** Tags every test declared in a subclass with [[Property]], whether or not its author remembered to. */
  override def munitTests(): Seq[munit.Test] = super.munitTests().map(_.tag(Property))

  override def scalaCheckInitialSeed: String = Seed(PropertyBase.SeedValue).toBase64

  override def scalaCheckTestParameters: Test.Parameters =
    super.scalaCheckTestParameters.withMinSuccessfulTests(PropertyBase.MinSuccessfulTests)

/** Constants and small generators shared by this module's property suites. */
object PropertyBase:

  /** The value `verify.sh` passes to `--exclude-tags`. */
  val TagName: String = "Property"

  /** The pinned ScalaCheck seed. */
  val SeedValue: Long = 20260801L

  /** Successful cases required before a property is believed. */
  val MinSuccessfulTests: Int = 300

  /** Produces an arbitrary ASCII case permutation of `name`. */
  def recased(name: String): Gen[String] =
    Gen
      .listOfN(name.length, Gen.oneOf(true, false))
      .map(flags => name.zip(flags).map((char, upper) => if upper then char.toUpper else char).mkString)
