/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.jetpack.viewmodel

import android.app.Application
import androidx.lifecycle.asFlow
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import com.flowcrypt.email.TestConstants
import com.flowcrypt.email.api.retrofit.response.base.Result
import com.flowcrypt.email.database.FlowCryptRoomDatabase
import com.flowcrypt.email.database.entity.RecipientEntity
import com.flowcrypt.email.rules.AddAccountToDatabaseRule
import com.flowcrypt.email.rules.AddPrivateKeyToDatabaseRule
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.util.AccountDaoManager
import com.flowcrypt.email.util.PrivateKeysManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@MediumTest
@RunWith(AndroidJUnit4::class)
class PrivateKeysViewModelDeleteKeysTest {
  private val application = ApplicationProvider.getApplicationContext<Application>()
  private val roomDatabase = FlowCryptRoomDatabase.getDatabase(application)
  private val otherAccountRule =
    AddAccountToDatabaseRule(AccountDaoManager.getUserWithMoreThan21Letters())
  private val addAccountToDatabaseRule = AddAccountToDatabaseRule()
  private val addPrivateKeyToDatabaseRule = AddPrivateKeyToDatabaseRule()
  private val remainingKey = addPrivateKeyToDatabaseRule.pgpKeyRingDetails
  private val deletedKey = PrivateKeysManager.getPgpKeyDetailsFromAssets(
    "pgp/default@flowcrypt.test_secondKey_prv_strong.asc"
  )

  //the last added account is active
  @get:Rule
  var ruleChain: TestRule = RuleChain
    .outerRule(ClearAppSettingsRule())
    .around(otherAccountRule)
    .around(addAccountToDatabaseRule)
    .around(addPrivateKeyToDatabaseRule)

  @Before
  fun addDeletedKeyAndPublicKeys() = runBlocking {
    saveDeletedKeyFor(addAccountToDatabaseRule)
    roomDatabase.recipientDao().insertSuspend(RecipientEntity(email = RECIPIENT))
    roomDatabase.pubKeyDao().insertSuspend(remainingKey.toPublicKeyEntity(RECIPIENT))
    roomDatabase.pubKeyDao().insertSuspend(deletedKey.toPublicKeyEntity(RECIPIENT))
    Unit
  }

  @Test
  fun testDeletePublicKeysTogetherWithPrivateKey() = runBlocking {
    deleteKey()

    assertEquals(setOf(remainingKey.fingerprint), getFingerprintsOfPublicKeys())
  }

  @Test
  fun testKeepPublicKeysWhenOtherAccountHasSamePrivateKey() = runBlocking {
    saveDeletedKeyFor(otherAccountRule)

    deleteKey()

    assertEquals(
      setOf(remainingKey.fingerprint, deletedKey.fingerprint),
      getFingerprintsOfPublicKeys()
    )
  }

  private fun saveDeletedKeyFor(accountRule: AddAccountToDatabaseRule) {
    PrivateKeysManager.saveKeyToDatabase(
      accountEntity = accountRule.account,
      pgpKeyRingDetails = deletedKey,
      passphrase = TestConstants.DEFAULT_STRONG_PASSWORD
    )
  }

  private suspend fun deleteKey() {
    val account = addAccountToDatabaseRule.account
    val result = withContext(Dispatchers.Main) {
      val viewModel = PrivateKeysViewModel(application)
      viewModel.deleteKeys(account, listOf(deletedKey))
      withTimeout(TIMEOUT) {
        viewModel.deleteKeysLiveData.asFlow().first { it.status != Result.Status.LOADING }
      }
    }
    assertEquals(result.exception?.message, Result.Status.SUCCESS, result.status)
    assertEquals(
      listOf(remainingKey.fingerprint),
      roomDatabase.keysDao().getAllKeysByAccountSuspend(account.email).map { it.fingerprint }
    )
  }

  private suspend fun getFingerprintsOfPublicKeys(): Set<String> =
    roomDatabase.pubKeyDao().getPublicKeysByRecipient(RECIPIENT).map { it.fingerprint }.toSet()

  companion object {
    private const val RECIPIENT = "default@flowcrypt.test"
    private val TIMEOUT = TimeUnit.SECONDS.toMillis(20)
  }
}
