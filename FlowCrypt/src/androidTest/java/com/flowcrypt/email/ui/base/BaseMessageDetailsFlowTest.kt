/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.ui.base

import android.text.format.Formatter
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.IdlingRegistry
import androidx.test.espresso.IdlingResource
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.contrib.RecyclerViewActions
import androidx.test.espresso.intent.Intents.intended
import androidx.test.espresso.intent.matcher.IntentMatchers.hasComponent
import androidx.test.espresso.matcher.RootMatchers.isPlatformPopup
import androidx.test.espresso.matcher.ViewMatchers
import androidx.test.espresso.matcher.ViewMatchers.assertThat
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withEffectiveVisibility
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.espresso.web.assertion.TagSoupDocumentParser
import androidx.test.espresso.web.assertion.WebViewAssertions.webContent
import androidx.test.espresso.web.matcher.DomMatchers.elementByXPath
import com.flowcrypt.email.R
import com.flowcrypt.email.api.email.EmailUtil
import com.flowcrypt.email.api.email.model.AttachmentInfo
import com.flowcrypt.email.api.email.model.IncomingMessageInfo
import com.flowcrypt.email.api.email.model.LocalFolder
import com.flowcrypt.email.api.retrofit.response.model.DecryptErrorMsgBlock
import com.flowcrypt.email.api.retrofit.response.model.MsgBlock
import com.flowcrypt.email.base.BaseTest
import com.flowcrypt.email.database.entity.MessageEntity
import com.flowcrypt.email.junit.annotations.FlowCryptTestSettings
import com.flowcrypt.email.matchers.CustomMatchers.Companion.withDrawable
import com.flowcrypt.email.matchers.CustomMatchers.Companion.withPgpBadge
import com.flowcrypt.email.matchers.CustomMatchers.Companion.withRecyclerViewItemCount
import com.flowcrypt.email.matchers.CustomMatchers.Companion.withTextContentMatcher
import com.flowcrypt.email.matchers.CustomMatchers.Companion.withToolBarText
import com.flowcrypt.email.rules.AddAccountToDatabaseRule
import com.flowcrypt.email.rules.lazyActivityScenarioRule
import com.flowcrypt.email.ui.activity.CreateMessageActivity
import com.flowcrypt.email.ui.activity.MainActivity
import com.flowcrypt.email.ui.activity.fragment.MessageDetailsFragmentArgs
import com.flowcrypt.email.ui.adapter.PgpBadgeListAdapter
import com.flowcrypt.email.util.DateTimeUtil
import com.flowcrypt.email.util.TestGeneralUtil
import org.hamcrest.Matchers
import org.hamcrest.Matchers.`is`
import org.hamcrest.Matchers.not
import org.hamcrest.Matchers.notNullValue
import org.junit.After
import java.util.concurrent.TimeUnit

/**
 * @author Denys Bondarenko
 */
@FlowCryptTestSettings(useIntents = true)
abstract class BaseMessageDetailsFlowTest : BaseTest() {
  override val activeActivityRule =
    lazyActivityScenarioRule<MainActivity>(launchActivity = false)
  override val activityScenario: ActivityScenario<*>?
    get() = activeActivityRule.scenario
  protected open val addAccountToDatabaseRule = AddAccountToDatabaseRule()

  protected val localFolder: LocalFolder
    get() = LocalFolder(
      addAccountToDatabaseRule.account.email,
      fullName = "INBOX",
      folderAlias = "INBOX",
      msgCount = 1,
      attributes = listOf("\\HasNoChildren")
    )

  private var idlingForWebView: IdlingResource? = null

  @After
  fun unregisterDecryptionIdling() {
    idlingForWebView?.let { IdlingRegistry.getInstance().unregister(it) }
  }

  protected fun launchActivity(msgEntity: MessageEntity) {
    activeActivityRule.launch(
      TestGeneralUtil.genIntentForNavigationComponent(
        destinationId = R.id.messageDetailsFragment,
        extras = MessageDetailsFragmentArgs(
          localFolder = localFolder,
          messageEntity = msgEntity
        ).toBundle()
      )
    )
    registerAllIdlingResources()
  }

  protected fun testStandardMsgPlaintextInternal(): IncomingMessageInfo? {
    val incomingMessageInfo = getMsgInfo(
      path = "messages/info/standard_msg_info_plaintext.json",
      mimeMsgPath = "messages/mime/standard_msg_info_plaintext.txt",
      accountEntity = addAccountToDatabaseRule.accountEntityWithDecryptedInfo
    )
    baseCheck(incomingMessageInfo)
    onView(withId(R.id.tVTo))
      .check(matches(withText(getResString(R.string.to_receiver, getResString(R.string.me)))))

    return incomingMessageInfo
  }

  protected fun matchReplyButtons(msgEntity: MessageEntity) {
    //the reply buttons are shown only after the message is rendered
    waitUntilViewMatches(
      R.id.layoutReplyButtons,
      withEffectiveVisibility(ViewMatchers.Visibility.VISIBLE),
      timeoutMs = TimeUnit.SECONDS.toMillis(30)
    )
    onView(withId(R.id.replyButton))
      .perform(scrollTo())
      .check(matches(isDisplayed()))
    onView(withId(R.id.replyAllButton))
      .check(matches(isDisplayed()))
    onView(withId(R.id.forwardButton))
      .check(matches(isDisplayed()))

    val buttonsColorId: Int
    if (msgEntity.isEncrypted == true) {
      buttonsColorId = R.color.colorPrimary
      onView(withId(R.id.replyButton))
        .check(matches(withText(getResString(R.string.reply_encrypted))))
      onView(withId(R.id.replyAllButton))
        .check(matches(withText(getResString(R.string.reply_all_encrypted))))
      onView(withId(R.id.forwardButton))
        .check(matches(withText(getResString(R.string.forward_encrypted))))
    } else {
      buttonsColorId = R.color.red
      onView(withId(R.id.replyButton))
        .check(matches(withText(getResString(R.string.reply))))
      onView(withId(R.id.replyAllButton))
        .check(matches(withText(getResString(R.string.reply_all))))
      onView(withId(R.id.forwardButton))
        .check(matches(withText(getResString(R.string.forward))))
    }

    onView(withId(R.id.replyButton))
      .check(matches(withDrawable(resId = R.drawable.ic_reply, tintColor = buttonsColorId)))
    onView(withId(R.id.replyAllButton))
      .check(matches(withDrawable(resId = R.drawable.ic_reply_all, tintColor = buttonsColorId)))
    onView(withId(R.id.forwardButton))
      .check(matches(withDrawable(resId = R.drawable.ic_forward, tintColor = buttonsColorId)))
  }

  protected fun baseCheckWithAtt(
    incomingMsgInfo: IncomingMessageInfo?,
    att: AttachmentInfo?,
    actionBeforeProceed: () -> Unit = {}
  ) {
    assertThat(incomingMsgInfo, notNullValue())

    val msgEntity = incomingMsgInfo!!.msgEntity
    launchActivity(msgEntity)

    actionBeforeProceed.invoke()

    matchHeader(incomingMsgInfo)
    //checkWebViewText(incomingMsgInfo.text) temporary disabled
    //attachments are shown only after the message is parsed
    waitUntilViewMatches(R.id.layoutAtt, isDisplayed(), timeoutMs = TimeUnit.SECONDS.toMillis(30))
    matchAtt(att)
    matchReplyButtons(msgEntity)
  }

  protected fun matchHeader(incomingMsgInfo: IncomingMessageInfo?) {
    val msgEntity = incomingMsgInfo?.msgEntity
    requireNotNull(msgEntity)

    onView(withId(R.id.textViewSenderAddress))
      .check(matches(withText(EmailUtil.getFirstAddressString(msgEntity.from))))
    onView(withId(R.id.textViewDate))
      .check(
        matches(
          withText(DateTimeUtil.formatSameDayTime(getTargetContext(), msgEntity.receivedDate))
        )
      )
    onView(withId(R.id.textViewSubject))
      .check(
        matches(
          Matchers.anyOf(
            withText(msgEntity.subject),
            withText(incomingMsgInfo.inlineSubject?.let { getHtmlString(it) })
          )
        )
      )
  }

  private fun matchAtt(att: AttachmentInfo?) {
    requireNotNull(att)
    onView(withId(R.id.textViewAttachmentName))
      .check(matches(withText(att.name)))
    onView(withId(R.id.textViewAttSize))
      .check(matches(withText(Formatter.formatFileSize(getContext(), att.encodedSize))))
  }

  protected fun checkWebViewText(html: String?) {
    val document = TagSoupDocumentParser.newInstance().parse(html)
    val bodyElements = document.getElementsByTagName("body")

    val content = (0 until bodyElements.length)
      .asSequence()
      .map { bodyElements.item(it) }
      .filter { it.textContent.isNotEmpty() }
      .joinToString(separator = "\n") { it.textContent }
      .trim()

    checkWebViewWithJavascript(withId(R.id.emailWebView)) { webView ->
      webView.check(webContent(elementByXPath("/html/body", withTextContentMatcher(`is`(content)))))
    }
  }

  protected fun testMissingKey(incomingMsgInfo: IncomingMessageInfo?) {
    assertThat(incomingMsgInfo, notNullValue())

    val details = incomingMsgInfo!!.msgEntity

    launchActivity(details)
    Thread.sleep(2000)
    matchHeader(incomingMsgInfo)

    val block = incomingMsgInfo.msgBlocks?.get(1) as DecryptErrorMsgBlock
    val errorMsg = getResString(R.string.decrypt_error_current_key_cannot_open_message)

    onView(withId(R.id.textViewErrorMessage))
      .check(matches(withText(errorMsg)))

    testSwitch(block.content ?: "")
    matchReplyButtons(details)
  }

  protected fun testSwitch(content: String) {
    onView(withId(R.id.textViewOrigPgpMsg))
      .check(matches(not(isDisplayed())))
    onView(withId(R.id.switchShowOrigMsg))
      .check(matches(not(isChecked())))
      .perform(scrollTo(), click())
    onView(withId(R.id.textViewOrigPgpMsg))
      .check(matches(isDisplayed()))
    onView(withId(R.id.textViewOrigPgpMsg))
      .check(matches(withText(content)))
    onView(withId(R.id.switchShowOrigMsg))
      .check(matches(isChecked()))
      .perform(scrollTo(), click())
    onView(withId(R.id.textViewOrigPgpMsg))
      .check(matches(not(isDisplayed())))
  }

  protected fun baseCheck(
    incomingMsgInfo: IncomingMessageInfo?,
    checkWebContent: Boolean = true,
    actionBeforeMatchingReplyButtons: () -> Unit = {}
  ) {
    assertThat(incomingMsgInfo, notNullValue())

    val details = incomingMsgInfo!!.msgEntity
    launchActivity(details)
    matchHeader(incomingMsgInfo)

    if (checkWebContent) {
      Thread.sleep(2000)//need to wait while the content will be displayed in WebView
      incomingMsgInfo.msgBlocks?.firstOrNull { it.type == MsgBlock.Type.PLAIN_HTML }?.let {
        checkWebViewText(it.content)
      }
    }

    actionBeforeMatchingReplyButtons.invoke()
    matchReplyButtons(details)
  }

  protected fun testTopReplyAction(title: String): IncomingMessageInfo? {
    val incomingMessageInfo = testStandardMsgPlaintextInternal()

    onView(withId(R.id.imageButtonMoreOptions))
      .check(matches(isDisplayed()))
      .perform(scrollTo(), click())

    onView(withText(title))
      .inRoot(isPlatformPopup())
      .perform(click())

    intended(hasComponent(CreateMessageActivity::class.java.name))

    onView(withId(R.id.toolbar))
      .check(matches(withToolBarText(title)))

    return incomingMessageInfo
  }

  protected fun testPgpBadges(
    badgeCount: Int,
    vararg badgeTypes: PgpBadgeListAdapter.PgpBadge.Type
  ) {
    /*
     The badges are shown after the message is processed asynchronously. Wait for the expected
     types, not for the count only: while the app looks up the sender's key, the list already has
     the final count with VERIFYING_SIGNATURE that is replaced later.
     */
    val expectedTypes = badgeTypes.toSet()
    waitUntil(TimeUnit.SECONDS.toMillis(10)) {
      runCatching {
        //the default failure handler takes a screenshot on every failed check
        onView(withId(R.id.rVPgpBadges))
          .withFailureHandler { error, _ -> throw error }
          .check { view, noViewFoundException ->
            if (noViewFoundException != null) throw noViewFoundException
            val adapter = (view as RecyclerView).adapter as PgpBadgeListAdapter
            val actualTypes = adapter.currentList.map { it.type }
            if (actualTypes.size != badgeCount || !actualTypes.containsAll(expectedTypes)) {
              throw AssertionError("Unexpected PGP badges: $actualTypes")
            }
          }
      }.isSuccess
    }
    onView(withId(R.id.rVPgpBadges))
      .check(matches(withRecyclerViewItemCount(badgeCount)))

    for (badgeType in badgeTypes) {
      onView(withId(R.id.rVPgpBadges))
        .perform(
          RecyclerViewActions.scrollToHolder(
            withPgpBadge(PgpBadgeListAdapter.PgpBadge(badgeType))
          )
        )
    }
  }
}
