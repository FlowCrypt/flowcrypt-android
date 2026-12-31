/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.ui.gmailapi

import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.openActionBarOverflowOrOptionsMenu
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.flowcrypt.email.R
import com.flowcrypt.email.junit.annotations.FlowCryptTestSettings
import com.flowcrypt.email.junit.annotations.OutgoingMessageConfiguration
import com.flowcrypt.email.security.pgp.PgpKey
import com.flowcrypt.email.ui.base.BaseComposeScreenTest
import com.flowcrypt.email.ui.base.BaseGmailApiTest.Companion.SUBJECT_EXISTING_ENCRYPTED
import com.flowcrypt.email.ui.base.BaseReplyOmitsDecryptedContentGmailFlow
import com.google.api.services.gmail.model.MessagePart
import com.google.api.services.gmail.model.MessagePartBody
import com.google.api.services.gmail.model.MessagePartHeader
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.pgpainless.PGPainless
import org.pgpainless.algorithm.DocumentSignatureType
import org.pgpainless.encryption_signing.ProducerOptions
import org.pgpainless.encryption_signing.SigningOptions
import org.pgpainless.key.protection.SecretKeyRingProtector
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Checks a regular reply to a message where the encrypted block is wrapped in an OpenPGP/MIME
 * signed part. The wrapper isn't encrypted, but the app decrypts and quotes the block inside, so
 * the message must be handled as encrypted and the reply must not contain the decrypted text.
 */
@MediumTest
@RunWith(AndroidJUnit4::class)
@FlowCryptTestSettings(useCommonIdling = false)
@OutgoingMessageConfiguration(
  to = [],
  message = BaseComposeScreenTest.MESSAGE,
  subject = "Re: $SUBJECT_EXISTING_ENCRYPTED",
  isNew = false
)
class SignedWrapperReplyOmitsDecryptedContentComposeGmailApiFlow :
  BaseReplyOmitsDecryptedContentGmailFlow() {
  override fun craftPayload(payload: MessagePart) {
    payload.mimeType = "multipart/signed"
    payload.headers.first { it.name == "Content-Type" }.value =
      "multipart/signed; micalg=pgp-sha512; protocol=\"$SIGNATURE_MIME_TYPE\"; boundary=\"signed\""
    payload.parts = listOf(
      payload.parts.first { it.mimeType == "text/plain" },
      MessagePart().apply {
        partId = "1"
        mimeType = SIGNATURE_MIME_TYPE
        filename = "signature.asc"
        headers = listOf(MessagePartHeader().apply {
          name = "Content-Type"
          value = SIGNATURE_MIME_TYPE
        })
        body = MessagePartBody().apply {
          setSize(unrelatedSignature.length)
          data = Base64.getEncoder().encodeToString(unrelatedSignature.toByteArray())
        }
      }
    )
  }

  /**
   * It doesn't match the signed part on purpose: the sender doesn't need a valid signature.
   */
  private val unrelatedSignature by lazy {
    val api = PGPainless.getInstance()
    val signingOptions = SigningOptions.get(api).addDetachedSignature(
      SecretKeyRingProtector.unprotectedKeys(),
      api.generateKey().simpleEcKeyRing(DEFAULT_FROM_RECIPIENT),
      DocumentSignatureType.CANONICAL_TEXT_DOCUMENT
    )
    ByteArrayOutputStream().apply {
      api.generateMessage()
        .onOutputStream(this)
        .withOptions(ProducerOptions.sign(signingOptions).setCleartextSigned())
        .use { it.write(SIGNED_TEXT.toByteArray()) }
    }.toString(Charsets.UTF_8.name()).substringAfter(SIGNED_TEXT).trim()
  }

  @Test
  fun testDefaultReplyIsEncrypted() {
    openReply()
    sendReply()

    doAfterSendingChecks { _, rawMime, mimeMessage ->
      assertFalse(rawMime, rawMime.contains(SECRET_TEXT))

      val outputStream = ByteArrayOutputStream()
      val messageMetadata = getMessageMetadata(
        inputStream = collectTextParts(mimeMessage).byteInputStream(),
        outputStream = outputStream,
        pgpSecretKeyRing = PgpKey.extractSecretKeyRing(
          requireNotNull(addPrivateKeyToDatabaseRule.pgpKeyRingDetails.privateKey)
        )
      )
      assertTrue(rawMime, messageMetadata.isEncrypted)

      //the quote proves that the app decrypted the block inside the signed part
      val decryptedText = outputStream.toString(Charsets.UTF_8.name())
      assertTrue(decryptedText, decryptedText.startsWith(MESSAGE))
      assertTrue(decryptedText, decryptedText.contains(SECRET_TEXT))
    }
  }

  @Test
  fun testReplySwitchedToStandardDoesNotContainDecryptedText() {
    openReply()
    openActionBarOverflowOrOptionsMenu(getTargetContext())
    onView(withText(R.string.switch_to_standard_email))
      .check(matches(isDisplayed()))
      .perform(click())
    sendReply()

    doAfterSendingChecks { _, rawMime, mimeMessage ->
      assertContainsOnlyOwnText(ownText = MESSAGE, rawMime = rawMime, part = mimeMessage)
    }
  }

  private fun openReply() {
    openCraftedMessage()
    //the text of the button depends on the detected encryption type, so don't wait for the text
    waitUntil {
      runCatching { openReplyScreen(R.id.replyButton, SUBJECT_EXISTING_ENCRYPTED) }.isSuccess
    }

    waitUntilViewMatches(R.id.editTextEmailMessage, isDisplayed())
    onView(withId(R.id.editTextEmailMessage))
      .perform(replaceText(MESSAGE))
  }

  private fun sendReply() {
    onView(withId(R.id.menuActionSend))
      .check(matches(isDisplayed()))
      .perform(click())

    //wait for enqueuing an outgoing message and return back to the message details screen
    waitForObjectWithText(SUBJECT_EXISTING_ENCRYPTED, TimeUnit.SECONDS.toMillis(10))
    pressBack()
  }

  companion object {
    private const val SIGNATURE_MIME_TYPE = "application/pgp-signature"
    private const val SIGNED_TEXT = "Unrelated text"
  }
}
