/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.security.pgp

import org.bouncycastle.openpgp.PGPPublicKey
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection
import org.bouncycastle.openpgp.PGPSignature
import org.bouncycastle.openpgp.operator.bc.BcPGPContentVerifierBuilderProvider
import org.pgpainless.key.collection.PGPKeyRingCollection

/**
 * Drops revocation signature packets that are not cryptographically verified by the key's primary key.
 */
fun PGPPublicKeyRing.sanitizeRevocationSignatures(): PGPPublicKeyRing {
  val primaryKey = publicKey
  var changed = false
  val sanitizedKeys = publicKeys.asSequence().map { key ->
    var sanitizedKey = key
    val invalidRevocations = key.signatures.asSequence()
      .map { it as PGPSignature }
      .filter {
        it.signatureType == PGPSignature.KEY_REVOCATION ||
            it.signatureType == PGPSignature.SUBKEY_REVOCATION
      }
      .filterNot { signature ->
        val appliesToKey = when (signature.signatureType) {
          PGPSignature.KEY_REVOCATION -> key.isMasterKey
          PGPSignature.SUBKEY_REVOCATION -> !key.isMasterKey
          else -> false
        }
        appliesToKey && signature.isValidRevocationBy(primaryKey, key)
      }
      .toList()
    for (signature in invalidRevocations) {
      val updatedKey = PGPPublicKey.removeCertification(sanitizedKey, signature)
      if (updatedKey != null) {
        sanitizedKey = updatedKey
        changed = true
      }
    }
    sanitizedKey
  }.toList()
  return if (changed) PGPPublicKeyRing(sanitizedKeys) else this
}

fun PGPPublicKeyRingCollection.sanitizeRevocationSignatures(): PGPPublicKeyRingCollection =
  PGPPublicKeyRingCollection(
    keyRings.asSequence().map { it.sanitizeRevocationSignatures() }.toList()
  )

fun PGPSecretKeyRing.sanitizeRevocationSignatures(): PGPSecretKeyRing {
  val publicKeyRing = toCertificate()
  val sanitizedPublicKeyRing = publicKeyRing.sanitizeRevocationSignatures()
  return if (sanitizedPublicKeyRing === publicKeyRing) {
    this
  } else {
    PGPSecretKeyRing.replacePublicKeys(this, sanitizedPublicKeyRing)
  }
}

fun PGPSecretKeyRingCollection.sanitizeRevocationSignatures(): PGPSecretKeyRingCollection =
  PGPSecretKeyRingCollection(
    keyRings.asSequence().map { it.sanitizeRevocationSignatures() }.toList()
  )

fun PGPKeyRingCollection.sanitizeRevocationSignatures(): PGPKeyRingCollection =
  PGPKeyRingCollection(
    pgpSecretKeyRingCollection.sanitizeRevocationSignatures(),
    pgpPublicKeyRingCollection.sanitizeRevocationSignatures()
  )

private fun PGPSignature.isValidRevocationBy(
  primaryKey: PGPPublicKey,
  targetKey: PGPPublicKey
): Boolean {
  if (keyID != primaryKey.keyID) {
    return false
  }
  return try {
    init(BcPGPContentVerifierBuilderProvider(), primaryKey)
    when (signatureType) {
      PGPSignature.KEY_REVOCATION -> verifyCertification(primaryKey)
      PGPSignature.SUBKEY_REVOCATION -> verifyCertification(primaryKey, targetKey)
      else -> false
    }
  } catch (e: Exception) {
    false
  }
}
