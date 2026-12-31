/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.security.model

import org.junit.Assert.assertEquals
import org.junit.Test

class PgpKeyRingDetailsTest {
  @Test
  fun testUserIdsToDisplayCanNotImitateOtherLines() {
    val keyDetails = genKeyDetails(
      "User <user@flowcrypt.test>",
      "Attacker\nFingerprint: 1111\u2028\u202Etxt\u0000"
    )

    assertEquals(
      listOf("User <user@flowcrypt.test>", "AttackerFingerprint: 1111txt"),
      keyDetails.getUserIdsToDisplay()
    )
  }

  @Test
  fun testSizeOfUserIdsToDisplayIsLimited() {
    val keyDetails = genKeyDetails(*Array(1000) { "a".repeat(10_000) })

    assertEquals(List(5) { "a".repeat(100) }, keyDetails.getUserIdsToDisplay())
  }

  private fun genKeyDetails(vararg userIds: String) = PgpKeyRingDetails(
    isFullyDecrypted = false,
    isFullyEncrypted = true,
    isRevoked = false,
    usableForEncryption = true,
    usableForSigning = true,
    privateKey = null,
    publicKey = "",
    users = userIds.toList(),
    primaryUserId = userIds.first(),
    ids = emptyList(),
    created = 0,
    lastModified = 0,
    algo = Algo(algorithm = null, algorithmId = 0, bits = 0, curve = null),
    primaryKeyId = 0,
    possibilities = emptySet()
  )
}
