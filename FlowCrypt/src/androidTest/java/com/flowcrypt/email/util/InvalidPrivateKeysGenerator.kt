/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.util

import androidx.test.platform.app.InstrumentationRegistry
import com.flowcrypt.email.database.FlowCryptRoomDatabase
import com.flowcrypt.email.database.entity.AccountEntity
import com.flowcrypt.email.database.entity.KeyEntity
import com.flowcrypt.email.extensions.org.bouncycastle.openpgp.armor
import com.flowcrypt.email.security.KeyStoreCryptoManager
import com.flowcrypt.email.security.model.PgpKeyRingDetails
import com.flowcrypt.email.security.pgp.PgpKey
import org.bouncycastle.bcpg.BCPGInputStream
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.S2K
import org.bouncycastle.bcpg.SecretKeyPacket
import org.bouncycastle.bcpg.SecretSubkeyPacket
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPSecretKey
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.pgpainless.util.Passphrase

/**
 * It creates private keys that the app must never accept as the user's own keys.
 */
object InvalidPrivateKeysGenerator {
  /**
   * All secret keys are GNU-dummy stubs without secret data.
   */
  fun generateStub(validKey: PgpKeyRingDetails): String {
    val s2k = S2K.gnuDummyS2K(S2K.GNUDummyParams.noPrivateKey())
    return PgpKey.extractSecretKeyRing(requireNotNull(validKey.privateKey))
      .replacePackets(s2k = s2k, iv = null) { null }
  }

  /**
   * Secret keys are marked as protected, but any pass phrase unlocks them.
   */
  fun generateKeyWithFakeProtection(validKey: PgpKeyRingDetails, passphrase: String): String {
    val unprotectedKey = PgpKey.decryptKey(
      PgpKey.extractSecretKeyRing(requireNotNull(validKey.privateKey)),
      Passphrase.fromPassword(passphrase)
    )
    val s2k = S2K(HashAlgorithmTags.SHA256, ByteArray(8) { 7 }, 0x60)
    return unprotectedKey.replacePackets(s2k = s2k, iv = ByteArray(8)) {
      (BCPGInputStream(it.encoded.inputStream()).readPacket() as SecretKeyPacket).secretKeyData
    }
  }

  /**
   * Imitate a key that was imported by an app version without the validation.
   */
  fun saveStubToDatabase(accountEntity: AccountEntity, validKey: PgpKeyRingDetails) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    FlowCryptRoomDatabase.getDatabase(context).keysDao().insert(
      validKey.copy(passphraseType = KeyEntity.PassphraseType.DATABASE)
        .toKeyEntity(accountEntity)
        .copy(
          privateKey = KeyStoreCryptoManager.encrypt(generateStub(validKey)).toByteArray(),
          storedPassphrase = KeyStoreCryptoManager.encrypt("any pass phrase")
        )
    )
  }

  private fun PGPSecretKeyRing.replacePackets(
    s2k: S2K,
    iv: ByteArray?,
    secretData: (PGPSecretKey) -> ByteArray?
  ): String = PGPSecretKeyRing(secretKeys.asSequence().map { secretKey ->
    val publicKeyPacket = secretKey.publicKey.publicKeyPacket
    val cipher = SymmetricKeyAlgorithmTags.NULL
    val usage = SecretKeyPacket.USAGE_SHA1
    val data = secretData(secretKey)
    val packet = if (secretKey.isMasterKey) {
      SecretKeyPacket(publicKeyPacket, cipher, usage, s2k, iv, data)
    } else {
      SecretSubkeyPacket(publicKeyPacket, cipher, usage, s2k, iv, data)
    }
    PGPSecretKey(packet, secretKey.publicKey)
  }.toList()).armor()
}
