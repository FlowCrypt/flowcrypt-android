/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 */

package com.flowcrypt.email.util

import com.flowcrypt.email.Constants
import com.flowcrypt.email.api.email.model.AttachmentInfo
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Enforces the attachment size limit against untrusted provider metadata and actual streamed bytes.
 */
object AttachmentSizeUtils {
  class LimitExceededException : IOException("Attachment size limit exceeded")

  /**
   * Content providers report their own attachment sizes. Compare them as [Long] values and
   * reject negative or oversized reports before they can defeat the size gate.
   */
  fun canAddAttachment(existing: List<AttachmentInfo>, candidate: AttachmentInfo?): Boolean {
    val newSize = candidate?.encodedSize ?: 0L
    return newSize >= 0L && newSize < getRemainingBytes(existing)
  }

  /**
   * Returns how many bytes can still be added to a message that has [existing] attachments.
   * A negative size means that a mail server didn't report it. It is ignored here, because
   * the actual bytes are checked on sending.
   */
  fun getRemainingBytes(existing: List<AttachmentInfo>): Long {
    val limit = Constants.MAX_TOTAL_ATTACHMENT_SIZE_IN_BYTES
    return limit - existing.sumOf { it.encodedSize.coerceIn(0L, limit) }.coerceAtMost(limit)
  }

  /**
   * Copies at most [maxBytes] and removes the partial file if the stream is larger.
   * The [input] stream is always closed.
   */
  @Throws(IOException::class)
  fun copyToFileWithLimit(input: InputStream, destination: File, maxBytes: Long) {
    var written = 0L
    val buffer = ByteArray(8192)
    try {
      input.use { source ->
        destination.outputStream().use { output ->
          while (true) {
            val read = source.read(buffer)
            if (read == -1) {
              break
            }
            if (read == 0) {
              throw IOException("Attachment stream made no progress")
            }
            written += read
            if (written > maxBytes) {
              throw LimitExceededException()
            }
            output.write(buffer, 0, read)
          }
        }
      }
    } catch (e: IOException) {
      destination.delete()
      throw e
    }
  }

  /**
   * Wraps a stream so that reading more than [maxBytes] fails instead of silently truncating.
   */
  fun limitStream(input: InputStream, maxBytes: Long): LimitedInputStream {
    return LimitedInputStream(input, maxBytes)
  }

  class LimitedInputStream(
    input: InputStream,
    private val maxBytes: Long
  ) : FilterInputStream(input) {
    var bytesRead: Long = 0L
      private set

    override fun read(): Int {
      val value = super.read()
      if (value >= 0) {
        account(1L)
      }
      return value
    }

    override fun read(b: ByteArray): Int = read(b, 0, b.size)

    override fun read(b: ByteArray, off: Int, len: Int): Int {
      if (len == 0) {
        return 0
      }
      val remaining = maxBytes - bytesRead
      if (remaining < 0) {
        throw LimitExceededException()
      }
      // Ask for one byte beyond the limit so an oversized stream is detected
      // without silently truncating it.
      val allowed = remaining.coerceAtMost(len - 1L) + 1L
      val read = super.read(b, off, allowed.toInt())
      if (read == 0) {
        throw IOException("Attachment stream made no progress")
      }
      if (read > 0) {
        account(read.toLong())
      }
      return read
    }

    override fun skip(n: Long): Long {
      val skipped = super.skip(n)
      account(skipped)
      return skipped
    }

    private fun account(count: Long) {
      bytesRead += count
      if (bytesRead > maxBytes) {
        throw LimitExceededException()
      }
    }
  }
}
