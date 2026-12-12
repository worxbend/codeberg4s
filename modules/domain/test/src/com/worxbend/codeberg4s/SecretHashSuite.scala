package com.worxbend.codeberg4s

import munit.FunSuite

import java.util.concurrent.atomic.AtomicInteger

/** [[SecretHash]]: the one `hashCode` every credential type routes through.
  *
  * Two properties matter and they pull in opposite directions. Equal material must hash alike, or a credential cannot
  * be a map key; and the hash must not be `String.hashCode` of the material, or a hash-keyed collection would hand out
  * a cheaply invertible function of the secret.
  */
final class SecretHashSuite extends FunSuite:

  private val Material: String = "cb-0123456789abcdef-secret"

  test("equal material hashes alike, so a credential can key a map"):
    assertEquals(SecretHash.of(Material), SecretHash.of(Material))

  test("the hash is not String.hashCode of the material"):
    assertNotEquals(SecretHash.of(Material), Material.hashCode)

  test("the hash is not String.hashCode of the material for the empty string either"):
    assertNotEquals(SecretHash.of(""), "".hashCode)

  test("different material hashes differently, so two secrets do not collide by construction"):
    assertNotEquals(SecretHash.of(Material), SecretHash.of(s"$Material!"))

  test("the hash is the first four bytes of SHA-256, big-endian"):
    assertEquals(SecretHash.of("abc"), 0xBA7816BF)

  test("the material is digested as UTF-8"):
    assertEquals(SecretHash.of("é"), 0x4A99557E)

  test("reusing the thread-local digest resets state across varying inputs and threads"):
    val longInput = "0123456789abcdef".repeat(10)
    val expected  = SecretHash.of(longInput)
    assertEquals(SecretHash.of("abc"), 0xBA7816BF)
    assertEquals(SecretHash.of(""), 0xE3B0C442)
    assertEquals(SecretHash.of(longInput), expected)

    val workerResult = AtomicInteger(0)
    val worker       = Thread(() => workerResult.set(SecretHash.of(longInput)))
    worker.start()
    worker.join()
    assertEquals(workerResult.get(), expected)
