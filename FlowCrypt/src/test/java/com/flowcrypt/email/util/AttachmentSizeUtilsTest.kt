/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 */

package com.flowcrypt.email.util

import com.flowcrypt.email.Constants
import com.flowcrypt.email.api.email.model.AttachmentInfo
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Regression tests for attachment sizes reported by untrusted content providers.
 */
class AttachmentSizeUtilsTest {
  @get:Rule
  val temporaryFolder: TemporaryFolder = TemporaryFolder()

  @Test
  fun rejectsReportedSizeThatWrapsWhenNarrowedToInt() {
    val candidate = AttachmentInfo(encodedSize = Int.MAX_VALUE.toLong() + 1)

    assertFalse(AttachmentSizeUtils.canAddAttachment(emptyList(), candidate))
  }

  @Test
  fun rejectsExtremelyLargeReportedSize() {
    val candidate = AttachmentInfo(encodedSize = Long.MAX_VALUE)

    assertFalse(AttachmentSizeUtils.canAddAttachment(emptyList(), candidate))
  }

  @Test
  fun rejectsNegativeReportedSize() {
    val candidate = AttachmentInfo(encodedSize = -1L)

    assertFalse(AttachmentSizeUtils.canAddAttachment(emptyList(), candidate))
  }

  @Test
  fun ignoresUnknownSizeOfExistingAttachment() {
    val existing = listOf(AttachmentInfo(encodedSize = -1L), AttachmentInfo(encodedSize = 1024L))
    val limit = Constants.MAX_TOTAL_ATTACHMENT_SIZE_IN_BYTES

    assertEquals(limit - 1024L, AttachmentSizeUtils.getRemainingBytes(existing))
    assertTrue(AttachmentSizeUtils.canAddAttachment(existing, AttachmentInfo(encodedSize = 1L)))
  }

  @Test
  fun remainingBytesAreNeverNegative() {
    val existing = listOf(
      AttachmentInfo(encodedSize = Long.MAX_VALUE),
      AttachmentInfo(encodedSize = Long.MAX_VALUE)
    )

    assertEquals(0L, AttachmentSizeUtils.getRemainingBytes(existing))
    assertFalse(AttachmentSizeUtils.canAddAttachment(existing, AttachmentInfo(encodedSize = 0L)))
  }

  @Test
  fun rejectsReportedSizeAtTheLimit() {
    val candidate = AttachmentInfo(encodedSize = Constants.MAX_TOTAL_ATTACHMENT_SIZE_IN_BYTES)

    assertFalse(AttachmentSizeUtils.canAddAttachment(emptyList(), candidate))
  }

  @Test
  fun rejectsCombinedReportedSizeUsingLongArithmetic() {
    val existing = listOf(
      AttachmentInfo(encodedSize = 20L * 1024 * 1024),
      AttachmentInfo(encodedSize = 20L * 1024 * 1024)
    )
    val candidate = AttachmentInfo(encodedSize = 10L * 1024 * 1024)

    assertFalse(AttachmentSizeUtils.canAddAttachment(existing, candidate))
  }

  @Test
  fun acceptsReportedSizesBelowTheLimit() {
    val existing = listOf(AttachmentInfo(encodedSize = 1024L))
    val candidate = AttachmentInfo(encodedSize = 2048L)

    assertTrue(AttachmentSizeUtils.canAddAttachment(existing, candidate))
  }

  @Test
  fun copyToFileWritesBytesWithinTheLimit() {
    val destination = temporaryFolder.newFile("within-limit.bin")
    val content = ByteArray(512) { it.toByte() }

    AttachmentSizeUtils.copyToFileWithLimit(
      ByteArrayInputStream(content), destination, 1024L
    )

    assertArrayEquals(content, destination.readBytes())
  }

  @Test
  fun copyToFileRejectsStreamLargerThanLimitAndRemovesPartialFile() {
    val destination = temporaryFolder.newFile("over-limit.bin")

    assertThrows(IOException::class.java) {
      AttachmentSizeUtils.copyToFileWithLimit(
        ByteArrayInputStream(ByteArray(4096)), destination, 1024L
      )
    }
    assertFalse("partial attachment must not remain on disk", destination.exists())
  }

  @Test
  fun copyToFileClosesInputStream() {
    val destination = temporaryFolder.newFile("closed.bin")
    val input = object : ByteArrayInputStream(ByteArray(16)) {
      var closed = false

      override fun close() {
        closed = true
        super.close()
      }
    }

    AttachmentSizeUtils.copyToFileWithLimit(input, destination, 1024L)

    assertTrue(input.closed)
  }

  @Test
  fun copyToFileRejectsStreamThatStopsMakingProgress() {
    val destination = temporaryFolder.newFile("stalled.bin")
    val stalled = object : InputStream() {
      override fun read(): Int = -1
      override fun read(b: ByteArray, off: Int, len: Int): Int = 0
    }

    assertThrows(IOException::class.java) {
      AttachmentSizeUtils.copyToFileWithLimit(stalled, destination, 1024L)
    }
    assertFalse(destination.exists())
  }

  @Test
  fun limitedInputStreamRejectsBytesBeyondTheLimit() {
    val limited = AttachmentSizeUtils.limitStream(ByteArrayInputStream(ByteArray(4096)), 1024L)

    assertThrows(IOException::class.java) {
      val buffer = ByteArray(256)
      while (limited.read(buffer) != -1) {
        // drain the stream until the limit is enforced
      }
    }
  }

  @Test
  fun limitedInputStreamAcceptsExactlyTheLimit() {
    val limited = AttachmentSizeUtils.limitStream(ByteArrayInputStream(ByteArray(1024)), 1024L)

    assertEquals(1024, limited.readBytes().size)
  }

  @Test
  fun limitedInputStreamEnforcesLimitOnSingleByteReads() {
    val limited = AttachmentSizeUtils.limitStream(ByteArrayInputStream(ByteArray(4096)), 1024L)

    assertThrows(IOException::class.java) {
      repeat(4096) { limited.read() }
    }
  }

  @Test
  fun limitedInputStreamRejectsStreamThatStopsMakingProgress() {
    val stalled = object : InputStream() {
      override fun read(): Int = -1
      override fun read(b: ByteArray, off: Int, len: Int): Int = 0
    }
    val limited = AttachmentSizeUtils.limitStream(stalled, 1024L)

    assertThrows(IOException::class.java) { limited.read(ByteArray(16)) }
  }

  @Test
  fun limitedInputStreamCountsReadAndSkippedBytes() {
    val limited = AttachmentSizeUtils.limitStream(ByteArrayInputStream(ByteArray(1024)), 1024L)

    limited.read()
    limited.read(ByteArray(100))
    limited.skip(23)

    assertEquals(124L, limited.bytesRead)
  }

  @Test
  fun limitedInputStreamEnforcesLimitOnSkip() {
    val limited = AttachmentSizeUtils.limitStream(ByteArrayInputStream(ByteArray(4096)), 1024L)

    assertThrows(IOException::class.java) { limited.skip(2048) }
  }

  @Test
  fun copyToFileEnforcesRemainingBudgetAcrossAttachments() {
    val first = temporaryFolder.newFile("first.bin")
    val second = temporaryFolder.newFile("second.bin")
    AttachmentSizeUtils.copyToFileWithLimit(
      ByteArrayInputStream(ByteArray(600)), first, 1000L
    )
    val remainingBytes = 1000L - first.length()

    assertThrows(IOException::class.java) {
      AttachmentSizeUtils.copyToFileWithLimit(
        ByteArrayInputStream(ByteArray(600)), second, remainingBytes
      )
    }
    assertFalse(second.exists())
    assertTrue(first.length() <= 1000L)
  }

  @Test
  fun copyToFileRejectsOversizedStreamWhenProviderUnderReportsSize() {
    val reportedSize = 1L
    val candidate = AttachmentInfo(encodedSize = reportedSize)
    val destination = temporaryFolder.newFile("under-reported.bin")

    assertTrue(AttachmentSizeUtils.canAddAttachment(emptyList(), candidate))
    assertThrows(IOException::class.java) {
      AttachmentSizeUtils.copyToFileWithLimit(
        ByteArrayInputStream(ByteArray(4096)), destination, reportedSize
      )
    }
    assertFalse(destination.exists())
  }
}
