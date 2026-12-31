/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 */

package com.flowcrypt.email.jetpack.viewmodel

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import com.flowcrypt.email.Constants
import com.flowcrypt.email.api.email.model.AttachmentInfo
import com.flowcrypt.email.providers.MaliciousAttachmentsProvider
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.util.FileAndDirectoryUtils
import com.flowcrypt.email.util.SharedAttachmentsLoader
import com.flowcrypt.email.util.TestGeneralUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.microseconds

/**
 * Checks races between loading shared attachments and actions of the user.
 */
@MediumTest
@RunWith(AndroidJUnit4::class)
class ComposeMsgViewModelSharedAttachmentsTest {
  @get:Rule
  val clearAppSettingsRule = ClearAppSettingsRule()

  private val application: Application = ApplicationProvider.getApplicationContext()
  private val draftCacheDir = File(application.cacheDir, Constants.DRAFT_CACHE_DIR)
  private lateinit var viewModel: ComposeMsgViewModel
  private lateinit var sharedFile: File
  private lateinit var sharedUri: Uri

  @Before
  fun setUp() {
    sharedFile = TestGeneralUtil.createFileWithTextContent("shared.txt", "some text")
    sharedUri = FileProvider.getUriForFile(
      application, Constants.FILE_PROVIDER_AUTHORITY, sharedFile
    )
    runOnMainSync { viewModel = ComposeMsgViewModel(true, application) }
  }

  @After
  fun tearDown() {
    runOnMainSync { viewModel.cancelSharedAttachmentsLoading() }
    TestGeneralUtil.deleteFiles(listOf(sharedFile))
  }

  @Test
  fun testRejectLoadedAttachmentIfAnotherOneUsedUpLimitMeanwhile() {
    val addedByUser = AttachmentInfo(
      name = "added_by_user.bin",
      encodedSize = Constants.MAX_TOTAL_ATTACHMENT_SIZE_IN_BYTES - 1
    )

    //the result of the loading can be delivered only after this block releases the main thread
    runOnMainSync {
      viewModel.loadSharedAttachments(listOf(sharedUri))
      viewModel.addAttachments(listOf(addedByUser))
    }

    val rejection = runBlocking {
      withTimeout(TIMEOUT) { viewModel.rejectedSharedAttachmentsFlow.first() }
    }
    assertEquals(SharedAttachmentsLoader.Result.SizeLimitExceeded, rejection)
    assertEquals(listOf(addedByUser), viewModel.attachmentsStateFlow.value)
    assertTrue(isDraftCacheEmpty())
  }

  @Test
  fun testDeleteCopiedFileIfLoadingIsCancelledBeforeAttachmentIsAdded() {
    runOnMainSync {
      viewModel.loadSharedAttachments(listOf(sharedUri))
      //the file is copied completely, but the result waits for the main thread
      assertTrue(waitUntil { draftFiles().singleOrNull()?.length() == sharedFile.length() })
      viewModel.cancelSharedAttachmentsLoading()
    }

    assertTrue(waitUntil { isDraftCacheEmpty() })
    assertEquals(emptyList<AttachmentInfo>(), viewModel.attachmentsStateFlow.value)
  }

  @Test
  fun testCancellationAtAnyMomentDoesNotLeaveFiles() {
    repeat(CANCELLATIONS_COUNT) { index ->
      val isLoaded = AtomicBoolean()
      runBlocking {
        val loading = launch(Dispatchers.Default) {
          SharedAttachmentsLoader.load(application, sharedUri, emptyList())
          isLoaded.set(true)
        }
        delay((index * 100).microseconds)
        loading.cancelAndJoin()
      }

      if (isLoaded.get()) {
        FileAndDirectoryUtils.cleanDir(draftCacheDir)
      } else {
        assertTrue("Cancellation #$index left files", isDraftCacheEmpty())
      }
    }
  }

  /**
   * Another app can keep the access to the URI of a previewed file.
   */
  @Test
  fun testPathOfDeletedAttachmentIsNotUsedAgain() {
    val previous = loadSharedFile()
    FileAndDirectoryUtils.cleanDir(draftCacheDir)

    val next = loadSharedFile()

    assertEquals(previous.name, next.name)
    assertNotEquals(previous.uri, next.uri)
  }

  @Test
  fun testLoadedAttachmentIsAllowedToBeSent() {
    runOnMainSync { viewModel.loadSharedAttachments(listOf(sharedUri)) }
    runBlocking {
      withTimeout(TIMEOUT) { viewModel.attachmentsStateFlow.first { it.isNotEmpty() } }
    }

    assertFalse(viewModel.hasAttachmentsWittForeignExternalStorageUri)
  }

  @Test
  fun testFileOutsideOfDraftCacheIsNotAllowedToBeSent() {
    val path = File(draftCacheDir, "../../databases/private.db").path
    runOnMainSync {
      viewModel.addAttachments(listOf(AttachmentInfo(uri = Uri.parse("file://$path"))))
    }

    assertTrue(viewModel.hasAttachmentsWittForeignExternalStorageUri)
  }

  @Test
  fun testHungProviderCallsDoNotPreventLoadingOtherAttachments() {
    val hungUri = MaliciousAttachmentsProvider.uriFor(MaliciousAttachmentsProvider.BLOCKED_QUERY)
    repeat(HUNG_CALLS_COUNT) { index ->
      runOnMainSync {
        viewModel.loadSharedAttachments(
          listOf(hungUri.buildUpon().appendQueryParameter("call", index.toString()).build())
        )
      }
      //let the call reach the provider before it is cancelled by the next one
      SystemClock.sleep(200)
    }

    runOnMainSync { viewModel.loadSharedAttachments(listOf(sharedUri)) }

    runBlocking {
      withTimeout(TIMEOUT) { viewModel.attachmentsStateFlow.first { it.isNotEmpty() } }
    }
    assertEquals(listOf(sharedFile.name), viewModel.attachmentsStateFlow.value.map { it.name })
  }

  private fun loadSharedFile(): AttachmentInfo = runBlocking {
    val result = SharedAttachmentsLoader.load(application, sharedUri, emptyList())
    (result as SharedAttachmentsLoader.Result.Loaded).attachmentInfo
  }

  private fun draftFiles(): List<File> = draftCacheDir.walkTopDown().filter { it.isFile }.toList()

  private fun isDraftCacheEmpty(): Boolean = draftCacheDir.list().isNullOrEmpty()

  private fun runOnMainSync(block: () -> Unit) =
    InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

  private fun waitUntil(condition: () -> Boolean): Boolean {
    val deadline = SystemClock.uptimeMillis() + TIMEOUT
    while (SystemClock.uptimeMillis() < deadline) {
      if (condition()) return true
      SystemClock.sleep(20)
    }
    return condition()
  }

  companion object {
    private const val HUNG_CALLS_COUNT = 6
    private const val CANCELLATIONS_COUNT = 200

    //less than the time a hung provider needs to answer
    private val TIMEOUT = TimeUnit.SECONDS.toMillis(15)
  }
}
