/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.ui

import androidx.recyclerview.widget.RecyclerView
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.contrib.DrawerActions.open
import androidx.test.espresso.contrib.RecyclerViewActions.actionOnItemAtPosition
import androidx.test.espresso.matcher.ViewMatchers.hasMinimumChildCount
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.activityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.flowcrypt.email.R
import com.flowcrypt.email.api.email.JavaEmailConstants
import com.flowcrypt.email.api.email.model.LocalFolder
import com.flowcrypt.email.api.email.model.OutgoingMessageInfo
import com.flowcrypt.email.base.BaseTest
import com.flowcrypt.email.database.MessageState
import com.flowcrypt.email.junit.annotations.FlowCryptTestSettings
import com.flowcrypt.email.model.MessageEncryptionType
import com.flowcrypt.email.rules.AddAccountToDatabaseRule
import com.flowcrypt.email.rules.AddLabelsToDatabaseRule
import com.flowcrypt.email.rules.AddPrivateKeyToDatabaseRule
import com.flowcrypt.email.rules.BaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.rules.GrantPermissionRuleChooser
import com.flowcrypt.email.rules.RetryRule
import com.flowcrypt.email.rules.ScreenshotTestRule
import com.flowcrypt.email.service.ProcessingOutgoingMessageInfoHelper
import com.flowcrypt.email.ui.activity.MainActivity
import com.flowcrypt.email.util.OutgoingMessagesManager
import com.flowcrypt.email.viewaction.CustomViewActions.clickOnFolderWithName
import jakarta.mail.Flags
import jakarta.mail.internet.InternetAddress
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * The Outbox has a message that was encrypted before an invalid private key was removed.
 */
@MediumTest
@RunWith(AndroidJUnit4::class)
@FlowCryptTestSettings(useCommonIdling = false)
class BlockedOutgoingMessageFlowTest : BaseTest() {
  private val addAccountToDatabaseRule = AddAccountToDatabaseRule()
  private val addLabelsRule = AddLabelsToDatabaseRule(
    account = addAccountToDatabaseRule.account,
    folders = listOf(
      LocalFolder(
        account = addAccountToDatabaseRule.account.email,
        fullName = JavaEmailConstants.FOLDER_INBOX,
        folderAlias = JavaEmailConstants.FOLDER_INBOX,
        attributes = listOf("\\HasNoChildren")
      ),
      LocalFolder(
        account = addAccountToDatabaseRule.account.email,
        fullName = JavaEmailConstants.FOLDER_OUTBOX,
        folderAlias = JavaEmailConstants.FOLDER_OUTBOX,
        attributes = listOf("\\HasNoChildren")
      )
    )
  )
  private val addBlockedMessageRule = object : BaseRule() {
    override fun execute() = runBlocking { addBlockedMessage() }
  }

  override val activityScenarioRule = activityScenarioRule<MainActivity>()

  @get:Rule
  var ruleChain: TestRule = RuleChain
    .outerRule(RetryRule.DEFAULT)
    .around(ClearAppSettingsRule())
    .around(GrantPermissionRuleChooser.grant(android.Manifest.permission.POST_NOTIFICATIONS))
    .around(addAccountToDatabaseRule)
    .around(AddPrivateKeyToDatabaseRule())
    .around(addLabelsRule)
    .around(addBlockedMessageRule)
    .around(activityScenarioRule)
    .around(ScreenshotTestRule())

  @Test
  fun testOpenBlockedMessageToCopyText() {
    clickOnBlockedMessage()
    onView(withText(R.string.open_message)).perform(click())

    assertTrue("The message text is not displayed", isTextDisplayed(MESSAGE_TEXT))
    assertEquals(
      listOf(MessageState.ERROR_ENCRYPTED_FOR_INVALID_KEY),
      getOutboxMessages().map { it.msgState }
    )
  }

  @Test
  fun testDeleteBlockedMessage() {
    clickOnBlockedMessage()
    onView(withText(R.string.delete_message)).perform(click())

    waitUntil { getOutboxMessages().isEmpty() }
    assertTrue(getOutboxMessages().isEmpty())
  }

  @Test
  fun testRetryDialogDoesNotUnblockMessage() {
    changeMessageState(MessageState.ERROR_SENDING_FAILED)
    openOutbox()
    clickOnMessage()
    assertTrue(isTextDisplayed(getResString(R.string.message_failed_to_send, "").trim()))

    //the app removes the invalid key while the user looks at the dialog
    changeMessageState(MessageState.ERROR_ENCRYPTED_FOR_INVALID_KEY)
    onView(withText(R.string.retry)).perform(click())

    clickOnMessage()
    checkBlockedMessageDialog()
    assertEquals(
      listOf(MessageState.ERROR_ENCRYPTED_FOR_INVALID_KEY),
      getOutboxMessages().map { it.msgState }
    )
  }

  private fun clickOnBlockedMessage() {
    openOutbox()
    clickOnMessage()
    checkBlockedMessageDialog()
  }

  private fun openOutbox() {
    waitUntilViewMatches(R.id.drawer_layout, isDisplayed())
    onView(withId(R.id.drawer_layout)).perform(open())
    onView(withId(R.id.navigationView))
      .perform(clickOnFolderWithName(JavaEmailConstants.FOLDER_OUTBOX))
    waitUntilViewMatches(R.id.recyclerViewMsgs, hasMinimumChildCount(1))
    assertTrue(isTextDisplayed(SUBJECT))
  }

  private fun clickOnMessage() {
    onView(withId(R.id.recyclerViewMsgs))
      .perform(actionOnItemAtPosition<RecyclerView.ViewHolder>(0, click()))
  }

  private fun checkBlockedMessageDialog() {
    assertTrue(isTextDisplayed(getResString(R.string.warning_message_encrypted_for_invalid_key)))
    onView(withText(R.string.warning_message_encrypted_for_invalid_key))
      .check(matches(isDisplayed()))
    //a retry would send the message that is encrypted for the invalid key
    onView(withText(R.string.retry)).check(doesNotExist())
  }

  private fun isTextDisplayed(text: String): Boolean =
    UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
      .wait(Until.hasObject(By.textContains(text)), TIMEOUT) == true

  private fun changeMessageState(state: MessageState) = runBlocking {
    roomDatabase.msgDao().updateSuspend(getOutboxMessages().map { it.copy(state = state.value) })
  }

  private fun getOutboxMessages() =
    roomDatabase.msgDao().getOutboxMsgs(addAccountToDatabaseRule.account.email)

  private suspend fun addBlockedMessage() {
    val account = addAccountToDatabaseRule.account
    val address = InternetAddress(account.email)
    val outgoingMessageInfo = OutgoingMessageInfo(
      account = account.email,
      accountType = account.accountType,
      subject = SUBJECT,
      msg = MESSAGE_TEXT,
      toRecipients = listOf(address),
      from = address,
      encryptionType = MessageEncryptionType.ENCRYPTED,
      uid = 1
    )
    val messageEntity = outgoingMessageInfo.toMessageEntity(
      folder = JavaEmailConstants.FOLDER_OUTBOX,
      flags = Flags(Flags.Flag.SEEN)
    ).copy(state = MessageState.ERROR_ENCRYPTED_FOR_INVALID_KEY.value)
    val id = roomDatabase.msgDao().insertSuspend(messageEntity)

    ProcessingOutgoingMessageInfoHelper.process(
      context = getTargetContext(),
      originalOutgoingMessageInfo = outgoingMessageInfo,
      messageEntity = messageEntity.copy(id = id)
    ) {
      OutgoingMessagesManager.enqueueOutgoingMessage(getTargetContext(), id, it)
    }
  }

  companion object {
    private const val SUBJECT = "Blocked message"
    private const val MESSAGE_TEXT = "Text of the blocked message"
    private val TIMEOUT = TimeUnit.SECONDS.toMillis(20)
  }
}
