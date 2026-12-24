/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 */

package com.flowcrypt.email.util

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.flowcrypt.email.Constants
import com.flowcrypt.email.api.email.EmailUtil
import com.flowcrypt.email.api.email.model.AttachmentInfo
import com.flowcrypt.email.extensions.java.lang.printStackTraceIfDebugOnly
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * Copies attachments that other apps share with FlowCrypt to the draft cache directory.
 *
 * The content provider behind a shared [Uri] is untrusted: it can report a wrong size, send endless
 * data, throw any exception that Binder can deliver, or never answer at all.
 */
object SharedAttachmentsLoader {
  sealed interface Result {
    data class Loaded(val attachmentInfo: AttachmentInfo) : Result
    data object SizeLimitExceeded : Result
    data object Unavailable : Result
  }

  /**
   * A call to a provider that never answers occupies its thread until that provider dies, even if the
   * loading was cancelled. These threads are created on demand in addition to the threads of
   * [Dispatchers.IO] that the whole app shares. The limit is high, so that a few hung calls don't
   * prevent other attachments from being loaded.
   */
  private val providerCallsDispatcher = Dispatchers.IO.limitedParallelism(64)

  /**
   * Every copy gets its own directory with a random name. A path is never used again, so the access
   * to a previewed file that was given to another app can't give access to a later attachment.
   *
   * @param existingAttachments The attachments that already use a part of the total size limit.
   */
  suspend fun load(
    context: Context,
    uri: Uri,
    existingAttachments: List<AttachmentInfo>
  ): Result {
    val directory =
      File(File(context.cacheDir, Constants.DRAFT_CACHE_DIR), UUID.randomUUID().toString())
    var isLoaded = false
    try {
      val result = withContext(providerCallsDispatcher) {
        loadSafely(context, uri, existingAttachments, directory)
      }
      isLoaded = result is Result.Loaded
      return result
    } finally {
      //cancellation can drop the result even after the file was copied completely
      if (!isLoaded) {
        directory.deleteRecursively()
      }
    }
  }

  /**
   * Delete the copy of an attachment that was loaded, but wasn't added to the message.
   */
  fun deleteCopy(loaded: Result.Loaded) {
    loaded.attachmentInfo.uri?.path?.let { File(it).parentFile?.deleteRecursively() }
  }

  private suspend fun loadSafely(
    context: Context,
    uri: Uri,
    existingAttachments: List<AttachmentInfo>,
    directory: File
  ): Result = coroutineScope {
    try {
      loadInternal(context, uri, existingAttachments, directory)
    } catch (e: AttachmentSizeUtils.LimitExceededException) {
      e.printStackTraceIfDebugOnly()
      Result.SizeLimitExceeded
    } catch (e: IOException) {
      //closing the stream on cancellation also ends up here
      ensureActive()
      e.printStackTraceIfDebugOnly()
      Result.Unavailable
    } catch (e: RuntimeException) {
      //Binder rethrows exceptions of the provider here, e.g. SecurityException if the access to the
      //URI wasn't granted. CancellationException is a RuntimeException too, so rethrow it.
      ensureActive()
      e.printStackTraceIfDebugOnly()
      Result.Unavailable
    }
  }

  private suspend fun loadInternal(
    context: Context,
    uri: Uri,
    existingAttachments: List<AttachmentInfo>,
    directory: File
  ): Result {
    //other schemes, e.g. file://, could point to private files of the app
    if (!ContentResolver.SCHEME_CONTENT.equals(uri.scheme, ignoreCase = true)) {
      return Result.Unavailable
    }

    val attachmentInfo = EmailUtil.getAttInfoFromUri(context, uri) ?: return Result.Unavailable
    if (!AttachmentSizeUtils.canAddAttachment(existingAttachments, attachmentInfo)) {
      return Result.SizeLimitExceeded
    }

    val inputStream = context.contentResolver.openInputStream(uri) ?: return Result.Unavailable
    val file = inputStream.closeOnCancellation {
      val destination = createDestinationFile(directory, attachmentInfo.getSafeName())
      AttachmentSizeUtils.copyToFileWithLimit(
        input = inputStream,
        destination = destination,
        maxBytes = AttachmentSizeUtils.getRemainingBytes(existingAttachments)
      )
      destination
    }

    return Result.Loaded(
      attachmentInfo.copy(uri = Uri.fromFile(file), encodedSize = file.length())
    )
  }

  private fun createDestinationFile(directory: File, fileName: String): File {
    if (!directory.mkdirs()) {
      throw IOException("Create cache directory ${directory.name} failed!")
    }
    return FileAndDirectoryUtils.getFileInsideDir(directory, fileName)
  }

  /**
   * Cancellation doesn't interrupt a blocked [InputStream.read], but closing the stream from another
   * thread does.
   */
  private suspend fun <T> InputStream.closeOnCancellation(block: () -> T): T = use { stream ->
    coroutineScope {
      val closer = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try {
          awaitCancellation()
        } finally {
          stream.close()
        }
      }

      try {
        block()
      } finally {
        closer.cancel()
      }
    }
  }
}
