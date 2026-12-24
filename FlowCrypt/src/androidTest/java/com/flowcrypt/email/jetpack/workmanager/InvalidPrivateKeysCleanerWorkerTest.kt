/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.jetpack.workmanager

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.flowcrypt.email.api.email.JavaEmailConstants
import com.flowcrypt.email.database.FlowCryptRoomDatabase
import com.flowcrypt.email.database.MessageState
import com.flowcrypt.email.database.entity.KeyEntity
import com.flowcrypt.email.database.entity.MessageEntity
import com.flowcrypt.email.database.entity.RecipientEntity
import com.flowcrypt.email.rules.AddAccountToDatabaseRule
import com.flowcrypt.email.rules.AddPrivateKeyToDatabaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.rules.GrantPermissionRuleChooser
import com.flowcrypt.email.rules.RetryRule
import com.flowcrypt.email.security.InvalidPrivateKeysCleaner
import com.flowcrypt.email.security.KeyStoreCryptoManager
import com.flowcrypt.email.ui.notifications.SystemNotificationManager
import com.flowcrypt.email.util.InvalidPrivateKeysGenerator
import com.flowcrypt.email.util.PrivateKeysManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@MediumTest
@RunWith(AndroidJUnit4::class)
class InvalidPrivateKeysCleanerWorkerTest {
  private val addAccountToDatabaseRule = AddAccountToDatabaseRule()
  private val addPrivateKeyToDatabaseRule = AddPrivateKeyToDatabaseRule()
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val roomDatabase = FlowCryptRoomDatabase.getDatabase(context)
  private val validKey = addPrivateKeyToDatabaseRule.pgpKeyRingDetails
  private val foreignKey = PrivateKeysManager.getPgpKeyDetailsFromAssets(
    "pgp/default@flowcrypt.test_secondKey_prv_strong.asc"
  )

  @get:Rule
  var ruleChain: TestRule = RuleChain
    .outerRule(RetryRule.DEFAULT)
    .around(ClearAppSettingsRule())
    .around(GrantPermissionRuleChooser.grant(android.Manifest.permission.POST_NOTIFICATIONS))
    .around(addAccountToDatabaseRule)
    .around(addPrivateKeyToDatabaseRule)

  @Before
  fun cancelNotificationsOfPreviousTests() {
    context.getSystemService(NotificationManager::class.java).cancelAll()
  }

  @Test
  fun testRemoveInvalidPrivateKeyAndItsPublicKeys() = runBlocking {
    InvalidPrivateKeysGenerator.saveStubToDatabase(addAccountToDatabaseRule.account, foreignKey)
    for (email in RECIPIENTS) {
      roomDatabase.recipientDao().insertSuspend(RecipientEntity(email = email))
      roomDatabase.pubKeyDao().insertSuspend(validKey.toPublicKeyEntity(email))
      roomDatabase.pubKeyDao().insertSuspend(foreignKey.toPublicKeyEntity(email))
    }

    runWorker()

    assertEquals(listOf(validKey.fingerprint), getFingerprintsOfPrivateKeys())
    for (email in RECIPIENTS) {
      assertEquals(
        listOf(validKey.fingerprint),
        roomDatabase.pubKeyDao().getPublicKeysByRecipient(email).map { it.fingerprint }
      )
    }
    assertTrue(isWarningShown())
    assertEquals(listOf(foreignKey.fingerprint), getFingerprintsOfRemovedKeys())
  }

  @Test
  fun testKeepKeyThatCanNotBeParsed() = runBlocking {
    val brokenKey = foreignKey.copy(passphraseType = KeyEntity.PassphraseType.DATABASE)
      .toKeyEntity(addAccountToDatabaseRule.account)
      .copy(privateKey = KeyStoreCryptoManager.encrypt("broken key").toByteArray())
    roomDatabase.keysDao().insertSuspend(brokenKey)

    runWorker()

    assertEquals(
      setOf(validKey.fingerprint, foreignKey.fingerprint),
      getFingerprintsOfPrivateKeys().toSet()
    )
    assertFalse(isWarningShown())
    assertEquals(emptyList<String>(), getFingerprintsOfRemovedKeys())
  }

  @Test
  fun testKeepValidKeyThatReplacedInvalidOneBeforeDeletion() = runBlocking {
    val keysDao = roomDatabase.keysDao()
    InvalidPrivateKeysGenerator.saveStubToDatabase(addAccountToDatabaseRule.account, foreignKey)
    val recipient = RECIPIENTS.first()
    roomDatabase.recipientDao().insertSuspend(RecipientEntity(email = recipient))
    roomDatabase.pubKeyDao().insertSuspend(foreignKey.toPublicKeyEntity(recipient))
    val invalidKeys = keysDao.getAllKeysSuspend().filter { it.fingerprint == foreignKey.fingerprint }

    //the user imports a valid copy of the same key, and it is saved to the same row
    val restoredKey = invalidKeys.single().copy(
      privateKey = KeyStoreCryptoManager.encrypt(foreignKey.privateKey).toByteArray()
    )
    keysDao.updateSuspend(restoredKey)

    val removedKeys = InvalidPrivateKeysCleaner.removeIfUnchanged(context, invalidKeys)

    assertEquals(emptyList<KeyEntity>(), removedKeys)
    assertTrue(restoredKey in keysDao.getAllKeysSuspend())
    assertEquals(emptyList<String>(), getFingerprintsOfRemovedKeys())
    assertEquals(
      listOf(foreignKey.fingerprint),
      roomDatabase.pubKeyDao().getPublicKeysByRecipient(recipient).map { it.fingerprint }
    )
  }

  @Test
  fun testBlockOnlyUnsentEncryptedMessages() = runBlocking {
    InvalidPrivateKeysGenerator.saveStubToDatabase(addAccountToDatabaseRule.account, foreignKey)
    val unsentStates = listOf(
      MessageState.NEW,
      MessageState.QUEUED,
      MessageState.SENDING,
      MessageState.NEW_FORWARDED,
      MessageState.NEW_PASSWORD_PROTECTED,
      MessageState.AUTH_FAILURE,
      MessageState.ERROR_SENDING_FAILED,
      MessageState.ERROR_PASSWORD_PROTECTED
    )
    val sentStates = listOf(
      MessageState.SENT,
      MessageState.SENT_WITHOUT_LOCAL_COPY,
      MessageState.QUEUED_MAKE_COPY_IN_SENT_FOLDER,
      MessageState.ERROR_COPY_NOT_SAVED_IN_SENT_FOLDER
    )
    val unsentIds = unsentStates.map { addOutgoingMessage(it) }
    val sentIds = sentStates.map { addOutgoingMessage(it) }
    val plainMessageId = addOutgoingMessage(MessageState.QUEUED, isEncrypted = false)

    runWorker()

    assertEquals(
      unsentStates.map { MessageState.ERROR_ENCRYPTED_FOR_INVALID_KEY },
      unsentIds.map { getMessageState(it) }
    )
    assertEquals(sentStates, sentIds.map { getMessageState(it) })
    assertEquals(MessageState.QUEUED, getMessageState(plainMessageId))
  }

  /**
   * [MessagesSenderWorker] can start before [InvalidPrivateKeysCleanerWorker].
   */
  @Test
  fun testSenderDoesNotSendMessageEncryptedForInvalidKey() = runBlocking {
    InvalidPrivateKeysGenerator.saveStubToDatabase(addAccountToDatabaseRule.account, foreignKey)
    val id = addOutgoingMessage(MessageState.QUEUED)

    val worker = TestListenableWorkerBuilder<MessagesSenderWorker>(context).build()

    assertEquals(ListenableWorker.Result.success(), worker.doWork())
    assertEquals(MessageState.ERROR_ENCRYPTED_FOR_INVALID_KEY, getMessageState(id))
    assertEquals(listOf(validKey.fingerprint), getFingerprintsOfPrivateKeys())
  }

  @Test
  fun testDoNotBlockMessagesWhenAllKeysAreValid() = runBlocking {
    val id = addOutgoingMessage(MessageState.QUEUED)

    runWorker()

    assertEquals(MessageState.QUEUED, getMessageState(id))
  }

  private suspend fun addOutgoingMessage(state: MessageState, isEncrypted: Boolean = true): Long {
    val account = addAccountToDatabaseRule.account
    return roomDatabase.msgDao().insertSuspend(
      MessageEntity(
        account = account.email,
        accountType = account.accountType,
        folder = JavaEmailConstants.FOLDER_OUTBOX,
        uid = roomDatabase.msgDao().getAllOutboxMessages().size + 1L,
        state = state.value,
        isEncrypted = isEncrypted
      )
    )
  }

  private suspend fun getMessageState(id: Long) = roomDatabase.msgDao().getMsgById(id)?.msgState

  private suspend fun runWorker() {
    val worker = TestListenableWorkerBuilder<InvalidPrivateKeysCleanerWorker>(context).build()
    assertEquals(ListenableWorker.Result.success(), worker.doWork())
  }

  private suspend fun getFingerprintsOfPrivateKeys() =
    roomDatabase.keysDao().getAllKeysSuspend().map { it.fingerprint }

  private suspend fun getFingerprintsOfRemovedKeys() =
    roomDatabase.removedInvalidKeyDao().getAllFlow().first().map { it.fingerprint }

  private fun isWarningShown(): Boolean {
    val notificationManager = context.getSystemService(NotificationManager::class.java)
    return notificationManager.activeNotifications.any {
      it.id == SystemNotificationManager.NOTIFICATION_ID_INVALID_PRIVATE_KEYS_REMOVED
    }
  }

  companion object {
    private val RECIPIENTS = listOf("default@flowcrypt.test", "contact@flowcrypt.test")
  }
}
