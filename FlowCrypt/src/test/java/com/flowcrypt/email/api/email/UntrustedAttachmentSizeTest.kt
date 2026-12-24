/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 */

package com.flowcrypt.email.api.email

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import com.flowcrypt.email.BuildConfig
import com.flowcrypt.email.api.email.model.AttachmentInfo
import com.flowcrypt.email.util.AttachmentSizeUtils
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

/**
 * Regression tests for attachment metadata supplied by a content provider.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, minSdk = BuildConfig.MIN_SDK_VERSION)
class UntrustedAttachmentSizeTest {
  private val context: Context
    get() = ApplicationProvider.getApplicationContext()

  private class ReportingProvider(private val reportedSize: Long) : ContentProvider() {
    override fun onCreate() = true

    override fun query(
      uri: Uri, projection: Array<out String>?, selection: String?,
      selectionArgs: Array<out String>?, sortOrder: String?
    ): Cursor {
      return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
        addRow(arrayOf<Any>("attachment.bin", reportedSize))
      }
    }

    override fun getType(uri: Uri): String = "application/octet-stream"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(
      uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?
    ) = 0
  }

  @Test
  fun rejectsProviderSizeThatWrapsWhenNarrowedToInt() {
    val info = attachmentInfoReportedAs(Int.MAX_VALUE.toLong() + 1)

    assertFalse(AttachmentSizeUtils.canAddAttachment(emptyList(), info))
  }

  @Test
  fun rejectsNegativeProviderSize() {
    val info = attachmentInfoReportedAs(-1L)

    assertFalse(AttachmentSizeUtils.canAddAttachment(emptyList(), info))
  }

  private fun attachmentInfoReportedAs(size: Long): AttachmentInfo? {
    ShadowContentResolver.registerProviderInternal(
      "attacker.example", ReportingProvider(size)
    )
    return EmailUtil.getAttInfoFromUri(context, Uri.parse("content://attacker.example/document"))
  }
}
