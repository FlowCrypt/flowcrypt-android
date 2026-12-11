/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.security.pgp

import com.flowcrypt.email.BuildConfig
import com.flowcrypt.email.Constants
import com.flowcrypt.email.api.retrofit.response.model.DecryptErrorMsgBlock
import com.flowcrypt.email.api.retrofit.response.model.PlainAttMsgBlock
import jakarta.mail.Session
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.util.ByteArrayDataSource
import org.bouncycastle.bcpg.CompressionAlgorithmTags
import org.bouncycastle.openpgp.PGPCompressedDataGenerator
import org.bouncycastle.openpgp.PGPLiteralData
import org.bouncycastle.openpgp.PGPLiteralDataGenerator
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection
import org.bouncycastle.openpgp.PGPSecretKeyRingCollection
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.pgpainless.key.protection.SecretKeyRingProtector
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Date
import java.util.Properties

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [BuildConfig.MIN_SDK_VERSION])
class PgpDecompressionLimitTest {
  @Test
  fun testBombAttachmentProducesBoundedErrorBlock() {
    val message = MimeMessage(Session.getInstance(Properties()))
    val multipart = MimeMultipart()
    val body = MimeBodyPart()
    body.setText("message")
    multipart.addBodyPart(body)
    val attachment = MimeBodyPart()
    attachment.setDataHandler(
      jakarta.activation.DataHandler(
        ByteArrayDataSource(compressLiteralData(DECOMPRESSED_SIZE), "application/octet-stream")
      )
    )
    attachment.fileName = "message.asc"
    multipart.addBodyPart(attachment)
    message.setContent(multipart)
    message.saveChanges()

    val blocks = PgpMsg.extractMsgBlocksFromPart(
      part = message,
      verificationPublicKeys = PGPPublicKeyRingCollection(emptyList()),
      secretKeys = PGPSecretKeyRingCollection(emptyList()),
      protector = SecretKeyRingProtector.unprotectedKeys()
    )
    assertTrue(
      "The oversized attachment was not rejected",
      blocks.any { block ->
        block.error?.errorMsg?.contains("exceeds the limit") == true ||
          (block as? DecryptErrorMsgBlock)?.decryptErr?.details?.message?.contains("exceeds the limit") == true
      }
    )
    assertTrue(
      "Rendered block grew beyond the decompression limit",
      blocks.all { (it.content?.length ?: 0) < Constants.MAX_PGP_MESSAGE_SIZE_IN_BYTES }
    )
  }

  @Test
  fun testTextAttachmentContentComesFromBoundedRawBlock() {
    val message = MimeMessage(Session.getInstance(Properties()))
    val multipart = MimeMultipart()
    val body = MimeBodyPart()
    body.setText("message")
    multipart.addBodyPart(body)
    val attachment = MimeBodyPart()
    attachment.setDataHandler(
      jakarta.activation.DataHandler(ByteArrayDataSource("hello".toByteArray(), "text/plain"))
    )
    attachment.fileName = "note.txt"
    multipart.addBodyPart(attachment)
    message.setContent(multipart)
    message.saveChanges()

    val result = PgpMsg.processMimeMessage(
      msg = message,
      secretKeys = PGPSecretKeyRingCollection(emptyList()),
      protector = SecretKeyRingProtector.unprotectedKeys()
    )
    assertTrue(
      "Text attachment content mismatch",
      result.blocks.filterIsInstance<PlainAttMsgBlock>().any { it.content == "hello" }
    )
  }

  @Test
  fun testTextAttachmentUsesDeclaredCharset() {
    val message = MimeMessage(Session.getInstance(Properties()))
    val multipart = MimeMultipart()
    val body = MimeBodyPart()
    body.setText("message")
    multipart.addBodyPart(body)
    val attachment = MimeBodyPart()
    attachment.setDataHandler(
      jakarta.activation.DataHandler(
        ByteArrayDataSource(
          "café".toByteArray(StandardCharsets.ISO_8859_1),
          "text/plain; charset=ISO-8859-1"
        )
      )
    )
    attachment.fileName = "note.txt"
    multipart.addBodyPart(attachment)
    message.setContent(multipart)
    message.saveChanges()

    val result = PgpMsg.processMimeMessage(
      msg = message,
      secretKeys = PGPSecretKeyRingCollection(emptyList()),
      protector = SecretKeyRingProtector.unprotectedKeys()
    )
    assertTrue(
      "Text attachment was not decoded with its declared charset",
      result.blocks.filterIsInstance<PlainAttMsgBlock>().any { it.content == "café" }
    )
  }

  @Test
  fun testDecompressionBeyondLimitIsRejected() {
    val compressed = compressLiteralData(DECOMPRESSED_SIZE)
    val result = PgpDecryptAndOrVerify.decryptAndOrVerifyWithResult(
      srcInputStream = compressed.inputStream()
    )
    assertNull("Unbounded decompression result was returned", result.content)
    assertNotNull("No error reported", result.exception)
  }

  @Test
  fun testDecompressionWithinLimitSucceeds() {
    val compressed = compressLiteralData(ONE_MB)
    val result = PgpDecryptAndOrVerify.decryptAndOrVerifyWithResult(
      srcInputStream = compressed.inputStream()
    )
    assertNull("Unexpected error", result.exception)
    assertNotNull("Content not returned", result.content)
  }

  private fun compressLiteralData(size: Int): ByteArray {
    val compressedOutput = ByteArrayOutputStream()
    val compressedGenerator = PGPCompressedDataGenerator(CompressionAlgorithmTags.ZIP)
    val compressedStream = compressedGenerator.open(compressedOutput)
    val literalGenerator = PGPLiteralDataGenerator()
    val literalStream = literalGenerator.open(
      compressedStream,
      PGPLiteralData.BINARY,
      "message.txt",
      size.toLong(),
      Date()
    )
    val chunk = ByteArray(64 * 1024)
    var remaining = size
    while (remaining > 0) {
      val count = minOf(remaining, chunk.size)
      literalStream.write(chunk, 0, count)
      remaining -= count
    }
    literalStream.close()
    literalGenerator.close()
    compressedGenerator.close()
    return compressedOutput.toByteArray()
  }

  private companion object {
    const val ONE_MB = 1024 * 1024
    const val DECOMPRESSED_SIZE = 9 * ONE_MB
  }
}
