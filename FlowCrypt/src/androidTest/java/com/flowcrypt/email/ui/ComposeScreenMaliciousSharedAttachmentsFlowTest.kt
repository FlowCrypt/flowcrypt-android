/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 */

package com.flowcrypt.email.ui

import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.flowcrypt.email.BuildConfig
import com.flowcrypt.email.Constants
import com.flowcrypt.email.R
import com.flowcrypt.email.base.BaseTest
import com.flowcrypt.email.junit.annotations.FlowCryptTestSettings
import com.flowcrypt.email.matchers.CustomMatchers.Companion.withRecyclerViewItemCount
import com.flowcrypt.email.providers.MaliciousAttachmentsProvider
import com.flowcrypt.email.rules.AddAccountToDatabaseRule
import com.flowcrypt.email.rules.AddPrivateKeyToDatabaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.rules.GrantPermissionRuleChooser
import com.flowcrypt.email.rules.RetryRule
import com.flowcrypt.email.rules.ScreenshotTestRule
import com.flowcrypt.email.rules.lazyActivityScenarioRule
import com.flowcrypt.email.ui.activity.CreateMessageActivity
import com.flowcrypt.email.util.TestGeneralUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Checks that attachments shared by a malicious app can't bypass the size limit, freeze or crash
 * the compose screen.
 */
@MediumTest
@RunWith(AndroidJUnit4::class)
@FlowCryptTestSettings(useCommonIdling = false)
class ComposeScreenMaliciousSharedAttachmentsFlowTest : BaseTest() {
  override val activeActivityRule =
    lazyActivityScenarioRule<CreateMessageActivity>(launchActivity = false)
  override val activityScenario: ActivityScenario<*>?
    get() = activeActivityRule.scenario

  @get:Rule
  var ruleChain: TestRule = RuleChain
    .outerRule(RetryRule.DEFAULT)
    .around(ClearAppSettingsRule())
    .around(GrantPermissionRuleChooser.grant(android.Manifest.permission.POST_NOTIFICATIONS))
    .around(AddAccountToDatabaseRule())
    .around(AddPrivateKeyToDatabaseRule())
    .around(activeActivityRule)
    .around(ScreenshotTestRule())

  private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
  private val draftCacheDir = File(getTargetContext().cacheDir, Constants.DRAFT_CACHE_DIR)

  @Test
  fun testRejectReportedSizeThatOverflowsInt() {
    checkMaliciousAttachmentIsSkipped(MaliciousAttachmentsProvider.OVERFLOWED_SIZE)
  }

  @Test
  fun testRejectEndlessDataWithUnderReportedSize() {
    checkMaliciousAttachmentIsSkipped(MaliciousAttachmentsProvider.ENDLESS_DATA)
  }

  @Test
  fun testDoNotCrashWhenAccessToUriIsDenied() {
    checkMaliciousAttachmentIsSkipped(MaliciousAttachmentsProvider.ACCESS_DENIED)
  }

  @Test
  fun testBlockedProviderDoesNotFreezeScreenAndCanBeCancelled() {
    launchWith(MaliciousAttachmentsProvider.uriFor(MaliciousAttachmentsProvider.BLOCKED_READ))
    assertTrue(waitForLoadingLayout())
    //the copying has started, so the reading is blocked from now on
    assertTrue(waitUntil { draftFiles().size == 1 })

    onView(withId(R.id.editTextEmailSubject))
      .perform(scrollTo(), replaceText(SUBJECT))
      .check(matches(withText(SUBJECT)))
    closeSoftKeyboard()

    onView(withId(R.id.imageButtonCancelLoadingAttachments))
      .perform(scrollTo(), click())

    assertTrue(waitForLoadingLayoutGone())
    //the partial file is deleted only after the blocked reading has been interrupted
    assertTrue(waitUntil { draftFiles().isEmpty() })
    checkAttachmentsCount(0)
  }

  @Test
  fun testRecreatedScreenKeepsSharedAttachment() {
    withNormalAttachment { file, uri ->
      launchWith(uri)
      waitForAttachment(file.name)

      activeActivityRule.getNonNullScenario().recreate()

      waitForAttachment(file.name)
      checkAttachmentsCount(1)
      assertEquals(listOf(file.readText()), draftFiles().map { it.readText() })
    }
  }

  /**
   * Shares the malicious attachment before a normal one. When the normal attachment is on the screen,
   * the malicious one has been completely processed.
   */
  private fun checkMaliciousAttachmentIsSkipped(behavior: String) {
    withNormalAttachment { file, uri ->
      launchWith(MaliciousAttachmentsProvider.uriFor(behavior), uri)
      waitForAttachment(file.name)

      checkAttachmentsCount(1)
      assertEquals(listOf(file.name), draftFiles().map { it.name })
      assertEquals(
        Lifecycle.State.RESUMED, activeActivityRule.getNonNullScenario().state
      )
    }
  }

  private fun withNormalAttachment(block: (file: File, uri: Uri) -> Unit) {
    val file = TestGeneralUtil.createFileWithTextContent("normal.txt", "some text")
    try {
      block(
        file,
        FileProvider.getUriForFile(getTargetContext(), Constants.FILE_PROVIDER_AUTHORITY, file)
      )
    } finally {
      TestGeneralUtil.deleteFiles(listOf(file))
    }
  }

  private fun launchWith(vararg uris: Uri) {
    activeActivityRule.launch(
      Intent(getTargetContext(), CreateMessageActivity::class.java).apply {
        action = Intent.ACTION_SEND_MULTIPLE
        putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(*uris))
      }
    )
  }

  private fun waitForAttachment(name: String) {
    assertNotNull(device.wait(Until.findObject(By.text(name)), TIMEOUT))
  }

  private fun checkAttachmentsCount(count: Int) {
    onView(withId(R.id.rVAttachments))
      .check(matches(withRecyclerViewItemCount(count)))
  }

  private fun waitForLoadingLayout() =
    device.wait(Until.hasObject(By.res(LOADING_LAYOUT_RES_NAME)), TIMEOUT)

  private fun waitForLoadingLayoutGone() =
    device.wait(Until.gone(By.res(LOADING_LAYOUT_RES_NAME)), TIMEOUT)

  private fun draftFiles(): List<File> = draftCacheDir.walkTopDown().filter { it.isFile }.toList()

  private fun waitUntil(condition: () -> Boolean): Boolean {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT)
    while (System.nanoTime() < deadline) {
      if (condition()) return true
      Thread.sleep(50)
    }
    return condition()
  }

  companion object {
    private const val SUBJECT = "subject"
    private const val LOADING_LAYOUT_RES_NAME =
      "${BuildConfig.APPLICATION_ID}:id/layoutLoadingAttachments"
    private val TIMEOUT = TimeUnit.SECONDS.toMillis(20)
  }
}
