/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.ui.base

import androidx.recyclerview.widget.RecyclerView
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.contrib.RecyclerViewActions
import androidx.test.espresso.matcher.ViewMatchers.withId
import com.flowcrypt.email.R
import com.flowcrypt.email.TestConstants
import com.flowcrypt.email.rules.AddRecipientsToDatabaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.rules.FlowCryptMockWebServerRule
import com.flowcrypt.email.rules.GrantPermissionRuleChooser
import com.flowcrypt.email.rules.RetryRule
import com.flowcrypt.email.rules.ScreenshotTestRule
import com.flowcrypt.email.security.pgp.PgpEncryptAndOrSign
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.gmail.model.Message
import com.google.api.services.gmail.model.MessagePart
import jakarta.mail.Multipart
import jakarta.mail.Part
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * A base for tests that check that decrypted text doesn't get into a reply that isn't encrypted.
 * The existing encrypted message is replaced with a crafted one that contains [SECRET_TEXT]
 * encrypted for the user.
 */
abstract class BaseReplyOmitsDecryptedContentGmailFlow : BaseComposeGmailFlow() {
  override val mockWebServerRule =
    FlowCryptMockWebServerRule(TestConstants.MOCK_WEB_SERVER_PORT, object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        val response = handleCommonAPICalls(request)
        val path = request.path ?: return response
        val isExistingEncryptedMsg = request.method == "GET" &&
            path.startsWith("/gmail/v1/users/me/messages/$MESSAGE_ID_EXISTING_ENCRYPTED?") &&
            (path.matches(REGEX_USER_MESSAGES_GET_FORMAT_FULL) ||
                path.matches(REGEX_USER_MESSAGES_GET_WITH_FIELDS_FORMAT_FULL))
        return if (isExistingEncryptedMsg) replaceMessage(response) else response
      }
    })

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

  /**
   * [SECRET_TEXT] encrypted only for the user, i.e. the sender can't read it.
   */
  protected val secretBlock: String by lazy {
    PgpEncryptAndOrSign.encryptAndOrSignMsg(
      msg = SECRET_TEXT,
      pubKeys = listOf(addPrivateKeyToDatabaseRule.pgpKeyRingDetails.publicKey)
    )
  }

  /**
   * The text part of the crafted message.
   */
  protected open val craftedText: String
    get() = secretBlock

  /**
   * Changes the structure of the crafted message. By default, only its text part is replaced.
   */
  protected open fun craftPayload(payload: MessagePart) {}

  protected fun openCraftedMessage() {
    //need to wait while the app loads the messages list
    waitForObjectWithText(SUBJECT_EXISTING_STANDARD, TimeUnit.SECONDS.toMillis(10))

    onView(withId(R.id.recyclerViewMsgs))
      .perform(
        RecyclerViewActions.actionOnItemAtPosition<RecyclerView.ViewHolder>(
          POSITION_EXISTING_ENCRYPTED, click()
        )
      )
  }

  protected fun assertContainsOnlyOwnText(ownText: String, rawMime: String, part: Part) {
    assertEquals(rawMime, ownText, collectTextParts(part).trim())
    assertFalse(rawMime, rawMime.contains(SECRET_TEXT))
  }

  private fun replaceMessage(response: MockResponse): MockResponse {
    val json = response.getBody()?.readUtf8() ?: return response
    val message = GsonFactory.getDefaultInstance().fromString(json, Message::class.java)
    val textPart = message.payload.parts.first { it.mimeType == "text/plain" }
    textPart.body.setSize(craftedText.length)
    if (textPart.body.data != null) {
      textPart.body.data = Base64.getEncoder().encodeToString(craftedText.toByteArray())
    }
    craftPayload(message.payload)
    message.factory = GsonFactory.getDefaultInstance()
    return response.setBody(message.toString())
  }

  protected fun collectTextParts(part: Part): String = when {
    part.isMimeType("text/*") -> part.content as String
    part.isMimeType("multipart/*") -> {
      val multipart = part.content as Multipart
      (0 until multipart.count).joinToString("\n") { collectTextParts(multipart.getBodyPart(it)) }
    }

    else -> ""
  }

  companion object {
    const val SECRET_TEXT = "Secret text that only the user can decrypt"
  }
}
