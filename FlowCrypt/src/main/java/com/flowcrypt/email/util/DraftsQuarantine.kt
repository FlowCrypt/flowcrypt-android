/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.util

import android.content.Context
import com.flowcrypt.email.api.email.JavaEmailConstants
import com.flowcrypt.email.api.email.model.MessageFlag
import com.flowcrypt.email.database.FlowCryptRoomDatabase
import com.flowcrypt.email.database.MessageState
import com.flowcrypt.email.database.entity.MessageEntity
import com.flowcrypt.email.extensions.jakarta.mail.hasPgp
import com.flowcrypt.email.extensions.jakarta.mail.hasPgpThings
import com.flowcrypt.email.jetpack.workmanager.sync.UploadDraftsWorker
import com.flowcrypt.email.security.KeyStoreCryptoManager
import com.flowcrypt.email.util.exception.ExceptionUtil
import jakarta.mail.MessagingException
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.util.Properties

/**
 * [UploadDraftsWorker] uploads files that were encrypted when the draft was saved. If the app stops
 * trusting a key, such files must not be uploaded anymore, because they can be encrypted for it.
 *
 * The text of a draft may exist only in these files, so they are not deleted. The user finds them
 * in the Outbox as blocked messages.
 */
object DraftsQuarantine {
  private const val DIRECTORY_QUARANTINE = "drafts_quarantine"
  private const val ID_SEPARATOR = "_"

  /**
   * Move all drafts that wait for uploading to a place where [UploadDraftsWorker] can't find them.
   *
   * Call it before the transaction that removes the keys is committed. If the app is stopped
   * between these steps, the keys are still in the database, and everything is done again.
   */
  fun isolatePreparedDrafts(context: Context) {
    val quarantine = getQuarantineDirectory(context)
    FileAndDirectoryUtils.getFilesInDir(CacheManager.getDraftDirectory(context)).forEach {
      val isolatedDraft = File(quarantine, it.name + ID_SEPARATOR + System.currentTimeMillis())
      if (!it.renameTo(isolatedDraft)) {
        //it is better to lose the last changes of a draft than to upload them
        FileAndDirectoryUtils.deleteFile(it)
      }
    }
  }

  /**
   * Show encrypted drafts in the Outbox as blocked messages, and return other drafts to the upload
   * queue. A draft that can't be processed stays in quarantine until the next call.
   */
  suspend fun processIsolatedDrafts(context: Context) = withContext(Dispatchers.IO) {
    FileAndDirectoryUtils.getFilesInDir(getQuarantineDirectory(context)).forEach {
      try {
        processIsolatedDraft(context, it)
      } catch (e: IllegalArgumentException) {
        //KeyStoreCryptoManager throws it if the stored data has a wrong format
        ExceptionUtil.handleError(e)
      } catch (e: IOException) {
        ExceptionUtil.handleError(e)
      } catch (e: MessagingException) {
        ExceptionUtil.handleError(e)
      } catch (e: GeneralSecurityException) {
        ExceptionUtil.handleError(e)
      }
    }
  }

  private suspend fun processIsolatedDraft(context: Context, isolatedDraft: File) {
    val draftId = isolatedDraft.name.substringBefore(ID_SEPARATOR)
    val draftEntity = draftId.toLongOrNull()?.let {
      FlowCryptRoomDatabase.getDatabase(context).msgDao().getMsgById(it)
    }
    val lastVersion =
      FileAndDirectoryUtils.getFilesInDir(isolatedDraft).maxByOrNull { it.lastModified() }

    if (draftEntity != null && lastVersion != null
      && draftEntity.msgState != MessageState.PENDING_DELETING_DRAFT
    ) {
      val mimeMessage =
        KeyStoreCryptoManager.getCipherInputStream(lastVersion.inputStream()).use {
          MimeMessage(Session.getInstance(Properties()), it)
        }

      if (mimeMessage.hasPgp() || mimeMessage.hasPgpThings()) {
        addBlockedMessageToOutbox(context, draftEntity, lastVersion.lastModified(), mimeMessage)
      } else if (isolatedDraft.renameTo(File(CacheManager.getDraftDirectory(context), draftId))) {
        UploadDraftsWorker.enqueue(context)
        return
      }
    }

    FileAndDirectoryUtils.deleteDir(isolatedDraft)
  }

  /**
   * [uid] must be the same for the same draft. If the app is stopped before the draft is removed
   * from quarantine, the next call replaces the message instead of adding one more.
   */
  private suspend fun addBlockedMessageToOutbox(
    context: Context,
    draftEntity: MessageEntity,
    uid: Long,
    mimeMessage: MimeMessage
  ) {
    val messageDao = FlowCryptRoomDatabase.getDatabase(context).msgDao()
    val blockedMessage = draftEntity.copy(
      id = null,
      folder = JavaEmailConstants.FOLDER_OUTBOX,
      uid = uid,
      flags = MessageFlag.SEEN.value,
      isEncrypted = true,
      state = MessageState.ERROR_ENCRYPTED_FOR_INVALID_KEY.value,
      threadId = null,
      historyId = null,
      draftId = null,
      labelIds = null,
      isVisible = true
    )
    messageDao.insertWithReplaceSuspend(blockedMessage)
    val id = messageDao.getMsgSuspend(
      account = blockedMessage.account,
      folder = blockedMessage.folder,
      uid = uid
    )?.id ?: return
    OutgoingMessagesManager.enqueueOutgoingMessage(context, id, mimeMessage)
    draftEntity.id?.let {
      messageDao.changeStateIfUnchanged(
        id = it,
        expectedState = MessageState.PENDING_UPLOADING_DRAFT.value,
        newState = MessageState.NONE.value
      )
    }
  }

  private fun getQuarantineDirectory(context: Context): File =
    FileAndDirectoryUtils.getDir(DIRECTORY_QUARANTINE, context.cacheDir)
}
