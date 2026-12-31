/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.jetpack.viewmodel

import android.app.Application
import android.content.Context
import androidx.lifecycle.viewModelScope
import com.flowcrypt.email.R
import com.flowcrypt.email.api.email.EmailUtil
import com.flowcrypt.email.api.email.FlowCryptMimeMessage
import com.flowcrypt.email.api.email.FoldersManager
import com.flowcrypt.email.api.email.JavaEmailConstants
import com.flowcrypt.email.api.email.MsgsCacheManager
import com.flowcrypt.email.api.email.gmail.GmailApiHelper
import com.flowcrypt.email.api.email.model.InitializationData
import com.flowcrypt.email.api.email.model.MessageFlag
import com.flowcrypt.email.api.email.model.OutgoingMessageInfo
import com.flowcrypt.email.api.retrofit.response.base.Result
import com.flowcrypt.email.database.MessageState
import com.flowcrypt.email.database.entity.AccountEntity
import com.flowcrypt.email.database.entity.MessageEntity
import com.flowcrypt.email.extensions.toast
import com.flowcrypt.email.jetpack.workmanager.sync.DeleteDraftsWorker
import com.flowcrypt.email.jetpack.workmanager.sync.UploadDraftsWorker
import com.flowcrypt.email.security.InvalidPrivateKeysCleaner
import com.flowcrypt.email.security.KeyStoreCryptoManager
import com.flowcrypt.email.security.pgp.PgpDecryptAndOrVerify
import com.flowcrypt.email.util.CacheManager
import com.flowcrypt.email.util.FileAndDirectoryUtils
import com.flowcrypt.email.util.coroutines.runners.ControlledRunner
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection
import org.pgpainless.PGPainless
import org.pgpainless.key.protection.PasswordBasedSecretKeyRingProtector
import org.pgpainless.util.Passphrase
import java.io.File
import java.util.Properties
import java.util.concurrent.TimeUnit

/**
 * @author Denys Bondarenko
 */
class DraftViewModel(
  existingDraftMessageEntity: MessageEntity? = null,
  private val gmailThreadId: Long? = null,
  application: Application
) : AccountViewModel(application) {
  private var sessionDraftMessageEntity: MessageEntity? = existingDraftMessageEntity
  private var draftFingerprint = DraftFingerprint()
  private var isDeleted = false

  val draftRepeatableCheckingFlow: Flow<Long> = flow {
    while (viewModelScope.isActive) {
      delay(DELAY_TIMEOUT)
      emit(System.currentTimeMillis())
    }
  }.flowOn(Dispatchers.Default)

  private val controlledRunnerForSavingDraft = ControlledRunner<Result<Boolean>>()
  private val savingDraftMutableStateFlow: MutableStateFlow<Result<Boolean>> =
    MutableStateFlow(Result.none())
  val savingDraftStateFlow: StateFlow<Result<Boolean>> =
    savingDraftMutableStateFlow.asStateFlow()

  fun getSessionDraftMessageEntity(): MessageEntity? {
    return sessionDraftMessageEntity?.copy()
  }

  fun processDraft(
    coroutineScope: CoroutineScope = viewModelScope,
    currentOutgoingMessageInfo: OutgoingMessageInfo,
    showNotification: Boolean = false,
    timeToCompare: Long = Long.MAX_VALUE
  ) {
    coroutineScope.launch {
      if (isDeleted) return@launch
      val activeAccount = roomDatabase.accountDao().getActiveAccountSuspend() ?: return@launch

      //here we enable 'drafts' functionality only for Google users who use Gmail API.
      if (!activeAccount.isGoogleSignInAccount || !activeAccount.useAPI) {
        return@launch
      }

      val context: Context = getApplication()
      val isSavingDraftNeeded = isMessageChanged(currentOutgoingMessageInfo)
      if (isSavingDraftNeeded) {
        if (showNotification) {
          withContext(Dispatchers.Main) {
            context.toast(context.getString(R.string.saving_draft))
          }
        }
        withContext(Dispatchers.IO) {
          savingDraftMutableStateFlow.value = Result.loading()
          try {
            savingDraftMutableStateFlow.value =
              controlledRunnerForSavingDraft.cancelPreviousThenRun {
                return@cancelPreviousThenRun prepareAndSaveDraftForUploading(
                  currentOutgoingMessageInfo
                )
              }
          } finally {
            UploadDraftsWorker.enqueue(getApplication())
          }
        }
      } else if (showNotification && timeToCompare < draftFingerprint.timeInMilliseconds) {
        withContext(Dispatchers.Main) {
          context.toast(context.getString(R.string.saving_draft))
        }
      }
    }
  }

  fun setupWithInitializationData(
    initializationData: InitializationData,
    timeInMilliseconds: Long,
    skipCheckingSignature: Boolean
  ) {
    draftFingerprint = DraftFingerprint(
      msgText = initializationData.body ?: "",
      msgSubject = initializationData.subject,
      toRecipients = initializationData.toAddresses.map { it.lowercase() }.toSet(),
      ccRecipients = initializationData.ccAddresses.map { it.lowercase() }.toSet(),
      bccRecipients = initializationData.bccAddresses.map { it.lowercase() }.toSet(),
      timeInMilliseconds = timeInMilliseconds,
      skipCheckingSignature = skipCheckingSignature
    )
  }

  private fun isMessageChanged(outgoingMessageInfo: OutgoingMessageInfo): Boolean {
    var isSavingDraftNeeded = false
    val currentToRecipients = outgoingMessageInfo.toRecipients?.map { internetAddress ->
      internetAddress.address.lowercase()
    }?.toSet() ?: emptySet()
    val currentCcRecipients = outgoingMessageInfo.ccRecipients?.map { internetAddress ->
      internetAddress.address.lowercase()
    }?.toSet() ?: emptySet()
    val currentBccRecipients =
      outgoingMessageInfo.bccRecipients?.map { internetAddress ->
        internetAddress.address.lowercase()
      }?.toSet() ?: emptySet()

    val isTextTheSame =
      if (outgoingMessageInfo.signature != null && !draftFingerprint.skipCheckingSignature) {
        val textWithoutSignature = removeSignature(
          message = outgoingMessageInfo.msg,
          signature = outgoingMessageInfo.signature
        )
        textWithoutSignature == draftFingerprint.msgText
      } else {
        (outgoingMessageInfo.msg ?: "") == draftFingerprint.msgText
      }

    if (!isTextTheSame
      || outgoingMessageInfo.subject != draftFingerprint.msgSubject
      || currentToRecipients != draftFingerprint.toRecipients
      || currentCcRecipients != draftFingerprint.ccRecipients
      || currentBccRecipients != draftFingerprint.bccRecipients
    ) {
      isSavingDraftNeeded = true
      draftFingerprint = DraftFingerprint(
        msgText = outgoingMessageInfo.msg ?: "",
        msgSubject = outgoingMessageInfo.subject,
        toRecipients = currentToRecipients,
        ccRecipients = currentCcRecipients,
        bccRecipients = currentBccRecipients,
      )
    }

    return isSavingDraftNeeded
  }

  private suspend fun prepareAndSaveDraftForUploading(outgoingMessageInfo: OutgoingMessageInfo): Result<Boolean> =
    withContext(Dispatchers.IO) {
      try {
        InvalidPrivateKeysCleaner.clean(getApplication())

        val activeAccount = getActiveAccountSuspend()
          ?: return@withContext Result.success(false)

        sessionDraftMessageEntity = if (sessionDraftMessageEntity == null) {
          genDraftMessageEntity(
            accountEntity = activeAccount,
            outgoingMessageInfo = outgoingMessageInfo
          )
        } else {
          roomDatabase.msgDao().getMsgById(sessionDraftMessageEntity?.id ?: Long.MIN_VALUE)
        }

        sessionDraftMessageEntity?.let { draftMessageEntity ->
          val mimeMessage = EmailUtil.genMessage(
            context = getApplication(),
            accountEntity = activeAccount,
            outgoingMsgInfo = outgoingMessageInfo,
            signingRequired = false,
            hideArmorMeta = activeAccount.clientConfiguration?.shouldHideArmorMeta() == true
          )
          MsgsCacheManager.getMsgSnapshot(draftMessageEntity.id.toString())?.getUri(0)
            ?.let { fileUri ->
              (getApplication() as Context).contentResolver?.openInputStream(fileUri)
                ?.let { inputStream ->
                  val keys = PGPSecretKeyRingCollection(
                    PGPainless.getInstance().readKey().parseKeys(activeAccount.servicePgpPrivateKey)
                      .map { it.pgpSecretKeyRing }
                  )

                  val decryptionStream = PgpDecryptAndOrVerify.genDecryptionStream(
                    srcInputStream = inputStream,
                    secretKeys = keys,
                    protector = PasswordBasedSecretKeyRingProtector.forKey(
                      keys.first(),
                      Passphrase.fromPassword(activeAccount.servicePgpPassphrase)
                    )
                  )

                  val oldVersion = FlowCryptMimeMessage(
                    Session.getInstance(Properties()),
                    decryptionStream
                  )

                  oldVersion.getHeader(JavaEmailConstants.HEADER_REFERENCES)?.firstOrNull()
                    ?.let { references ->
                      mimeMessage.setHeader(JavaEmailConstants.HEADER_REFERENCES, references)
                    }

                  oldVersion.getHeader(JavaEmailConstants.HEADER_IN_REPLY_TO)?.firstOrNull()
                    ?.let { inReplyTo ->
                      mimeMessage.setHeader(JavaEmailConstants.HEADER_IN_REPLY_TO, inReplyTo)
                    }
                }
          }
          val draftsDir = CacheManager.getDraftDirectory(getApplication())

          val currentMsgDraftDir = draftsDir.walkTopDown().firstOrNull {
            it.name == draftMessageEntity.id.toString()
          } ?: FileAndDirectoryUtils.getDir(draftMessageEntity.id.toString(), draftsDir)

          val draftFile = File(currentMsgDraftDir, "${System.currentTimeMillis()}")
          draftFile.outputStream().use { outputStream ->
            KeyStoreCryptoManager.encryptOutputStream(outputStream) { cipherOutputStream ->
              mimeMessage.writeTo(cipherOutputStream)
            }
          }

          MsgsCacheManager.storeMsg(
            key = draftMessageEntity.id.toString(),
            msg = mimeMessage as MimeMessage,
            accountEntity = activeAccount
          )
          val messageEntityWithoutStateChange = draftMessageEntity.copy(
            subject = outgoingMessageInfo.subject,
            fromAddresses = InternetAddress.toString(arrayOf(outgoingMessageInfo.from)),
            replyToAddresses = InternetAddress.toString(arrayOf(outgoingMessageInfo.from)),
            toAddresses = InternetAddress.toString(outgoingMessageInfo.toRecipients?.toTypedArray()),
            ccAddresses = InternetAddress.toString(outgoingMessageInfo.ccRecipients?.toTypedArray()),
            sentDate = mimeMessage.sentDate?.time,
            receivedDate = mimeMessage.sentDate?.time
          )

          roomDatabase.msgDao().updateSuspend(
            if (isDeleted) {
              messageEntityWithoutStateChange
            } else {
              messageEntityWithoutStateChange.copy(state = MessageState.PENDING_UPLOADING_DRAFT.value)
            }
          )
          return@withContext Result.success(true)
        } ?: return@withContext Result.success(false)
      } catch (e: Exception) {
        e.printStackTrace()
        return@withContext Result.exception(e)
      }
    }

  private suspend fun genDraftMessageEntity(
    accountEntity: AccountEntity,
    outgoingMessageInfo: OutgoingMessageInfo
  ): MessageEntity =
    withContext(Dispatchers.IO) {
      val foldersManager = FoldersManager.fromDatabaseSuspend(getApplication(), accountEntity)
      val folderDrafts =
        foldersManager.folderDrafts ?: throw IllegalStateException("Drafts folder is undefined")
      val newDraftMessageEntity = MessageEntity.genMsgEntity(
        account = accountEntity.email,
        accountType = accountEntity.accountType,
        label = folderDrafts.fullName,
        uid = outgoingMessageInfo.uid,
        info = outgoingMessageInfo,
        flags = listOf(MessageFlag.DRAFT, MessageFlag.SEEN)
      ).copy(
        state = MessageState.PENDING_UPLOADING_DRAFT.value,
        threadId = gmailThreadId,
        labelIds = GmailApiHelper.LABEL_DRAFT,
        isVisible = false
      )
      val id = roomDatabase.msgDao().insertSuspend(newDraftMessageEntity)
      return@withContext newDraftMessageEntity.copy(
        id = id,
        receivedDate = newDraftMessageEntity.sentDate
      )
    }

  fun deleteDraft(coroutineScope: CoroutineScope = viewModelScope) {
    isDeleted = true
    coroutineScope.launch {
      sessionDraftMessageEntity?.let { draftEntity ->
        roomDatabase.msgDao().updateSuspend(
          draftEntity.copy(state = MessageState.PENDING_DELETING_DRAFT.value)
        )

        val draftsDir = CacheManager.getDraftDirectory(getApplication())

        draftsDir.walkTopDown().firstOrNull {
          it.name == draftEntity.id.toString()
        }?.let { currentMsgDraftDir ->
          FileAndDirectoryUtils.deleteDir(currentMsgDraftDir)
        }

        DeleteDraftsWorker.enqueue(getApplication())
      }
    }
  }

  private data class DraftFingerprint(
    var msgText: String = "",
    var msgSubject: String? = null,
    val toRecipients: Set<String> = setOf(),
    val ccRecipients: Set<String> = setOf(),
    val bccRecipients: Set<String> = setOf(),
    val timeInMilliseconds: Long = System.currentTimeMillis(),
    val skipCheckingSignature: Boolean = false,
  )

  companion object {
    val DELAY_TIMEOUT = TimeUnit.SECONDS.toMillis(30)

    internal fun removeSignature(message: String?, signature: String): String {
      return message?.replaceFirst(
        oldValue = "\n\n$signature",
        newValue = ""
      ) ?: ""
    }
  }
}
