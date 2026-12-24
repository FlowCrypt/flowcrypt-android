/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.extensions.org.bouncycastle.openpgp

import androidx.annotation.WorkerThread
import com.flowcrypt.email.extensions.org.pgpainless.key.info.usableForEncryption
import com.flowcrypt.email.extensions.org.pgpainless.key.info.usableForSigning
import com.flowcrypt.email.security.SecurityUtils
import com.flowcrypt.email.security.model.Algo
import com.flowcrypt.email.security.model.KeyId
import com.flowcrypt.email.security.model.PgpKeyRingDetails
import org.bouncycastle.bcpg.HashAlgorithmTags
import org.bouncycastle.bcpg.S2K
import org.bouncycastle.bcpg.SecretKeyPacket
import org.bouncycastle.bcpg.SymmetricKeyAlgorithmTags
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPKeyRing
import org.bouncycastle.openpgp.PGPSecretKey
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.PGPSignature
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.HashAlgorithm
import org.pgpainless.bouncycastle.extensions.getCurveName
import org.pgpainless.bouncycastle.extensions.issuerKeyId
import org.pgpainless.key.OpenPgpV4Fingerprint
import org.pgpainless.key.info.KeyRingInfo
import java.io.IOException
import java.time.Instant

internal const val MAX_USER_IDS_PER_KEY = 1_000

/**
 * @author Denys Bondarenko
 */

/**
 * This method should be called out of the UI thread.
 *
 * @exception IOException
 */
@Throws(IOException::class)
@WorkerThread
fun PGPKeyRing.toPgpKeyRingDetails(hideArmorMeta: Boolean = false): PgpKeyRingDetails {
  requireAcceptableUserIdCount(publicKey.userIDs)
  if (containsHashAlgorithmWithSHA1()) {
    val sigHashAlgoPolicy =
      PGPainless.getInstance().algorithmPolicy.certificationSignatureHashAlgorithmPolicy
    if (!sigHashAlgoPolicy.isAcceptable(HashAlgorithm.SHA1)) {
      throw PGPException("Unsupported signature(HashAlgorithm = SHA1)")
    }
  }

  if (this is PGPSecretKeyRing && !hasValidSecretKeyMaterial()) {
    throw PGPException("The key has no valid secret key material")
  }

  val keyRingInfo = KeyRingInfo(this)

  val algo = Algo(
    algorithm = keyRingInfo.algorithm.name,
    algorithmId = keyRingInfo.algorithm.algorithmId,
    bits = if (keyRingInfo.primaryKey.pgpPublicKey.bitStrength != -1) {
      keyRingInfo.primaryKey.pgpPublicKey.bitStrength
    } else {
      0
    },
    curve = runCatching { publicKey.getCurveName() }.getOrNull()
  )

  val keyIdList = publicKeys.iterator().asSequence().toList()
    .map {
      KeyId(fingerprint = OpenPgpV4Fingerprint(it).toString())
    }

  if (keyIdList.isEmpty()) {
    throw IllegalArgumentException("There are no fingerprints")
  }

  val privateKey = if (keyRingInfo.isSecretKey) armor(hideArmorMeta = hideArmorMeta) else null
  val publicKey = if (keyRingInfo.isSecretKey) {
    (this as PGPSecretKeyRing).toPublicKeyRing().armor(hideArmorMeta = hideArmorMeta)
  } else {
    armor(hideArmorMeta = hideArmorMeta)
  }

  return PgpKeyRingDetails(
    isFullyDecrypted = keyRingInfo.isFullyDecrypted,
    isFullyEncrypted = keyRingInfo.isFullyEncrypted,
    isRevoked = getPublicKey().hasRevocation(),
    usableForEncryption = keyRingInfo.usableForEncryption,
    usableForSigning = keyRingInfo.usableForSigning,
    privateKey = privateKey,
    publicKey = publicKey,
    users = keyRingInfo.userIds,
    primaryUserId = keyRingInfo.primaryUserId,
    ids = keyIdList,
    created = keyRingInfo.creationDate.time,
    lastModified = keyRingInfo.lastModified.time,
    expiration = keyRingInfo.primaryKeyExpirationDate?.time,
    algo = algo,
    primaryKeyId = keyRingInfo.keyIdentifier.keyId,
    possibilities = mutableSetOf<Int>().apply {
      addAll(
        keyRingInfo.publicKeys.flatMap { openPGPComponentKey ->
          keyRingInfo.getKeyFlagsOf(openPGPComponentKey.keyIdentifier)
        }.toSet().map { it.flag }
      )
    }
  )
}

internal fun requireAcceptableUserIdCount(userIds: Iterator<String>) {
  var count = 0
  while (userIds.hasNext() && count <= MAX_USER_IDS_PER_KEY) {
    userIds.next()
    count++
  }
  if (count > MAX_USER_IDS_PER_KEY) {
    throw PGPException("Too many user IDs")
  }
}

/**
 * Check that this key ring has real secret keys and that their protection is real too.
 *
 * A pass phrase proves that a private key belongs to the user only if it is needed to unlock
 * the key. So a ring is invalid if it consists only of stubs without secret data (for example,
 * GNU-dummy), or if at least one of its secret keys can be unlocked with any pass phrase.
 */
fun PGPSecretKeyRing.hasValidSecretKeyMaterial(): Boolean {
  val keysWithSecretData = secretKeys.asSequence()
    .filter { !it.isPrivateKeyEmpty && it.s2K?.type != S2K.GNU_DUMMY_S2K }
    .toList()
  return keysWithSecretData.isNotEmpty() && keysWithSecretData.none { it.hasFakeProtection() }
}

/**
 * The key is marked as protected with a pass phrase, but its secret data is not encrypted.
 * Bouncy Castle ignores the pass phrase for such keys, so any pass phrase unlocks them.
 */
private fun PGPSecretKey.hasFakeProtection(): Boolean =
  s2KUsage != SecretKeyPacket.USAGE_NONE && keyEncryptionAlgorithm == SymmetricKeyAlgorithmTags.NULL

@Throws(IOException::class)
fun PGPKeyRing.armor(hideArmorMeta: Boolean = false): String =
  SecurityUtils.armor(hideArmorMeta) { this.encode(it) }

val PGPKeyRing.expiration: Instant?
  get() {
    val publicKey = this.publicKey
    return if (publicKey.validSeconds == 0L) {
      null
    } else {
      Instant.ofEpochMilli(publicKey.creationTime.time + publicKey.validSeconds * 1000)
    }
  }

/**
 * https://github.com/pgpainless/pgpainless/issues/461
 */
fun PGPKeyRing.containsHashAlgorithmWithSHA1(): Boolean {
  val hasSha1DirectKeySelfSignatures = publicKey.getSignaturesOfType(PGPSignature.DIRECT_KEY)
    .asSequence()
    .any { signature ->
      signature.issuerKeyId == publicKey.keyID
          && signature.hashAlgorithm == HashAlgorithmTags.SHA1
    }

  return hasSha1DirectKeySelfSignatures || publicKey.signatures.asSequence()
    .map { it as PGPSignature }
    .any { signature ->
      signature.isCertification
          && signature.issuerKeyId == publicKey.keyID
          && signature.hashAlgorithm == HashAlgorithmTags.SHA1
    }
}
