/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.ui

import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.activityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.flowcrypt.email.R
import com.flowcrypt.email.base.BaseTest
import com.flowcrypt.email.junit.annotations.FlowCryptTestSettings
import com.flowcrypt.email.rules.AddAccountToDatabaseRule
import com.flowcrypt.email.rules.AddPrivateKeyToDatabaseRule
import com.flowcrypt.email.rules.BaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.rules.GrantPermissionRuleChooser
import com.flowcrypt.email.rules.RetryRule
import com.flowcrypt.email.rules.ScreenshotTestRule
import com.flowcrypt.email.security.InvalidPrivateKeysCleaner
import com.flowcrypt.email.ui.activity.MainActivity
import com.flowcrypt.email.util.InvalidPrivateKeysGenerator
import com.flowcrypt.email.util.PrivateKeysManager
import kotlinx.coroutines.flow.first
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
 * A notification about a removed key can be lost, so the app must also show a warning itself.
 */
@MediumTest
@RunWith(AndroidJUnit4::class)
@FlowCryptTestSettings(useCommonIdling = false)
class RemovedInvalidKeysWarningFlowTest : BaseTest() {
  private val addAccountToDatabaseRule = AddAccountToDatabaseRule()
  private val removeInvalidKeyRule = object : BaseRule() {
    override fun execute() = runBlocking {
      InvalidPrivateKeysGenerator.saveStubToDatabase(
        accountEntity = addAccountToDatabaseRule.account,
        validKey = PrivateKeysManager.getPgpKeyDetailsFromAssets(
          "pgp/default@flowcrypt.test_secondKey_prv_strong.asc"
        )
      )
      InvalidPrivateKeysCleaner.clean(targetContext)
    }
  }

  override val activityScenarioRule = activityScenarioRule<MainActivity>()

  @get:Rule
  var ruleChain: TestRule = RuleChain
    .outerRule(RetryRule.DEFAULT)
    .around(ClearAppSettingsRule())
    .around(GrantPermissionRuleChooser.grant(android.Manifest.permission.POST_NOTIFICATIONS))
    .around(addAccountToDatabaseRule)
    .around(AddPrivateKeyToDatabaseRule())
    .around(removeInvalidKeyRule)
    .around(activityScenarioRule)
    .around(ScreenshotTestRule())

  @Test
  fun testShowWarningUntilUserConfirmsIt() {
    assertTrue(isWarningDisplayed())

    //the user didn't confirm the warning, so it must be shown again
    activityScenarioRule.scenario.recreate()
    assertTrue(isWarningDisplayed())
    assertEquals(1, getRemovedKeysCount())

    onView(withText(android.R.string.ok)).perform(click())
    waitUntil { getRemovedKeysCount() == 0 }
    assertEquals(0, getRemovedKeysCount())
    onView(withText(R.string.invalid_private_keys_removed)).check(doesNotExist())
  }

  private fun isWarningDisplayed(): Boolean =
    UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).wait(
      Until.hasObject(By.text(getResString(R.string.invalid_private_keys_removed))),
      TimeUnit.SECONDS.toMillis(20)
    ) == true

  private fun getRemovedKeysCount() = runBlocking {
    roomDatabase.removedInvalidKeyDao().getAllFlow().first().size
  }
}
