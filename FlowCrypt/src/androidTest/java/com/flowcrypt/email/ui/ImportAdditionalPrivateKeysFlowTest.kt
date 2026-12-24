/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: DenBond7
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
import com.flowcrypt.email.TestConstants
import com.flowcrypt.email.base.BaseTest
import com.flowcrypt.email.database.entity.KeyEntity
import com.flowcrypt.email.junit.annotations.DependsOnMailServer
import com.flowcrypt.email.model.KeyImportDetails
import com.flowcrypt.email.rules.AddAccountToDatabaseRule
import com.flowcrypt.email.rules.AddPrivateKeyToDatabaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.rules.GrantPermissionRuleChooser
import com.flowcrypt.email.rules.RetryRule
import com.flowcrypt.email.rules.ScreenshotTestRule
import com.flowcrypt.email.ui.activity.MainActivity
import com.flowcrypt.email.ui.activity.fragment.ImportAdditionalPrivateKeysFragmentArgs
import com.flowcrypt.email.util.InvalidPrivateKeysGenerator
import com.flowcrypt.email.util.PrivateKeysManager
import com.flowcrypt.email.util.TestGeneralUtil
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * @author Denys Bondarenko
 */
@MediumTest
@RunWith(AndroidJUnit4::class)
class ImportAdditionalPrivateKeysFlowTest : BaseTest() {
  private val addAccountToDatabaseRule = AddAccountToDatabaseRule()
  private val addPrivateKeyToDatabaseRule = AddPrivateKeyToDatabaseRule(
    accountEntity = addAccountToDatabaseRule.account,
    keyPath = "pgp/default@flowcrypt.test_secondKey_prv_default.asc",
    passphrase = TestConstants.DEFAULT_PASSWORD,
    sourceType = KeyImportDetails.SourceType.EMAIL,
    passphraseType = KeyEntity.PassphraseType.RAM
  )
  override val activityScenarioRule = activityScenarioRule<MainActivity>(
    TestGeneralUtil.genIntentForNavigationComponent(
      destinationId = R.id.importAdditionalPrivateKeysFragment,
      extras = ImportAdditionalPrivateKeysFragmentArgs(
        requestKey = UUID.randomUUID().toString(),
        addAccountToDatabaseRule.account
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
    .around(activityScenarioRule)
    .around(ScreenshotTestRule())

  @Test
  @DependsOnMailServer
  fun testButtonImportBackup() {
    waitForObjectWithText(getQuantityString(R.plurals.import_keys, 1), TimeUnit.SECONDS.toMillis(5))

    onView(withId(R.id.buttonImportBackup))
      .check(matches(isDisplayed()))
      .perform(click())

    //check that click on a button works well
    onView(withId(R.id.editTextKeyPassword))
      .check(matches(isDisplayed()))
      .perform(click())
  }

  @Test
  fun testRejectInvalidPrivateKeysFromClipboard() {
    val foreignKey = PrivateKeysManager.getPgpKeyDetailsFromAssets(
      "pgp/default@flowcrypt.test_fisrtKey_prv_strong.asc"
    )
    val invalidKeys = listOf(
      InvalidPrivateKeysGenerator.generateStub(foreignKey),
      InvalidPrivateKeysGenerator.generateKeyWithFakeProtection(
        foreignKey, TestConstants.DEFAULT_STRONG_PASSWORD
      )
    )

    for (invalidKey in invalidKeys) {
      addTextToClipboard("private key", invalidKey)
      waitForObjectWithText(
        getResString(R.string.load_from_clipboard), TimeUnit.SECONDS.toMillis(10)
      )
      onView(withId(R.id.buttonLoadFromClipboard))
        .perform(click())

      val errorMsg =
        getResString(R.string.file_has_wrong_pgp_structure, getResString(R.string.private_))
      waitForObjectWithText(errorMsg, TimeUnit.SECONDS.toMillis(10))
      onView(withText(errorMsg))
        .check(matches(isDisplayed()))
      onView(withText(R.string.cancel))
        .perform(click())
    }
  }
}
