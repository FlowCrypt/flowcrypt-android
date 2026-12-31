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
import com.flowcrypt.email.database.entity.KeyEntity
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.util.PrivateKeysManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.pgpainless.util.Passphrase
import java.util.concurrent.TimeUnit

@MediumTest
@RunWith(AndroidJUnit4::class)
class CheckPrivateKeysViewModelTest {
  @get:Rule
  val clearAppSettingsRule = ClearAppSettingsRule()

  /**
   * An unprotected key doesn't need a pass phrase, so it must not look like an unlocked one.
   */
  @Test
  fun testPassphraseUnlocksOnlyProtectedKey() = runBlocking {
    val protectedKey = getKey("pgp/default@flowcrypt.test_fisrtKey_prv_strong.asc")
    val unprotectedKey = getKey("pgp/unprotected@flowcrypt.test_prv.asc")

    val results = withContext(Dispatchers.Main) {
      val viewModel =
        CheckPrivateKeysViewModel(ApplicationProvider.getApplicationContext<Application>(), false)
      viewModel.checkKeys(
        keys = listOf(unprotectedKey, protectedKey),
        passphrase = Passphrase.fromPassword(TestConstants.DEFAULT_STRONG_PASSWORD)
      )
      withTimeout(TIMEOUT) {
        viewModel.checkPrvKeysLiveData.asFlow().first { it.status != Result.Status.LOADING }
      }
    }.data.orEmpty()

    assertEquals(
      listOf(unprotectedKey.fingerprint, protectedKey.fingerprint),
      results.map { it.pgpKeyRingDetails.fingerprint }
    )
    assertEquals(
      listOf(protectedKey.fingerprint),
      results.filter { it.e == null }.map { it.pgpKeyRingDetails.fingerprint }
    )
  }

  private fun getKey(assetsPath: String) = PrivateKeysManager.getPgpKeyDetailsFromAssets(assetsPath)
    .copy(passphraseType = KeyEntity.PassphraseType.DATABASE)

  companion object {
    private val TIMEOUT = TimeUnit.SECONDS.toMillis(20)
  }
}
