/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.security

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.withTransaction
import com.flowcrypt.email.database.FlowCryptRoomDatabase
import com.flowcrypt.email.database.entity.KeyEntity
import com.flowcrypt.email.database.entity.RemovedInvalidKeyEntity
import com.flowcrypt.email.extensions.org.bouncycastle.openpgp.hasValidSecretKeyMaterial
import com.flowcrypt.email.security.pgp.PgpKey
import com.flowcrypt.email.ui.notifications.SystemNotificationManager
import com.flowcrypt.email.util.DraftsQuarantine
import com.flowcrypt.email.util.exception.ExceptionUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.bouncycastle.openpgp.PGPException
import org.bouncycastle.openpgp.PGPRuntimeOperationException
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * Previous app versions could import a private key without valid secret key material
 * (see [hasValidSecretKeyMaterial]). Its public key was also saved for every address from
 * the user IDs of that key, so the app could use it to encrypt outgoing messages.
 *
 * This class removes such private keys with their public keys, blocks outgoing messages and drafts
 * that could be encrypted for them, and notifies the user.
 */
object InvalidPrivateKeysCleaner {
  /**
   * When this method returns, the database has no private keys that are known to be invalid.
   * Call it before encrypting, sending, or uploading a message, because the work that runs when
   * the app starts may not be finished yet.
   */
  suspend fun clean(context: Context) = withContext(Dispatchers.IO) {
    val keysDao = FlowCryptRoomDatabase.getDatabase(context).keysDao()
    do {
      val invalidKeys = keysDao.getAllKeysSuspend().filter { isInvalid(it) }
      val removedKeys = removeIfUnchanged(context, invalidKeys)
      notifyUser(context, removedKeys)
      //a key that was changed after it had been read must be checked again
    } while (removedKeys.size != invalidKeys.size)
  }

  /**
   * An import can replace an invalid key with a valid one in the same row after [invalidKeys] were
   * read. Such a key stays in the database together with its public keys.
   *
   * @return keys that were really removed.
   */
  @VisibleForTesting
  suspend fun removeIfUnchanged(
    context: Context,
    invalidKeys: List<KeyEntity>
  ): List<KeyEntity> {
    if (invalidKeys.isEmpty()) return emptyList()

    val roomDatabase = FlowCryptRoomDatabase.getDatabase(context)
    return roomDatabase.withTransaction {
      val removedKeys = invalidKeys.filter {
        roomDatabase.keysDao().deleteIfUnchanged(requireNotNull(it.id), it.privateKey) > 0
      }
      if (removedKeys.isEmpty()) return@withTransaction removedKeys

      //another account can have a valid private key with the same fingerprint
      val remainingFingerprints =
        roomDatabase.keysDao().getAllKeysSuspend().map { it.fingerprint }.toSet()
      roomDatabase.pubKeyDao().deleteByFingerprints(
        removedKeys.map { it.fingerprint }.toSet() - remainingFingerprints
      )
      roomDatabase.msgDao().blockUnsentEncryptedMessages()
      DraftsQuarantine.isolatePreparedDrafts(context)
      //a notification can be lost, so the app also shows a warning until the user confirms it
      roomDatabase.removedInvalidKeyDao().insertSuspend(removedKeys.map {
        RemovedInvalidKeyEntity(
          account = it.account,
          accountType = it.accountType,
          fingerprint = it.fingerprint
        )
      })

      removedKeys
    }
  }

  private fun notifyUser(context: Context, removedKeys: List<KeyEntity>) {
    val notificationManager = SystemNotificationManager(context)
    removedKeys.groupBy({ it.account }, { it.fingerprint }).forEach { (account, fingerprints) ->
      notificationManager.showInvalidPrivateKeysRemovedNotification(account, fingerprints)
    }
  }

  /**
   * A key that can't be decrypted or parsed is not treated as invalid: the error can be temporary,
   * and we must not delete a real key of the user.
   */
  private suspend fun isInvalid(keyEntity: KeyEntity): Boolean {
    return try {
      val privateKey = KeyStoreCryptoManager.decryptSuspend(keyEntity.privateKeyAsString)
      val secretKeyRings =
        PgpKey.parseKeysRaw(privateKey).pgpSecretKeyRingCollection.keyRings.asSequence().toList()
      secretKeyRings.isNotEmpty() && secretKeyRings.none { it.hasValidSecretKeyMaterial() }
    } catch (e: GeneralSecurityException) {
      ExceptionUtil.handleError(e)
      false
    } catch (e: IllegalArgumentException) {
      //KeyStoreCryptoManager throws it if the stored data has a wrong format
      ExceptionUtil.handleError(e)
      false
    } catch (e: IOException) {
      ExceptionUtil.handleError(e)
      false
    } catch (e: PGPException) {
      ExceptionUtil.handleError(e)
      false
    } catch (e: PGPRuntimeOperationException) {
      ExceptionUtil.handleError(e)
      false
    }
  }
}
