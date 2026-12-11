package com.worxbend.codeberg4s

import scala.concurrent.Future

import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** The reflective view of the public API surface shared by the meta-suites.
  *
  * [[AttemptParitySuite]], [[ListingNamingSuite]] and [[OperationIdSuite]] each check a rule over every API group, so
  * each one is only as complete as its idea of "every API group" and "an operation". Keeping both definitions here
  * means tightening one tightens all three suites at once, instead of letting the copies silently disagree.
  */
private[codeberg4s] object ApiSurface:

  /** Every API class reachable from [[CodebergClient]] through public accessors returning `*Api` types.
    *
    * This is the completeness oracle of the meta-suites: sub-APIs such as `client.issues.comments` are found
    * transitively, so a newly added group shows up here — and fails each suite's registry check — before anyone
    * remembers to register it.
    */
  def reachableApis: Set[Class[?]] =
    def apiAccessors(cls: Class[?]): Set[Class[?]] =
      cls.getDeclaredMethods.toSet
        .filterNot(_.isSynthetic)
        .filter(method => Modifier.isPublic(method.getModifiers))
        .map(_.getReturnType)
        .filter(returned => returned.getName.startsWith("com.worxbend.codeberg4s"))
        .filter(_.getSimpleName.endsWith("Api"))

    @scala.annotation.tailrec
    def walk(frontier: Set[Class[?]], seen: Set[Class[?]]): Set[Class[?]] =
      val discovered = frontier.flatMap(apiAccessors) -- seen
      if discovered.isEmpty then seen else walk(discovered, seen ++ discovered)

    walk(Set(classOf[CodebergClient]), Set.empty)

  /** The public operations a class declares: public, non-synthetic, non-bridge methods returning `Future`.
    *
    * Filtering on the `Future` return type is what separates operations from the other public members of a rail — the
    * `attempt` accessor and the sub-API accessors return API classes, not futures. Synthetic and bridge methods are
    * compiler plumbing, and `name$default$n` methods carry default-argument values, so none of them are operations
    * either.
    */
  def operations(cls: Class[?]): List[Method] =
    cls.getDeclaredMethods.toList
      .filterNot(method => method.isSynthetic || method.isBridge)
      .filterNot(_.getName.contains("$default$"))
      .filter(method => Modifier.isPublic(method.getModifiers))
      .filter(_.getReturnType.equals(classOf[Future[?]]))
