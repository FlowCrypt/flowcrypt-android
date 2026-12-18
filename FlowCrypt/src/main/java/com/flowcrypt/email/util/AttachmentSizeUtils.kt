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
import java.io.OutputStream

/**
 * Enforces the attachment size limit against untrusted provider metadata and actual streamed bytes.
 */
object AttachmentSizeUtils {
  private class LimitExceededException : IOException("Attachment size limit exceeded")

  /**
   * Content providers report their own attachment sizes. Compare them as [Long] values and
   * reject negative or oversized reports before they can defeat the size gate.
   */
  fun canAddAttachment(existing: List<AttachmentInfo>, candidate: AttachmentInfo?): Boolean {
    val limit = Constants.MAX_TOTAL_ATTACHMENT_SIZE_IN_BYTES
    val newSize = candidate?.encodedSize ?: 0L
    if (existing.any { it.encodedSize < 0L } || newSize < 0 || newSize >= limit) {
      return false
    }

    val existingSize = existing.sumOf { it.encodedSize.coerceIn(0L, limit) }.coerceAtMost(limit)
    return existingSize + newSize < limit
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
  fun limitStream(input: InputStream, maxBytes: Long): InputStream {
    return object : FilterInputStream(input) {
      private var readBytes = 0L

      private fun account(bytesRead: Int): Int {
        if (bytesRead > 0) {
          readBytes += bytesRead
          if (readBytes > maxBytes) {
            throw LimitExceededException()
          }
        }
        return bytesRead
      }

      override fun read(): Int {
        val value = super.read()
        if (value >= 0) {
          readBytes++
          if (readBytes > maxBytes) {
            throw LimitExceededException()
          }
        }
        return value
      }

      override fun read(b: ByteArray): Int = read(b, 0, b.size)

      override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) {
          return 0
        }
        val remaining = maxBytes - readBytes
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
        return account(read)
      }
    }
  }

  /**
   * Wraps an output stream so encrypted attachments cannot exceed [maxBytes] on disk.
   */
  fun limitOutputStream(output: OutputStream, maxBytes: Long): LimitedOutputStream {
    return LimitedOutputStream(output, maxBytes)
  }

  class LimitedOutputStream(
    private val output: OutputStream,
    private val maxBytes: Long
  ) : OutputStream() {
    var bytesWritten: Long = 0L
      private set

    override fun write(b: Int) {
      write(byteArrayOf(b.toByte()), 0, 1)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
      if (bytesWritten + len > maxBytes) {
        throw LimitExceededException()
      }
      output.write(b, off, len)
      bytesWritten += len
    }

    override fun flush() {
      output.flush()
    }

    override fun close() {
      output.close()
    }
  }
}
