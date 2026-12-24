/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.security.pgp

import com.flowcrypt.email.BuildConfig
import com.flowcrypt.email.FlowCryptApplication
import com.flowcrypt.email.extensions.org.bouncycastle.openpgp.armor
import com.flowcrypt.email.extensions.org.bouncycastle.openpgp.hasValidSecretKeyMaterial
import com.flowcrypt.email.extensions.org.bouncycastle.openpgp.toPgpKeyRingDetails
import com.flowcrypt.email.security.model.Algo
import com.flowcrypt.email.security.model.KeyId
import com.flowcrypt.email.security.model.PgpKeyRingDetails
import com.flowcrypt.email.util.TestUtil
import kotlinx.coroutines.runBlocking
import org.bouncycastle.bcpg.BCPGInputStream
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.S2K
import org.bouncycastle.bcpg.SecretKeyPacket
import org.bouncycastle.bcpg.SecretSubkeyPacket
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSecretKey
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.HashAlgorithm
import org.pgpainless.algorithm.KeyFlag
import org.pgpainless.exception.KeyIntegrityException
import org.pgpainless.key.OpenPgpV4Fingerprint
import org.pgpainless.policy.Policy
import org.pgpainless.policy.Policy.HashAlgorithmPolicy
import org.pgpainless.util.Passphrase

class PgpKeyTest {
  companion object {
    @Suppress("SameParameterValue")
    private fun loadSecretKey(keyFile: String): PGPSecretKeyRing? {
      return PGPainless.getInstance().readKey().parseKey(
        (TestUtil.readResourceAsString("pgp/keys/$keyFile"))
      ).pgpSecretKeyRing
    }

    @Suppress("SameParameterValue")
    private fun loadPublicKey(keyFile: String): PGPPublicKeyRing? {
      return PGPainless.getInstance().readKey()
        .parseCertificate((TestUtil.readResourceAsString("pgp/keys/$keyFile"))).pgpPublicKeyRing
    }

    private fun makeAllDummySecretKeyRing(original: PGPSecretKeyRing): PGPSecretKeyRing {
      val dummyS2K = S2K.gnuDummyS2K(S2K.GNUDummyParams.noPrivateKey())
      val keys = mutableListOf<PGPSecretKey>()
      val iterator = original.secretKeys
      while (iterator.hasNext()) {
        val secretKey = iterator.next()
        val publicKey = secretKey.publicKey
        val publicKeyPacket = publicKey.publicKeyPacket
        val secretKeyPacket = if (secretKey.isMasterKey) {
          SecretKeyPacket(publicKeyPacket, 0, 255, dummyS2K, null, null)
        } else {
          SecretSubkeyPacket(publicKeyPacket, 0, 255, dummyS2K, null, null)
        }
        keys.add(PGPSecretKey(secretKeyPacket, publicKey))
      }
      return PGPSecretKeyRing(keys)
    }

    /**
     * Mark unencrypted secret keys as protected with a pass phrase, but use the NULL cipher.
     */
    private fun makeSecretKeyRingWithFakeProtection(
      unprotected: PGPSecretKeyRing,
      s2kUsage: Int
    ): PGPSecretKeyRing {
      val s2k = S2K(HashAlgorithmTags.SHA256, ByteArray(8) { 7 }, 0x60)
      return PGPSecretKeyRing(unprotected.secretKeys.asSequence().map { secretKey ->
        val sourcePacket =
          BCPGInputStream(secretKey.encoded.inputStream()).readPacket() as SecretKeyPacket
        val publicKeyPacket = secretKey.publicKey.publicKeyPacket
        val cipher = SymmetricKeyAlgorithmTags.NULL
        val iv = ByteArray(8)
        val packet = if (secretKey.isMasterKey) {
          SecretKeyPacket(publicKeyPacket, cipher, s2kUsage, s2k, iv, sourcePacket.secretKeyData)
        } else {
          SecretSubkeyPacket(publicKeyPacket, cipher, s2kUsage, s2k, iv, sourcePacket.secretKeyData)
        }
        PGPSecretKey(packet, secretKey.publicKey)
      }.toList())
    }
  }

  @Test
  fun testParseKeysWithNormalKey() {
    val expected = PgpKeyRingDetails(
      isFullyDecrypted = true,
      isFullyEncrypted = false,
      usableForEncryption = true,
      usableForSigning = true,
      isRevoked = false,
      privateKey = null,
      publicKey = TestUtil.readResourceAsString(
        "pgp/keys/E76853E128A0D376CAE47C143A30F4CC0A9A8F10.public.gpg-key"
      ).replace("@@VERSION_NAME@@", BuildConfig.VERSION_NAME),
      users = listOf("Test <t@est.com>"),
      primaryUserId = "Test <t@est.com>",
      ids = listOf(
        KeyId(
          fingerprint = "E76853E128A0D376CAE47C143A30F4CC0A9A8F10"
        ),
        KeyId(
          fingerprint = "9EF2F8F36A841C0D5FAB8B0F0BAB9C018B265D22"
        )
      ),
      created = 1543592161000L,
      lastModified = 1543592161000L,
      algo = Algo(algorithm = "RSA_GENERAL", algorithmId = 1, bits = 2047, curve = null),
      primaryKeyId = 4193120410270338832,
      possibilities = setOf(
        KeyFlag.ENCRYPT_COMMS.flag,
        KeyFlag.ENCRYPT_STORAGE.flag,
        KeyFlag.SIGN_DATA.flag,
        KeyFlag.CERTIFY_OTHER.flag,
      )
    )
    val parseKeyResult = PgpKey.parseKeys(source = TestKeys.KEYS["rsa1"]!!.publicKey)
    assertEquals(1, parseKeyResult.getAllKeys().size)
    val actual = parseKeyResult.pgpKeyDetailsList.first().copy(
      /*
       * we replace publicKey source here because it can't be a constant.
       * If other fields of [PgpKeyRingDetails] will be the same it means objects are equal
       */
      publicKey = expected.publicKey
    )
    assertEquals(expected, actual)
  }

  @Test
  fun testParseKeysWithExpiredKey() {
    val expected = PgpKeyRingDetails(
      isFullyDecrypted = true,
      isFullyEncrypted = false,
      isRevoked = false,
      usableForEncryption = false,
      usableForSigning = false,
      privateKey = null,
      publicKey = TestUtil.readResourceAsString(
        "pgp/keys/6D3E09867544EE627F2E928FBEE3A42D9A9C8AC9.public.gpg-key"
      ).replace("@@VERSION_NAME@@", BuildConfig.VERSION_NAME),
      users = listOf("<auto.refresh.expired.key@recipient.com>"),
      primaryUserId = "<auto.refresh.expired.key@recipient.com>",
      ids = listOf(
        KeyId(
          fingerprint = "6D3E09867544EE627F2E928FBEE3A42D9A9C8AC9"
        ),
        KeyId(
          fingerprint = "0731F9992FE2152E101E0D37D16EE86BDB129956"
        )
      ),
      created = 1594847701000L,
      lastModified = 1594847701000L,
      expiration = 1594847702000L,
      algo = Algo(algorithm = "RSA_GENERAL", algorithmId = 1, bits = 2048, curve = null),
      primaryKeyId = -4691725871015490871,
      possibilities = setOf(
        KeyFlag.ENCRYPT_COMMS.flag,
        KeyFlag.ENCRYPT_STORAGE.flag,
        KeyFlag.SIGN_DATA.flag,
        KeyFlag.CERTIFY_OTHER.flag,
      )
    )
    val parseKeyResult = PgpKey.parseKeys(source = TestKeys.KEYS["expired"]!!.publicKey)
    assertEquals(1, parseKeyResult.getAllKeys().size)
    val actual = parseKeyResult.pgpKeyDetailsList.first().copy(
      /*
       * we replace publicKey source here because it can't be a constant.
       * If other fields of [PgpKeyRingDetails] will be the same it means objects are equal
       */
      publicKey = expected.publicKey
    )
    assertEquals(expected, actual)
  }

  @Test
  fun testParseAndDecryptKey_Issue1296() {
    val publicKeyRing = loadPublicKey("issue-1296-0xA96B4C55A800DB83.public.gpg-key")
    val expectedFingerprint = OpenPgpV4Fingerprint(requireNotNull(publicKeyRing))
    val secretKeyRing = loadSecretKey("issue-1296-0xA96B4C55A800DB83.secret-subkeys.gpg-key")
    assertEquals(
      expectedFingerprint,
      OpenPgpV4Fingerprint(requireNotNull(secretKeyRing?.publicKey))
    )
    val passphrase = Passphrase.fromPassword("password12345678")
    val decryptedSecretKeyRing = PgpKey.decryptKey(requireNotNull(secretKeyRing), passphrase)
    assertEquals(expectedFingerprint, OpenPgpV4Fingerprint(decryptedSecretKeyRing.publicKey))
  }

  @Test
  fun testRejectsSecretKeyRingWithOnlyDummySecretPackets() {
    val original = requireNotNull(
      loadSecretKey("issue-1296-0xA96B4C55A800DB83.secret-subkeys.gpg-key")
    )
    val dummyRing = makeAllDummySecretKeyRing(original)

    assertFalse(dummyRing.hasValidSecretKeyMaterial())
    assertThrows(PGPException::class.java) {
      dummyRing.toPgpKeyRingDetails()
    }
    assertTrue(PgpKey.parseKeys(source = dummyRing.armor()).pgpKeyDetailsList.isEmpty())
  }

  @Test
  fun testParseKeysSkipsDummyOnlySecretKeyRingAndKeepsValidKeys() {
    val original = requireNotNull(
      loadSecretKey("issue-1296-0xA96B4C55A800DB83.secret-subkeys.gpg-key")
    )
    val dummyRing = makeAllDummySecretKeyRing(original)
    val validKey = TestUtil.readResourceAsString(
      "pgp/keys/default@flowcrypt.test_fisrtKey_prv_default.asc"
    )

    val parsed = PgpKey.parseKeys(source = dummyRing.armor() + "\n" + validKey).pgpKeyDetailsList

    assertEquals(1, parsed.size)
    assertTrue(parsed.single().isPrivate)
  }

  @Test
  fun testParsePrivateKeysSkipsDummyOnlySecretKeyRing() = runBlocking {
    val original = requireNotNull(
      loadSecretKey("issue-1296-0xA96B4C55A800DB83.secret-subkeys.gpg-key")
    )
    val dummyRing = makeAllDummySecretKeyRing(original)

    assertTrue(PgpKey.parsePrivateKeys(dummyRing.armor()).isEmpty())
  }

  @Test
  fun testAcceptsSecretKeyRingWithRealSubkeyAndDummyPrimary() {
    val secretKeyRing = requireNotNull(
      loadSecretKey("issue-1296-0xA96B4C55A800DB83.secret-subkeys.gpg-key")
    )

    assertTrue(secretKeyRing.hasValidSecretKeyMaterial())
    val details = secretKeyRing.toPgpKeyRingDetails()
    assertTrue(details.isPrivate)
    assertTrue(details.isFullyEncrypted)
    assertFalse(details.isFullyDecrypted)
  }

  @Test
  fun testParseKeysFromEmailBackupReturnsOnlyProtectedPrivateKeys() = runBlocking {
    val passphrase = "some strong pass phrase"
    val protectedKey = PgpKey.create(email = "user@flowcrypt.test", passphrase = passphrase)
    val unprotectedKey = PgpKey.decryptKey(
      PgpKey.create(email = "user@flowcrypt.test", passphrase = passphrase),
      Passphrase.fromPassword(passphrase)
    )
    val publicKey = protectedKey.toPgpKeyRingDetails().publicKey

    assertEquals(
      listOf(OpenPgpV4Fingerprint(protectedKey).toString()),
      PgpKey.parseKeysFromEmailBackup(protectedKey.armor()).map { it.fingerprint }
    )
    assertTrue(PgpKey.parseKeysFromEmailBackup(unprotectedKey.armor()).isEmpty())
    assertTrue(PgpKey.parseKeysFromEmailBackup(publicKey).isEmpty())
  }

  @Suppress("DEPRECATION") //old keys can still use USAGE_CHECKSUM, so an attacker can use it too
  @Test
  fun testRejectsSecretKeyRingThatAnyPassphraseUnlocks() = runBlocking {
    val passphrase = "some strong pass phrase"
    val protectedKey = PgpKey.create(email = "user@flowcrypt.test", passphrase = passphrase)
    val unprotectedKey = PgpKey.decryptKey(protectedKey, Passphrase.fromPassword(passphrase))

    for (s2kUsage in listOf(SecretKeyPacket.USAGE_CHECKSUM, SecretKeyPacket.USAGE_SHA1)) {
      val armored = makeSecretKeyRingWithFakeProtection(unprotectedKey, s2kUsage).armor()
      val parsedRing = PgpKey.parseKeysRaw(armored).pgpSecretKeyRingCollection.first()

      //the pass phrase check can't detect such a key
      PgpKey.checkSecretKeyIntegrity(armored, Passphrase.fromPassword("wrong pass phrase"))

      assertFalse(parsedRing.hasValidSecretKeyMaterial())
      assertThrows(PGPException::class.java) { parsedRing.toPgpKeyRingDetails() }
      assertTrue(PgpKey.parseKeys(source = armored).pgpKeyDetailsList.isEmpty())
      assertTrue(PgpKey.parsePrivateKeys(armored).isEmpty())
    }

    assertTrue(protectedKey.hasValidSecretKeyMaterial())
    assertTrue(unprotectedKey.hasValidSecretKeyMaterial())
  }

  @Test
  fun testRejectsSecretKeyRingWithSingleKeyWithFakeProtection() = runBlocking {
    val passphrase = "some strong pass phrase"
    val protectedKey = PgpKey.create(email = "user@flowcrypt.test", passphrase = passphrase)
    val unprotectedKey = PgpKey.decryptKey(protectedKey, Passphrase.fromPassword(passphrase))
    val fakeKeys = makeSecretKeyRingWithFakeProtection(
      unprotectedKey, SecretKeyPacket.USAGE_SHA1
    ).secretKeys.asSequence().toList()
    val protectedKeys = protectedKey.secretKeys.asSequence().toList()

    val mixedRing = PGPSecretKeyRing(protectedKeys.dropLast(1) + fakeKeys.last())

    assertFalse(mixedRing.hasValidSecretKeyMaterial())
  }

  @Test
  fun testPublicKey_Issue1358() {
    val originalPgpainless = PGPainless.getInstance()
    try {
      PGPainless.setInstance(FlowCryptApplication.createPGPainlessInstance())
      assertTrue(PGPainless.getInstance().algorithmPolicy.enableKeyParameterValidation)

      val keyText = TestUtil.readResourceAsString("pgp/keys/issue-1358.public.gpg-key")
      val actual = PgpKey.parseKeys(source = keyText)
      assertEquals(1, actual.getAllKeys().size)
    } finally {
      PGPainless.setInstance(originalPgpainless)
    }
  }

  @Test
  fun testReadCorruptedPrivateKey() {
    val originalPgpainless = PGPainless.getInstance()
    try {
      PGPainless.setInstance(FlowCryptApplication.createPGPainlessInstance())
      assertTrue(PGPainless.getInstance().algorithmPolicy.enableKeyParameterValidation)

      val encryptedKeyText =
        TestUtil.readResourceAsString("pgp/keys/issue-1669-corrupted.private.gpg-key")
      val passphrase = Passphrase.fromPassword("123")
      assertThrows(KeyIntegrityException::class.java) {
        PgpKey.checkSecretKeyIntegrity(encryptedKeyText, passphrase)
      }
    } finally {
      PGPainless.setInstance(originalPgpainless)
    }
  }

  @Test
  fun testRejectingSHA1KeysForModifiedPGPainlessPolicy() {
    val originalPolicy = PGPainless.getInstance().algorithmPolicy
    try {
      val keyWithSHA1Algo = TestUtil.readResourceAsString("pgp/keys/sha1@flowcrypt.test_pub.asc")
      val static2022SignatureHashAlgorithmPolicy =
        HashAlgorithmPolicy.static2022SignatureHashAlgorithmPolicy()
      PGPainless.setInstance(
        PGPainless(
          algorithmPolicy = Policy.Builder(originalPolicy)
            .withDataSignatureHashAlgorithmPolicy(static2022SignatureHashAlgorithmPolicy)
            .withCertificationSignatureHashAlgorithmPolicy(static2022SignatureHashAlgorithmPolicy)
            .build()
        )
      )
      val currentPolicy = PGPainless.getInstance().algorithmPolicy
      assertFalse(currentPolicy.certificationSignatureHashAlgorithmPolicy.isAcceptable(HashAlgorithm.SHA1))
      assertThrows(PGPException::class.java) {
        PgpKey.parseKeys(source = keyWithSHA1Algo).pgpKeyDetailsList
      }
    } finally {
      PGPainless.setInstance(PGPainless(algorithmPolicy = originalPolicy))
    }
  }

  @Test
  fun testAcceptingSHA1KeysForModifiedPGPainlessPolicy() {
    val originalPolicy = PGPainless.getInstance().algorithmPolicy
    try {
      assertFalse(
        originalPolicy.certificationSignatureHashAlgorithmPolicy.isAcceptable(HashAlgorithm.SHA1)
      )
      val keyWithSHA1Algo = TestUtil.readResourceAsString("pgp/keys/sha1@flowcrypt.test_pub.asc")
      val algorithmPolicy = HashAlgorithmPolicy.static2022RevocationSignatureHashAlgorithmPolicy()
      PGPainless.setInstance(
        PGPainless(
          algorithmPolicy = Policy.Builder(originalPolicy)
            .withDataSignatureHashAlgorithmPolicy(algorithmPolicy)
            .withCertificationSignatureHashAlgorithmPolicy(
              algorithmPolicy
            )
            .build()
        )
      )

      assertTrue(
        PGPainless.getInstance().algorithmPolicy.certificationSignatureHashAlgorithmPolicy.isAcceptable(
          HashAlgorithm.SHA1
        )
      )
      val parseKeyResult = PgpKey.parseKeys(source = keyWithSHA1Algo).pgpKeyDetailsList
      assertEquals(1, parseKeyResult.size)
      assertEquals("5DE92AB364B3100D89FBF460241512660BDDC426", parseKeyResult.first().fingerprint)
    } finally {
      PGPainless.setInstance(PGPainless(algorithmPolicy = originalPolicy))
    }
  }
}
