/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 */

package com.flowcrypt.email.service

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.flowcrypt.email.Constants
import com.flowcrypt.email.api.email.JavaEmailConstants
import com.flowcrypt.email.api.email.model.AttachmentInfo
import com.flowcrypt.email.api.email.model.OutgoingMessageInfo
import com.flowcrypt.email.database.FlowCryptRoomDatabase
import com.flowcrypt.email.model.MessageEncryptionType
import com.flowcrypt.email.providers.MaliciousAttachmentsProvider
import com.flowcrypt.email.rules.AddAccountToDatabaseRule
import com.flowcrypt.email.rules.AddPrivateKeyToDatabaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.util.AttachmentSizeUtils
import jakarta.mail.Flags
import jakarta.mail.internet.InternetAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.io.File
import kotlin.random.Random

/**
 * Checks that the attachment size limit is applied to the actual data when a message is being sent.
 */
@MediumTest
@RunWith(AndroidJUnit4::class)
class ProcessingOutgoingMessageInfoHelperTest {
  private val context: Context = ApplicationProvider.getApplicationContext()
  private val addAccountToDatabaseRule = AddAccountToDatabaseRule()

  @get:Rule
  val ruleChain: TestRule = RuleChain
    .outerRule(ClearAppSettingsRule())
    .around(addAccountToDatabaseRule)
    .around(AddPrivateKeyToDatabaseRule())

  @Test
  fun testStandardMessageRejectsEndlessAttachment() {
    checkEndlessAttachmentIsRejected(MessageEncryptionType.STANDARD)
  }

  @Test
  fun testEncryptedMessageRejectsEndlessAttachment() {
    checkEndlessAttachmentIsRejected(MessageEncryptionType.ENCRYPTED)
  }

  @Test
  fun testStandardMessageRejectsAttachmentsThatExceedLimitTogether() {
    checkAttachmentsThatExceedLimitTogetherAreRejected(MessageEncryptionType.STANDARD)
  }

  @Test
  fun testEncryptedMessageRejectsAttachmentsThatExceedLimitTogether() {
    checkAttachmentsThatExceedLimitTogetherAreRejected(MessageEncryptionType.ENCRYPTED)
  }

  /**
   * The compose screen accepts such an attachment, so it must be possible to send it, even though its
   * encrypted version is larger than the limit.
   */
  @Test
  fun testEncryptedMessageAcceptsLargestAttachmentAllowedByComposeScreen() {
    val attachment = createDraftAttachment("largest.bin", (LIMIT - 1).toInt())

    val cachedFiles = process(MessageEncryptionType.ENCRYPTED, attachment)

    assertEquals(listOf("largest.bin.${Constants.PGP_FILE_EXT}"), cachedFiles.map { it.name })
  }

  private fun checkEndlessAttachmentIsRejected(encryptionType: MessageEncryptionType) {
    val attachment = AttachmentInfo(
      name = MaliciousAttachmentsProvider.ENDLESS_DATA,
      encodedSize = 1,
      uri = MaliciousAttachmentsProvider.uriFor(MaliciousAttachmentsProvider.ENDLESS_DATA)
    )

    assertThrows(AttachmentSizeUtils.LimitExceededException::class.java) {
      process(encryptionType, attachment)
    }
    assertEquals(emptyList<File>(), getCachedFiles())
  }

  private fun checkAttachmentsThatExceedLimitTogetherAreRejected(
    encryptionType: MessageEncryptionType
  ) {
    val half = (LIMIT / 2).toInt()
    val first = createDraftAttachment("first.bin", half)
    val second = createDraftAttachment("second.bin", half + 1)

    assertThrows(AttachmentSizeUtils.LimitExceededException::class.java) {
      process(encryptionType, first, second)
    }
  }

  private fun createDraftAttachment(name: String, size: Int): AttachmentInfo {
    val directory = File(context.cacheDir, Constants.DRAFT_CACHE_DIR).apply { mkdirs() }
    //random data can't be compressed
    val file = File(directory, name).apply { writeBytes(Random.nextBytes(size)) }
    return AttachmentInfo(name = name, encodedSize = file.length(), uri = Uri.fromFile(file))
  }

  private fun process(
    encryptionType: MessageEncryptionType,
    vararg attachments: AttachmentInfo
  ): List<File> = runBlocking {
    val account = addAccountToDatabaseRule.account
    val address = InternetAddress(account.email)
    val uid = 1L
    val outgoingMessageInfo = OutgoingMessageInfo(
      account = account.email,
      accountType = account.accountType,
      subject = "subject",
      msg = "message",
      toRecipients = listOf(address),
      from = address,
      atts = attachments.mapIndexed { index, attachmentInfo ->
        attachmentInfo.copy(
          email = account.email,
          folder = JavaEmailConstants.FOLDER_OUTBOX,
          uid = uid,
          path = index.toString()
        )
      },
      encryptionType = encryptionType,
      uid = uid
    )
    val messageEntity = outgoingMessageInfo.toMessageEntity(
      folder = JavaEmailConstants.FOLDER_OUTBOX,
      flags = Flags(Flags.Flag.SEEN)
    )
    val id = FlowCryptRoomDatabase.getDatabase(context).msgDao().insertSuspend(messageEntity)

    ProcessingOutgoingMessageInfoHelper.process(
      context = context,
      originalOutgoingMessageInfo = outgoingMessageInfo,
      messageEntity = messageEntity.copy(id = id)
    )
    getCachedFiles()
  }

  private fun getCachedFiles(): List<File> =
    File(context.cacheDir, Constants.ATTACHMENTS_CACHE_DIR).walkTopDown()
      .filter { it.isFile }.toList()

  companion object {
    private const val LIMIT = Constants.MAX_TOTAL_ATTACHMENT_SIZE_IN_BYTES
  }
}
