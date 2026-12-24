/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.jetpack.viewmodel

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.flowcrypt.email.api.email.JavaEmailConstants
import com.flowcrypt.email.database.FlowCryptRoomDatabase
import com.flowcrypt.email.database.MessageState
import com.flowcrypt.email.database.entity.MessageEntity
import com.flowcrypt.email.rules.AddAccountToDatabaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@MediumTest
@RunWith(AndroidJUnit4::class)
class MessagesViewModelRetrySendingTest {
  private val application = ApplicationProvider.getApplicationContext<Application>()
  private val messageDao = FlowCryptRoomDatabase.getDatabase(application).msgDao()
  private val addAccountToDatabaseRule = AddAccountToDatabaseRule()

  @get:Rule
  var ruleChain: TestRule = RuleChain
    .outerRule(ClearAppSettingsRule())
    .around(addAccountToDatabaseRule)

  /**
   * The first message is blocked while the retry dialog is open. The second one shows that the
   * first request is already processed, because database changes are made one by one.
   */
  @Test
  fun testRetryOnlyMessageThatIsNotBlocked() = runBlocking {
    val blockedMessage = addFailedMessage(uid = 1)
    messageDao.blockUnsentEncryptedMessages()
    val failedMessage = addFailedMessage(uid = 2)
    val viewModel = withContext(Dispatchers.Main) { MessagesViewModel(application) }

    val isObserving = CompletableDeferred<Unit>()
    val newState = async(Dispatchers.IO) {
      messageDao.getMessageByIdFlow(requireNotNull(failedMessage.id))
        .filterNotNull()
        .onEach { isObserving.complete(Unit) }
        .first { it.msgState != MessageState.ERROR_SENDING_FAILED }
        .msgState
    }
    withTimeout(TIMEOUT) { isObserving.await() }
    withContext(Dispatchers.Main) {
      viewModel.retrySending(blockedMessage)
      viewModel.retrySending(failedMessage)
    }

    assertEquals(MessageState.QUEUED, withTimeout(TIMEOUT) { newState.await() })
    assertEquals(
      MessageState.ERROR_ENCRYPTED_FOR_INVALID_KEY,
      messageDao.getMsgById(requireNotNull(blockedMessage.id))?.msgState
    )
  }

  private suspend fun addFailedMessage(uid: Long): MessageEntity {
    val account = addAccountToDatabaseRule.account
    val id = messageDao.insertSuspend(
      MessageEntity(
        account = account.email,
        accountType = account.accountType,
        folder = JavaEmailConstants.FOLDER_OUTBOX,
        uid = uid,
        state = MessageState.ERROR_SENDING_FAILED.value,
        isEncrypted = true
      )
    )
    return requireNotNull(messageDao.getMsgById(id))
  }

  companion object {
    private val TIMEOUT = TimeUnit.SECONDS.toMillis(20)
  }
}
