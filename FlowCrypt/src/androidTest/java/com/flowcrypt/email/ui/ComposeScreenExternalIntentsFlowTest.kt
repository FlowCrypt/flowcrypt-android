/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.net.MailTo
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.openActionBarOverflowOrOptionsMenu
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.contrib.RecyclerViewActions.scrollTo
import androidx.test.espresso.intent.Intents
import androidx.test.espresso.intent.Intents.intending
import androidx.test.espresso.intent.matcher.IntentMatchers.hasAction
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.flowcrypt.email.Constants
import com.flowcrypt.email.R
import com.flowcrypt.email.TestConstants
import com.flowcrypt.email.base.BaseTest
import com.flowcrypt.email.extensions.android.content.getParcelableExtraViaExt
import com.flowcrypt.email.junit.annotations.FlowCryptTestSettings
import com.flowcrypt.email.matchers.CustomMatchers.Companion.withRecyclerViewItemCount
import com.flowcrypt.email.rules.AddAccountToDatabaseRule
import com.flowcrypt.email.rules.AddPrivateKeyToDatabaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.rules.FlowCryptMockWebServerRule
import com.flowcrypt.email.rules.GrantPermissionRuleChooser
import com.flowcrypt.email.rules.RetryRule
import com.flowcrypt.email.rules.ScreenshotTestRule
import com.flowcrypt.email.rules.lazyActivityScenarioRule
import com.flowcrypt.email.ui.activity.CreateMessageActivity
import com.flowcrypt.email.util.TestGeneralUtil
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.apache.commons.io.FileUtils
import org.hamcrest.Matchers.allOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.io.File
import java.io.UnsupportedEncodingException
import java.net.HttpURLConnection
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Random
import java.util.UUID

/**
 * @author Denys Bondarenko
 */
@MediumTest
@RunWith(AndroidJUnit4::class)
@FlowCryptTestSettings(useCommonIdling = false)
class ComposeScreenExternalIntentsFlowTest : BaseTest() {
  override val activeActivityRule =
    lazyActivityScenarioRule<CreateMessageActivity>(launchActivity = false)
  override val activityScenario: ActivityScenario<*>?
    get() = activeActivityRule.scenario

  private val mockWebServerRule =
    FlowCryptMockWebServerRule(TestConstants.MOCK_WEB_SERVER_PORT, object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        if (request.path?.startsWith("/attester/pub", ignoreCase = true) == true) {
          val lastSegment = request.requestUrl?.pathSegments?.lastOrNull()

          when {
            TestConstants.RECIPIENT_WITHOUT_PUBLIC_KEY_ON_ATTESTER.equals(lastSegment, true) -> {
              return MockResponse().setResponseCode(HttpURLConnection.HTTP_NOT_FOUND)
                .setBody(TestGeneralUtil.readResourceAsString("2.txt"))
            }

            TestConstants.RECIPIENT_WITH_PUBLIC_KEY_ON_ATTESTER.equals(lastSegment, true) -> {
              return MockResponse().setResponseCode(HttpURLConnection.HTTP_OK)
                .setBody(TestGeneralUtil.readResourceAsString("3.txt"))
            }
          }
        }

        return MockResponse().setResponseCode(HttpURLConnection.HTTP_NOT_FOUND)
      }
    })
  private val addAccountToDatabaseRule = AddAccountToDatabaseRule()
  private val addPrivateKeyToDatabaseRule = AddPrivateKeyToDatabaseRule()

  @get:Rule
  var ruleChain: TestRule = RuleChain
    .outerRule(RetryRule.DEFAULT)
    .around(ClearAppSettingsRule())
    .around(GrantPermissionRuleChooser.grant(android.Manifest.permission.POST_NOTIFICATIONS))
    .around(mockWebServerRule)
    .around(addAccountToDatabaseRule)
    .around(addPrivateKeyToDatabaseRule)
    .around(activeActivityRule)
    .around(ScreenshotTestRule())

  private val randomActionForRFC6068: String
    get() = if (Random().nextBoolean()) Intent.ACTION_SENDTO else Intent.ACTION_VIEW

  private lateinit var atts: MutableList<File>

  @Before
  fun setUp() {
    atts = mutableListOf()

    for (i in 0 until ATTACHMENTS_COUNT) {
      atts.add(
        TestGeneralUtil.createFileWithTextContent("$i.txt", UUID.randomUUID().toString())
      )
    }
  }

  @After
  fun cleanResources() {
    TestGeneralUtil.deleteFiles(atts)
  }

  @Test
  fun testEmptyUri() {
    activeActivityRule.launch(genIntentForUri(randomActionForRFC6068, null))
    checkViewsOnScreen()
  }

  @Test
  fun testToSubjectBody() {
    activeActivityRule.launch(
      genIntentForUri(
        randomActionForRFC6068, MailTo.MAILTO_SCHEME + recipients[0]
            + "?subject=" + ENCODED_SUBJECT + "&body=" + ENCODED_BODY
      )
    )
    checkViewsOnScreen(
      to = arrayOf(recipients[0]),
      subject = ENCODED_SUBJECT,
      body = ENCODED_BODY
    )
  }

  @Test
  fun testToParamSubjectBody() {
    activeActivityRule.launch(
      genIntentForUri(
        randomActionForRFC6068, MailTo.MAILTO_SCHEME + "?to=" + recipients[0]
            + "&subject=" + ENCODED_SUBJECT + "&body=" + ENCODED_BODY
      )
    )
    checkViewsOnScreen(
      to = arrayOf(recipients[0]),
      subject = ENCODED_SUBJECT,
      body = ENCODED_BODY
    )
  }

  @Test
  fun testToToParamSubjectBody() {
    activeActivityRule.launch(
      genIntentForUri(
        randomActionForRFC6068, MailTo.MAILTO_SCHEME + recipients[0]
            + "?to=" + recipients[1] + "&subject=" + ENCODED_SUBJECT + "&body=" + ENCODED_BODY
      )
    )
    checkViewsOnScreen(
      to = recipients,
      subject = ENCODED_SUBJECT,
      body = ENCODED_BODY
    )
  }

  @Test
  fun testToParamToSubjectBody() {
    activeActivityRule.launch(
      genIntentForUri(
        randomActionForRFC6068, MailTo.MAILTO_SCHEME + "?to=" + recipients[0]
            + "," + recipients[1] + "&subject=" + ENCODED_SUBJECT + "&body=" + ENCODED_BODY
      )
    )
    checkViewsOnScreen(
      to = recipients,
      subject = ENCODED_SUBJECT,
      body = ENCODED_BODY
    )
  }

  @Test
  fun testMultiToSubjectBody() {
    activeActivityRule.launch(
      genIntentForUri(
        randomActionForRFC6068, MailTo.MAILTO_SCHEME + recipients[0]
            + "," + recipients[1] + "?subject=" + ENCODED_SUBJECT + "&body=" + ENCODED_BODY
      )
    )
    checkViewsOnScreen(
      to = recipients,
      subject = ENCODED_SUBJECT,
      body = ENCODED_BODY
    )
  }

  @Test
  fun testMultiToParamSubjectBody() {
    activeActivityRule.launch(
      genIntentForUri(
        randomActionForRFC6068, MailTo.MAILTO_SCHEME + "?to=" + recipients[0]
            + "&to=" + recipients[1] + "&subject=" + ENCODED_SUBJECT + "&body=" + ENCODED_BODY
      )
    )
    checkViewsOnScreen(
      to = recipients,
      subject = ENCODED_SUBJECT,
      body = ENCODED_BODY
    )
  }

  @Test
  fun testEmptyMailToSchema() {
    activeActivityRule.launch(genIntentForUri(randomActionForRFC6068, MailTo.MAILTO_SCHEME))
    checkViewsOnScreen()
  }

  @Test
  fun testSendEmptyExtras() {
    activeActivityRule.launch(generateIntentWithExtras(action = Intent.ACTION_SEND))
    checkViewsOnScreen()
  }

  @Test
  fun testSendExtSubject() {
    activeActivityRule.launch(
      generateIntentWithExtras(action = Intent.ACTION_SEND, extraSubject = Intent.EXTRA_SUBJECT)
    )
    checkViewsOnScreen(subject = Intent.EXTRA_SUBJECT)
  }

  @Test
  fun testSendExtBody() {
    activeActivityRule.launch(
      generateIntentWithExtras(action = Intent.ACTION_SEND, extraMsg = Intent.EXTRA_TEXT)
    )
    checkViewsOnScreen(body = Intent.EXTRA_TEXT)
  }

  @Test
  fun testSendAtt() {
    activeActivityRule.launch(
      generateIntentWithExtras(action = Intent.ACTION_SEND, attachmentsCount = 1)
    )
    checkViewsOnScreen(attachmentsCount = 1)
  }

  @Test
  fun testSendExtSubjectExtBody() {
    activeActivityRule.launch(
      generateIntentWithExtras(
        action = Intent.ACTION_SEND,
        extraSubject = Intent.EXTRA_SUBJECT,
        extraMsg = Intent.EXTRA_TEXT
      )
    )
    checkViewsOnScreen(subject = Intent.EXTRA_SUBJECT, body = Intent.EXTRA_TEXT)
  }

  @Test
  fun testSendExtSubjectAtt() {
    activeActivityRule.launch(
      generateIntentWithExtras(
        action = Intent.ACTION_SEND,
        extraSubject = Intent.EXTRA_SUBJECT,
        attachmentsCount = 1
      )
    )
    checkViewsOnScreen(subject = Intent.EXTRA_SUBJECT, attachmentsCount = 1)
  }

  @Test
  fun testSendExtBodyAtt() {
    activeActivityRule.launch(
      generateIntentWithExtras(
        action = Intent.ACTION_SEND,
        extraMsg = Intent.EXTRA_TEXT,
        attachmentsCount = 1
      )
    )
    checkViewsOnScreen(body = Intent.EXTRA_TEXT, attachmentsCount = 1)
  }

  @Test
  fun testSendExtSubjectExtBodyAtt() {
    activeActivityRule.launch(
      generateIntentWithExtras(
        action = Intent.ACTION_SEND,
        extraSubject = Intent.EXTRA_SUBJECT,
        extraMsg = Intent.EXTRA_TEXT,
        attachmentsCount = 1
      )
    )
    checkViewsOnScreen(
      subject = Intent.EXTRA_SUBJECT,
      body = Intent.EXTRA_TEXT,
      attachmentsCount = 1
    )
  }

  @Test
  fun testSendMultipleMultiAtt() {
    activeActivityRule.launch(
      generateIntentWithExtras(
        action = Intent.ACTION_SEND_MULTIPLE,
        attachmentsCount = atts.size
      )
    )
    checkViewsOnScreen(attachmentsCount = atts.size)
  }

  @Test
  fun testSendMultipleExtSubjectExtBodyMultiAtt() {
    activeActivityRule.launch(
      generateIntentWithExtras(
        action = Intent.ACTION_SEND_MULTIPLE,
        extraSubject = Intent.EXTRA_SUBJECT,
        extraMsg = Intent.EXTRA_TEXT, attachmentsCount = atts.size
      )
    )
    checkViewsOnScreen(
      subject = Intent.EXTRA_SUBJECT,
      body = Intent.EXTRA_TEXT,
      attachmentsCount = atts.size
    )
  }

  @Test
  fun testSendExtToCcBcc() {
    val to = "to@to.to"
    val cc = "cc@cc.cc"
    val bcc = "bcc@bcc.bcc"
    activeActivityRule.launch(
      generateIntentWithExtras(
        action = Intent.ACTION_SEND,
        to = arrayOf(to),
        cc = arrayOf(cc),
        bcc = arrayOf(bcc)
      )
    )
    checkViewsOnScreen(
      to = arrayOf(to),
      cc = arrayOf(cc),
      bcc = arrayOf(bcc)
    )
  }

  @Test
  fun testDoNotSupportAttWithFileSchema() {
    activeActivityRule.launch(
      generateIntentWithExtras(
        Intent.ACTION_SEND,
        Intent.EXTRA_SUBJECT,
        Intent.EXTRA_TEXT,
        0
      ).apply {
        putExtra(Intent.EXTRA_STREAM, atts.first())
      })
    checkViewsOnScreen(subject = Intent.EXTRA_SUBJECT, body = Intent.EXTRA_TEXT)
  }

  @Test
  fun testIgnoreInternalNavigationDeepLinkExtrasForExternalSendIntent() {
    val externalSubject = "safe external subject"
    val externalBody = "safe external body"
    val externalAttachmentName = atts.first().name
    assertEquals(0, roomDatabase.msgDao().getOutboxMsgs(addAccountToDatabaseRule.account.email).size)
    val intent = requireNotNull(
      TestGeneralUtil.genIntentForNavigationComponent(
        navGraphId = R.navigation.create_msg_graph,
        activityClass = CreateMessageActivity::class.java,
        destinationId = R.id.createOutgoingMessageDialogFragment,
      )
    ).apply {
      action = Intent.ACTION_SEND
      type = "text/plain"
      putExtra(Intent.EXTRA_SUBJECT, externalSubject)
      putExtra(Intent.EXTRA_TEXT, externalBody)
      putExtra(Intent.EXTRA_STREAM, genUriFromFile(atts.first()))
    }

    activeActivityRule.launch(intent)

    checkViewsOnScreen(subject = externalSubject, body = externalBody, attachmentsCount = 1)
    onView(withText(externalAttachmentName)).check(matches(isDisplayed()))
    activeActivityRule.getNonNullScenario().onActivity { activity ->
      assertFalse(activity.isFinishing)
      assertFalse(activity.isDestroyed)
    }
    assertEquals(0, roomDatabase.msgDao().getOutboxMsgs(addAccountToDatabaseRule.account.email).size)
  }

  @Test
  fun testPreviewSharedAttachment() {
    activeActivityRule.launch(
      generateIntentWithExtras(action = Intent.ACTION_SEND, attachmentsCount = 1)
    )
    waitUntilViewMatches(R.id.rVAttachments, withRecyclerViewItemCount(1))
    closeSoftKeyboard()

    Intents.init()
    try {
      intending(hasAction(Intent.ACTION_CHOOSER))
        .respondWith(Instrumentation.ActivityResult(Activity.RESULT_OK, null))
      onView(withId(R.id.imageButtonPreviewAtt)).perform(click())

      val chooserIntent = Intents.getIntents().single { it.action == Intent.ACTION_CHOOSER }
      val previewIntent =
        requireNotNull(chooserIntent.getParcelableExtraViaExt<Intent>(Intent.EXTRA_INTENT))
      val uri = requireNotNull(previewIntent.data)
      assertEquals(ContentResolver.SCHEME_CONTENT, uri.scheme)
      assertTrue(previewIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
      val previewedText = getTargetContext().contentResolver.openInputStream(uri)
        ?.use { it.reader().readText() }
      assertEquals(atts.first().readText(), previewedText)
    } finally {
      Intents.release()
    }
  }

  @Test
  fun testPublicKeyIsNotAttachedIfItExceedsSizeLimit() {
    val largestFile = TestGeneralUtil.createFileWithContent(
      "largest.bin",
      ByteArray((Constants.MAX_TOTAL_ATTACHMENT_SIZE_IN_BYTES - 1).toInt())
    )
    atts.add(largestFile)
    activeActivityRule.launch(
      generateIntentWithExtras(action = Intent.ACTION_SEND).apply {
        putExtra(Intent.EXTRA_STREAM, genUriFromFile(largestFile))
      }
    )
    waitUntilViewMatches(R.id.rVAttachments, withRecyclerViewItemCount(1))

    openActionBarOverflowOrOptionsMenu(getTargetContext())
    onView(withText(R.string.include_public_key))
      .perform(click())

    val warning = getResString(
      R.string.template_warning_max_total_attachments_size,
      FileUtils.byteCountToDisplaySize(Constants.MAX_TOTAL_ATTACHMENT_SIZE_IN_BYTES)
    )
    waitUntilViewMatches(
      viewId = com.google.android.material.R.id.snackbar_text,
      matcher = withText(warning)
    )
    onView(withId(R.id.rVAttachments))
      .check(matches(withRecyclerViewItemCount(1)))
  }

  private fun genIntentForUri(action: String?, stringUri: String?): Intent {
    return Intent(getTargetContext(), CreateMessageActivity::class.java).apply {
      this.action = action
      stringUri?.let { this.data = Uri.parse(it) }
    }
  }


  private fun generateIntentWithExtras(
    action: String? = null,
    extraSubject: String? = null,
    extraMsg: CharSequence? = null,
    attachmentsCount: Int = 0,
    to: Array<String>? = null,
    cc: Array<String>? = null,
    bcc: Array<String>? = null
  ): Intent {
    val intent = Intent(getTargetContext(), CreateMessageActivity::class.java)
    intent.action = action
    intent.putExtra(Intent.EXTRA_SUBJECT, extraSubject)
    intent.putExtra(Intent.EXTRA_TEXT, extraMsg)
    intent.putExtra(Intent.EXTRA_EMAIL, to)
    intent.putExtra(Intent.EXTRA_CC, cc)
    intent.putExtra(Intent.EXTRA_BCC, bcc)

    if (attachmentsCount > 0) {
      if (attachmentsCount == 1) {
        intent.putExtra(Intent.EXTRA_STREAM, genUriFromFile(atts.first()))
      } else {
        val attachmentUris = ArrayList<Uri>()
        for (att in atts) {
          attachmentUris.add(genUriFromFile(att))
        }
        intent.putExtra(Intent.EXTRA_STREAM, attachmentUris)
      }
    }
    return intent
  }

  private fun checkViewsOnScreen(
    subject: String? = null,
    body: CharSequence? = null,
    attachmentsCount: Int = 0,
    to: Array<String> = arrayOf(),
    cc: Array<String> = arrayOf(),
    bcc: Array<String> = arrayOf()
  ) {
    Thread.sleep(2000)

    onView(withText(R.string.compose))
      .check(matches(isDisplayed()))
    closeSoftKeyboard()

    checkRecipients(R.id.recyclerViewChipsTo, to)
    if (cc.isNotEmpty()) {
      checkRecipients(R.id.recyclerViewChipsCc, cc)
    }
    if (bcc.isNotEmpty()) {
      checkRecipients(R.id.recyclerViewChipsBcc, bcc)
    }

    checkSubject(subject)
    checkBody(body)
    checkAtts(attachmentsCount)
  }

  private fun checkAtts(attachmentsCount: Int) {
    //shared attachments are copied in the background
    waitUntilViewMatches(
      viewId = R.id.rVAttachments,
      matcher = withRecyclerViewItemCount(attachmentsCount)
    )

    atts.take(attachmentsCount).forEach {
      onView(withId(R.id.rVAttachments))
        .perform(
          scrollTo<ViewHolder>(
            allOf(
              hasDescendant(withText(it.name)),
              hasDescendant(withId(R.id.imageButtonPreviewAtt))
            )
          )
        )
    }
  }

  private fun checkBody(body: CharSequence?) {
    if (body != null) {
      onView(withId(R.id.editTextEmailMessage))
        .check(matches(isDisplayed()))
        .check(matches(withText(getRidOfCharacterSubstitutes(body.toString()))))
    } else {
      onView(withId(R.id.editTextEmailMessage))
        .check(matches(isDisplayed()))
        .check(matches(withText("")))
    }
  }

  private fun checkSubject(subject: String?) {
    if (subject != null) {
      onView(withId(R.id.editTextEmailSubject))
        .check(matches(isDisplayed()))
        .check(matches(withText(getRidOfCharacterSubstitutes(subject))))
    } else {
      onView(withId(R.id.editTextEmailSubject))
        .check(matches(isDisplayed()))
        .check(matches(withText("")))
    }
  }

  private fun checkRecipients(
    viewId: Int,
    recipients: Array<String> = arrayOf(),
  ) {
    val recipientsCount = recipients.size
    if (recipientsCount > 0) {
      onView(withId(viewId))
        .check(matches(isDisplayed()))
        .check(matches(withRecyclerViewItemCount(recipientsCount + 1)))

      for (recipient in recipients) {
        onView(withId(viewId))
          .perform(scrollTo<ViewHolder>(withText(recipient)))
      }
    } else {
      onView(withId(viewId))
        .check(matches(isDisplayed()))
        .check(matches(withRecyclerViewItemCount(1)))
    }
  }

  private fun getRidOfCharacterSubstitutes(message: String): String {
    return try {
      URLDecoder.decode(message, StandardCharsets.UTF_8.displayName())
    } catch (e: UnsupportedEncodingException) {
      e.printStackTrace()
      message
    }
  }

  private fun genUriFromFile(file: File): Uri {
    return FileProvider.getUriForFile(
      ApplicationProvider.getApplicationContext(), Constants
        .FILE_PROVIDER_AUTHORITY, file
    )
  }

  companion object {
    private const val ATTACHMENTS_COUNT = 3
    private const val ENCODED_SUBJECT = "some%20subject"
    private const val ENCODED_BODY = "some%20body"

    private val recipients: Array<String> = arrayOf(
      TestConstants.RECIPIENT_WITH_PUBLIC_KEY_ON_ATTESTER,
      TestConstants.RECIPIENT_WITHOUT_PUBLIC_KEY_ON_ATTESTER
    )
  }
}
