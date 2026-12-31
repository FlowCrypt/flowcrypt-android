/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.ui.gmailapi

import android.util.Base64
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
import com.flowcrypt.email.jetpack.viewmodel.DraftViewModel
import com.flowcrypt.email.junit.annotations.FlowCryptTestSettings
import com.flowcrypt.email.junit.annotations.OutgoingMessageConfiguration
import com.flowcrypt.email.ui.base.BaseComposeScreenTest
import com.flowcrypt.email.ui.base.BaseGmailApiTest.Companion.SUBJECT_EXISTING_ENCRYPTED
import com.flowcrypt.email.ui.base.BaseReplyOmitsDecryptedContentGmailFlow
import com.google.api.client.json.JsonObjectParser
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.gmail.model.Draft
import com.google.api.services.gmail.model.Message
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.util.Properties
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Checks a regular reply to an encrypted message that the user switches to the standard mode.
 * The user doesn't see the hidden quote, so neither the sent message nor the draft saved on
 * the server may contain its decrypted text.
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
class StandardReplyOmitsDecryptedContentComposeGmailApiFlow :
  BaseReplyOmitsDecryptedContentGmailFlow() {
  //it's filled by the mock web server thread and read by the test thread
  private val uploadedDrafts = CopyOnWriteArrayList<String>()

  override fun handleCommonAPICalls(request: RecordedRequest): MockResponse {
    return if (request.method == "POST" && request.path == "/gmail/v1/users/me/drafts") {
      val draft = JsonObjectParser(GsonFactory.getDefaultInstance()).parseAndClose(
        InputStreamReader(GZIPInputStream(request.body.inputStream())), Draft::class.java
      )
      uploadedDrafts.add(String(Base64.decode(draft.message.raw, Base64.URL_SAFE)))
      MockResponse().setResponseCode(HttpURLConnection.HTTP_OK).setBody(
        Draft().apply {
          factory = GsonFactory.getDefaultInstance()
          id = DRAFT_ID
          message = Message().apply {
            id = DRAFT_MESSAGE_ID
            threadId = THREAD_ID_EXISTING_ENCRYPTED
          }
        }.toString()
      )
    } else {
      super.handleCommonAPICalls(request)
    }
  }

  @Test
  fun testSentReplyDoesNotContainHiddenQuote() {
    openStandardReply()

    onView(withId(R.id.menuActionSend))
      .check(matches(isDisplayed()))
      .perform(click())

    //wait for enqueuing an outgoing message and return back to the message details screen
    waitForObjectWithText(SUBJECT_EXISTING_ENCRYPTED, TimeUnit.SECONDS.toMillis(10))
    pressBack()

    doAfterSendingChecks { _, rawMime, mimeMessage ->
      assertContainsOnlyOwnText(ownText = MESSAGE, rawMime = rawMime, part = mimeMessage)
    }
  }

  @Test
  fun testUploadedDraftDoesNotContainHiddenQuote() {
    openStandardReply()

    waitUntil(DraftViewModel.DELAY_TIMEOUT * 2) { uploadedDrafts.isNotEmpty() }
    assertTrue("The draft was not uploaded", uploadedDrafts.isNotEmpty())

    val rawMime = uploadedDrafts.last()
    assertContainsOnlyOwnText(
      ownText = MESSAGE,
      rawMime = rawMime,
      part = MimeMessage(Session.getInstance(Properties()), rawMime.byteInputStream())
    )
  }

  private fun openStandardReply() {
    openCraftedMessage()
    waitForObjectWithText(getResString(R.string.reply_encrypted), TimeUnit.SECONDS.toMillis(10))
    openReplyScreen(R.id.replyButton, SUBJECT_EXISTING_ENCRYPTED)

    waitUntilViewMatches(R.id.editTextEmailMessage, isDisplayed())
    openActionBarOverflowOrOptionsMenu(getTargetContext())
    onView(withText(R.string.switch_to_standard_email))
      .check(matches(isDisplayed()))
      .perform(click())
    onView(withId(R.id.editTextEmailMessage))
      .perform(replaceText(MESSAGE))
  }

  companion object {
    private const val DRAFT_ID = "r5555555555555552"
    private const val DRAFT_MESSAGE_ID = "5555555555555560"
  }
}
