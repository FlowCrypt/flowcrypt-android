/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.jetpack.workmanager

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.flowcrypt.email.TestConstants
import com.flowcrypt.email.api.email.EmailUtil
import com.flowcrypt.email.api.email.JavaEmailConstants
import com.flowcrypt.email.api.email.model.OutgoingMessageInfo
import com.flowcrypt.email.database.FlowCryptRoomDatabase
import com.flowcrypt.email.database.MessageState
import com.flowcrypt.email.database.entity.MessageEntity
import com.flowcrypt.email.database.entity.RecipientEntity
import com.flowcrypt.email.jetpack.workmanager.sync.UploadDraftsWorker
import com.flowcrypt.email.model.MessageEncryptionType
import com.flowcrypt.email.rules.AddAccountToDatabaseRule
import com.flowcrypt.email.rules.AddPrivateKeyToDatabaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.rules.FlowCryptMockWebServerRule
import com.flowcrypt.email.rules.GrantPermissionRuleChooser
import com.flowcrypt.email.rules.RetryRule
import com.flowcrypt.email.security.KeyStoreCryptoManager
import com.flowcrypt.email.ui.base.BaseGmailApiTest
import com.flowcrypt.email.util.CacheManager
import com.flowcrypt.email.util.FileAndDirectoryUtils
import com.flowcrypt.email.util.InvalidPrivateKeysGenerator
import com.flowcrypt.email.util.OutgoingMessagesManager
import com.flowcrypt.email.util.PrivateKeysManager
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.gmail.model.Draft
import com.google.api.services.gmail.model.Message
import jakarta.mail.internet.InternetAddress
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicInteger

@MediumTest
@RunWith(AndroidJUnit4::class)
class UploadDraftsWorkerTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val roomDatabase = FlowCryptRoomDatabase.getDatabase(context)
  private val accountEntity = BaseGmailApiTest.BASE_ACCOUNT_ENTITY
  private val addPrivateKeyToDatabaseRule = AddPrivateKeyToDatabaseRule(accountEntity)
  private val foreignKey = PrivateKeysManager.getPgpKeyDetailsFromAssets(
    "pgp/default@flowcrypt.test_secondKey_prv_strong.asc"
  )
  private val uploadedDraftsCount = AtomicInteger()
  private val mockWebServerRule = FlowCryptMockWebServerRule(
    TestConstants.MOCK_WEB_SERVER_PORT,
    object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.path.orEmpty()
        val body = when {
          request.method == "POST" && path.startsWith("/gmail/v1/users/me/drafts") -> {
            uploadedDraftsCount.incrementAndGet()
            Draft().apply {
              factory = GsonFactory.getDefaultInstance()
              id = "r1"
              message = genServerMessage()
            }.toString()
          }

          path.startsWith("/gmail/v1/users/me/messages/$SERVER_ID") ->
            genServerMessage().toString()

          else -> return MockResponse().setResponseCode(HttpURLConnection.HTTP_NOT_FOUND)
        }
        return MockResponse().setResponseCode(HttpURLConnection.HTTP_OK).setBody(body)
      }
    })

  @get:Rule
  var ruleChain: TestRule = RuleChain
    .outerRule(RetryRule.DEFAULT)
    .around(ClearAppSettingsRule())
    .around(GrantPermissionRuleChooser.grant(android.Manifest.permission.POST_NOTIFICATIONS))
    .around(mockWebServerRule)
    .around(AddAccountToDatabaseRule(accountEntity))
    .around(addPrivateKeyToDatabaseRule)

  @Before
  @After
  fun deleteDrafts() {
    FileAndDirectoryUtils.cleanDir(CacheManager.getDraftDirectory(context))
    uploadedDraftsCount.set(0)
  }

  @Test
  fun testUploadDraftWhenAllKeysAreValid() = runBlocking {
    val draft = addPreparedDraft(MessageEncryptionType.ENCRYPTED)

    runWorker<UploadDraftsWorker>()

    assertEquals(1, uploadedDraftsCount.get())
    assertFalse(draft.file.exists())
  }

  /**
   * [UploadDraftsWorker] can start before [InvalidPrivateKeysCleanerWorker].
   */
  @Test
  fun testDoNotUploadDraftEncryptedForInvalidKey() = runBlocking {
    InvalidPrivateKeysGenerator.saveStubToDatabase(accountEntity, foreignKey)
    roomDatabase.recipientDao().insertSuspend(RecipientEntity(email = accountEntity.email))
    roomDatabase.pubKeyDao().insertSuspend(foreignKey.toPublicKeyEntity(accountEntity.email))
    val draft = addPreparedDraft(MessageEncryptionType.ENCRYPTED)

    runWorker<UploadDraftsWorker>()

    assertEquals(0, uploadedDraftsCount.get())
    assertFalse(draft.file.exists())

    //the user must be able to find the text of the draft
    repeat(2) { runWorker<InvalidPrivateKeysCleanerWorker>() }

    val blockedMessage = roomDatabase.msgDao().getAllOutboxMessages().single()
    assertEquals(MessageState.ERROR_ENCRYPTED_FOR_INVALID_KEY, blockedMessage.msgState)
    assertEquals(SUBJECT, blockedMessage.subject)
    assertTrue(blockedMessage.isVisible)
    val savedMessage = OutgoingMessagesManager.getOutgoingMessageFromFile(
      context, requireNotNull(blockedMessage.id)
    )
    assertTrue(EmailUtil.hasEncryptedData(savedMessage?.decodeToString()))
    assertEquals(MessageState.NONE, roomDatabase.msgDao().getMsgById(draft.id)?.msgState)

    runWorker<UploadDraftsWorker>()
    assertEquals(0, uploadedDraftsCount.get())
  }

  @Test
  fun testUploadPlainDraftAfterInvalidKeyIsRemoved() = runBlocking {
    InvalidPrivateKeysGenerator.saveStubToDatabase(accountEntity, foreignKey)
    addPreparedDraft(MessageEncryptionType.STANDARD)

    runWorker<InvalidPrivateKeysCleanerWorker>()
    runWorker<UploadDraftsWorker>()

    assertTrue(uploadedDraftsCount.get() > 0)
    assertEquals(emptyList<MessageEntity>(), roomDatabase.msgDao().getAllOutboxMessages())
  }

  private suspend inline fun <reified T : ListenableWorker> runWorker() {
    val worker = TestListenableWorkerBuilder<T>(context).build() as BaseWorker
    assertEquals(ListenableWorker.Result.success(), worker.doWork())
  }

  private suspend fun addPreparedDraft(encryptionType: MessageEncryptionType): PreparedDraft {
    val address = InternetAddress(accountEntity.email)
    val outgoingMessageInfo = OutgoingMessageInfo(
      account = accountEntity.email,
      accountType = accountEntity.accountType,
      subject = SUBJECT,
      msg = "Text of the draft",
      toRecipients = listOf(address),
      from = address,
      encryptionType = encryptionType
    )
    val id = roomDatabase.msgDao().insertSuspend(
      MessageEntity.genMsgEntity(
        account = accountEntity.email,
        accountType = accountEntity.accountType,
        label = JavaEmailConstants.FOLDER_DRAFT,
        uid = 1,
        info = outgoingMessageInfo
      ).copy(state = MessageState.PENDING_UPLOADING_DRAFT.value, isVisible = false)
    )
    val mimeMessage = EmailUtil.genMessage(
      context = context,
      accountEntity = accountEntity,
      outgoingMsgInfo = outgoingMessageInfo,
      signingRequired = false
    )
    val directory =
      FileAndDirectoryUtils.getDir(id.toString(), CacheManager.getDraftDirectory(context))
    val file = File(directory, "${System.currentTimeMillis()}")
    file.outputStream().use { outputStream ->
      KeyStoreCryptoManager.encryptOutputStream(outputStream) { mimeMessage.writeTo(it) }
    }
    return PreparedDraft(id, file)
  }

  private data class PreparedDraft(val id: Long, val file: File)

  companion object {
    private const val SUBJECT = "Prepared draft"
    private const val SERVER_ID = "5555555555555551"

    private fun genServerMessage() = Message().apply {
      factory = GsonFactory.getDefaultInstance()
      id = SERVER_ID
      threadId = SERVER_ID
      historyId = 1.toBigInteger()
    }
  }
}
