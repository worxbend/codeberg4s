package com.worxbend.codeberg4s.users

/** The `/users` path prefixes shared by APIs addressing a named account (`/users/{username}/...`) or searching accounts
  * (`/users/search`).
  *
  * The request shapes these paths are handed to live in the companion of
  * [[com.worxbend.codeberg4s.core.CodebergRequest]], shared with the whole library.
  *
  * Contrast with [[com.worxbend.codeberg4s.users.account.AccountRequests]], which holds the `/user` prefix for the
  * authenticated account itself.
  */
private[codeberg4s] object UserRequests:

  /** The collection segment `/users`, which is the prefix of every named-account path and of user search. */
  val UsersSegment: String = "users"

  /** The `/users/search` path. */
  def searchPath: List[String] =
    List(UsersSegment, "search")

  /** The `/users/{username}` prefix. */
  def userPath(username: Username): List[String] =
    List(UsersSegment, username.value)

  /** The `/users/{username}` prefix followed by `rest`. */
  def userPath(username: Username, rest: String*): List[String] =
    UsersSegment :: username.value :: rest.toList
