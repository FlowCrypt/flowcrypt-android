/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.ui.gmailapi

import androidx.recyclerview.widget.RecyclerView
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.contrib.RecyclerViewActions
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.flowcrypt.email.R
import com.flowcrypt.email.TestConstants
import com.flowcrypt.email.junit.annotations.FlowCryptTestSettings
import com.flowcrypt.email.junit.annotations.OutgoingMessageConfiguration
import com.flowcrypt.email.matchers.CustomMatchers.Companion.withRecyclerViewItemCount
import com.flowcrypt.email.rules.AddRecipientsToDatabaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.rules.FlowCryptMockWebServerRule
import com.flowcrypt.email.rules.GrantPermissionRuleChooser
import com.flowcrypt.email.rules.RetryRule
import com.flowcrypt.email.rules.ScreenshotTestRule
import com.flowcrypt.email.security.pgp.PgpEncryptAndOrSign
import com.flowcrypt.email.ui.base.BaseComposeGmailFlow
import com.flowcrypt.email.ui.base.BaseGmailApiTest
import com.flowcrypt.email.ui.base.BaseGmailApiTest.Companion.SUBJECT_EXISTING_ENCRYPTED
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.gmail.model.Message
import jakarta.mail.Multipart
import jakarta.mail.Part
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Imitates an attack on the "send own public key" reply (shown for a key mismatch):
 * the attacker puts two PGP blocks into one email. The first one is encrypted for another key,
 * so the app shows the key mismatch error with a button that opens a standard (not encrypted)
 * reply. The second one is a ciphertext the attacker can't read, encrypted for the user.
 * The app decrypts it, so the reply must not quote it in plain text.
 */
@MediumTest
@RunWith(AndroidJUnit4::class)
@FlowCryptTestSettings(useCommonIdling = false)
@OutgoingMessageConfiguration(
  to = [BaseGmailApiTest.DEFAULT_FROM_RECIPIENT],
  message = "",
  subject = "Re: $SUBJECT_EXISTING_ENCRYPTED",
  isNew = false
)
class WrongKeyReplyOmitsDecryptedContentComposeGmailApiFlow : BaseComposeGmailFlow() {
  override val mockWebServerRule =
    FlowCryptMockWebServerRule(TestConstants.MOCK_WEB_SERVER_PORT, object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        val response = handleCommonAPICalls(request)
        val path = request.path ?: return response
        val isExistingEncryptedMsg = request.method == "GET" &&
            path.startsWith("/gmail/v1/users/me/messages/$MESSAGE_ID_EXISTING_ENCRYPTED?") &&
            (path.matches(REGEX_USER_MESSAGES_GET_FORMAT_FULL) ||
                path.matches(REGEX_USER_MESSAGES_GET_WITH_FIELDS_FORMAT_FULL))
        return if (isExistingEncryptedMsg) replaceTextPart(response) else response
      }
    })

  /**
   * The first block is encrypted for a key the user doesn't have (key mismatch),
   * the second one is encrypted for the user's key.
   */
  private val attackText by lazy {
    PgpEncryptAndOrSign.encryptAndOrSignMsg(
      msg = "Unreadable for the user",
      pubKeys = listOf(defaultToPgpKeyDetails.publicKey)
    ) + "\n\n" + PgpEncryptAndOrSign.encryptAndOrSignMsg(
      msg = SECRET_TEXT,
      pubKeys = listOf(addPrivateKeyToDatabaseRule.pgpKeyRingDetails.publicKey)
    )
  }

  @get:Rule
  var ruleChain: TestRule =
    RuleChain.outerRule(RetryRule.DEFAULT)
      .around(ClearAppSettingsRule())
      .around(GrantPermissionRuleChooser.grant(android.Manifest.permission.POST_NOTIFICATIONS))
      .around(mockWebServerRule)
      .around(addAccountToDatabaseRule)
      .around(addPrivateKeyToDatabaseRule)
      .around(AddRecipientsToDatabaseRule(prepareRecipientsForTest()))
      .around(addLabelsToDatabaseRule)
      .around(activityScenarioRule)
      .around(ScreenshotTestRule())

  @Test
  fun testReplyDoesNotContainDecryptedContentOfOtherBlocks() {
    //need to wait while the app loads the messages list
    waitForObjectWithText(SUBJECT_EXISTING_STANDARD, TimeUnit.SECONDS.toMillis(10))

    onView(withId(R.id.recyclerViewMsgs))
      .perform(
        RecyclerViewActions.actionOnItemAtPosition<RecyclerView.ViewHolder>(
          POSITION_EXISTING_ENCRYPTED, click()
        )
      )

    //the key mismatch error of the first block offers to send own public key to the sender
    waitUntilViewMatches(R.id.buttonSendOwnPublicKey, isDisplayed())
    onView(withId(R.id.buttonSendOwnPublicKey))
      .perform(scrollTo(), click())
    onView(withId(R.id.buttonOk))
      .check(matches(isDisplayed()))
      .perform(click())

    //the reply is prepared with the user's public key attached
    waitUntilViewMatches(R.id.rVAttachments, withRecyclerViewItemCount(1))
    onView(withId(R.id.menuActionSend))
      .check(matches(isDisplayed()))
      .perform(click())

    //wait for enqueuing an outgoing message and return back to the message details screen
    waitForObjectWithText(SUBJECT_EXISTING_ENCRYPTED, TimeUnit.SECONDS.toMillis(10))
    pressBack()

    doAfterSendingChecks { _, rawMime, mimeMessage ->
      val text = collectTextParts(mimeMessage)
      assertTrue(rawMime, text.contains(getResString(R.string.message_was_encrypted_for_wrong_key)))
      assertFalse(rawMime, text.contains(SECRET_TEXT))
      assertFalse(rawMime, rawMime.contains(SECRET_TEXT))
    }
  }

  private fun replaceTextPart(response: MockResponse): MockResponse {
    val json = response.getBody()?.readUtf8() ?: return response
    val message = GsonFactory.getDefaultInstance().fromString(json, Message::class.java)
    val textPart = message.payload.parts.first { it.mimeType == "text/plain" }
    textPart.body.setSize(attackText.length)
    if (textPart.body.data != null) {
      textPart.body.data = Base64.getEncoder().encodeToString(attackText.toByteArray())
    }
    message.factory = GsonFactory.getDefaultInstance()
    return response.setBody(message.toString())
  }

  private fun collectTextParts(part: Part): String = when {
    part.isMimeType("text/*") -> part.content as String
    part.isMimeType("multipart/*") -> {
      val multipart = part.content as Multipart
      (0 until multipart.count).joinToString("\n") { collectTextParts(multipart.getBodyPart(it)) }
    }

    else -> ""
  }

  companion object {
    private const val SECRET_TEXT = "Secret text that only the user can decrypt"
  }
}
