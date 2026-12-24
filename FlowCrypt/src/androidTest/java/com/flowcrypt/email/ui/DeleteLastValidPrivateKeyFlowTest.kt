/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.ui

import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.rules.activityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.flowcrypt.email.R
import com.flowcrypt.email.base.BaseTest
import com.flowcrypt.email.database.FlowCryptRoomDatabase
import com.flowcrypt.email.junit.annotations.FlowCryptTestSettings
import com.flowcrypt.email.rules.AddAccountToDatabaseRule
import com.flowcrypt.email.rules.AddPrivateKeyToDatabaseRule
import com.flowcrypt.email.rules.BaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.rules.GrantPermissionRuleChooser
import com.flowcrypt.email.rules.RetryRule
import com.flowcrypt.email.rules.ScreenshotTestRule
import com.flowcrypt.email.ui.activity.MainActivity
import com.flowcrypt.email.ui.activity.fragment.PrivateKeyDetailsFragmentArgs
import com.flowcrypt.email.util.InvalidPrivateKeysGenerator
import com.flowcrypt.email.util.PrivateKeysManager
import com.flowcrypt.email.util.TestGeneralUtil
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * The database has one valid key and one invalid key that the app doesn't use.
 */
@MediumTest
@RunWith(AndroidJUnit4::class)
@FlowCryptTestSettings(useCommonIdling = false)
class DeleteLastValidPrivateKeyFlowTest : BaseTest() {
  private val addAccountToDatabaseRule = AddAccountToDatabaseRule()
  private val addPrivateKeyToDatabaseRule = AddPrivateKeyToDatabaseRule()
  private val addInvalidPrivateKeyRule = object : BaseRule() {
    override fun execute() {
      InvalidPrivateKeysGenerator.saveStubToDatabase(
        accountEntity = addAccountToDatabaseRule.account,
        validKey = PrivateKeysManager.getPgpKeyDetailsFromAssets(
          "pgp/default@flowcrypt.test_secondKey_prv_strong.asc"
        )
      )
    }
  }

  override val activityScenarioRule = activityScenarioRule<MainActivity>(
    TestGeneralUtil.genIntentForNavigationComponent(
      destinationId = R.id.privateKeyDetailsFragment,
      extras = PrivateKeyDetailsFragmentArgs(
        fingerprint = addPrivateKeyToDatabaseRule.pgpKeyRingDetails.fingerprint
      ).toBundle()
    )
  )

  @get:Rule
  var ruleChain: TestRule = RuleChain
    .outerRule(RetryRule.DEFAULT)
    .around(ClearAppSettingsRule())
    .around(GrantPermissionRuleChooser.grant(android.Manifest.permission.POST_NOTIFICATIONS))
    .around(addAccountToDatabaseRule)
    .around(addPrivateKeyToDatabaseRule)
    .around(addInvalidPrivateKeyRule)
    .around(activityScenarioRule)
    .around(ScreenshotTestRule())

  @Test
  fun testCanNotDeleteLastValidPrivateKey() {
    onView(withId(R.id.menuActionDeleteKey)).perform(click())
    waitForObjectWithText(getQuantityString(R.plurals.delete_key_question, 1), TIMEOUT)
    onView(withText(android.R.string.ok)).perform(click())

    waitForObjectWithText(getResString(R.string.please_leave_at_least_one_key), TIMEOUT)
    onView(withText(R.string.please_leave_at_least_one_key)).check(matches(isDisplayed()))
    assertNotNull(
      FlowCryptRoomDatabase.getDatabase(getTargetContext()).keysDao()
        .getKeyByAccountAndFingerprint(
          addAccountToDatabaseRule.account.email,
          addPrivateKeyToDatabaseRule.pgpKeyRingDetails.fingerprint
        )
    )
  }

  companion object {
    private val TIMEOUT = TimeUnit.SECONDS.toMillis(10)
  }
}
