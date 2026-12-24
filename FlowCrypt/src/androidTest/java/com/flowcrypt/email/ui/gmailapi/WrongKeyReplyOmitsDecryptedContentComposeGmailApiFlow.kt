/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.ui.gmailapi

import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.flowcrypt.email.R
import com.flowcrypt.email.junit.annotations.FlowCryptTestSettings
import com.flowcrypt.email.junit.annotations.OutgoingMessageConfiguration
import com.flowcrypt.email.matchers.CustomMatchers.Companion.withRecyclerViewItemCount
import com.flowcrypt.email.security.pgp.PgpEncryptAndOrSign
import com.flowcrypt.email.ui.base.BaseGmailApiTest
import com.flowcrypt.email.ui.base.BaseGmailApiTest.Companion.SUBJECT_EXISTING_ENCRYPTED
import com.flowcrypt.email.ui.base.BaseReplyOmitsDecryptedContentGmailFlow
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * Checks the "send own public key" reply, which is shown for a key mismatch and is never encrypted.
 * The message has two PGP blocks: the first one is encrypted for another key, so the app shows
 * the key mismatch error, and the second one is encrypted for the user. The app decrypts
 * the second block, so the reply must not quote it in plain text.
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
class WrongKeyReplyOmitsDecryptedContentComposeGmailApiFlow :
  BaseReplyOmitsDecryptedContentGmailFlow() {
  override val craftedText by lazy {
    PgpEncryptAndOrSign.encryptAndOrSignMsg(
      msg = "Unreadable for the user",
      pubKeys = listOf(defaultToPgpKeyDetails.publicKey)
    ) + "\n\n" + secretBlock
  }

  @Test
  fun testReplyDoesNotContainDecryptedContentOfOtherBlocks() {
    openCraftedMessage()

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
      assertContainsOnlyOwnText(
        ownText = getResString(R.string.message_was_encrypted_for_wrong_key),
        rawMime = rawMime,
        part = mimeMessage
      )
    }
  }
}
