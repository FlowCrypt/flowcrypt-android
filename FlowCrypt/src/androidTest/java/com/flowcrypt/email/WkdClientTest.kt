/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.flowcrypt.email.api.retrofit.ApiHelper
import com.flowcrypt.email.api.retrofit.response.base.ApiError
import com.flowcrypt.email.api.wkd.WkdClient
import com.flowcrypt.email.extensions.org.bouncycastle.openpgp.armor
import com.flowcrypt.email.rules.ClearAppSettingsRule
import com.flowcrypt.email.rules.FlowCryptMockWebServerRule
import com.flowcrypt.email.rules.GrantPermissionRuleChooser
import com.flowcrypt.email.rules.RetryRule
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
import org.apache.commons.codec.binary.ZBase32
import org.apache.commons.codec.digest.DigestUtils
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.pgpainless.PGPainless
import java.io.IOException
import java.net.HttpURLConnection

@SmallTest
@RunWith(AndroidJUnit4::class)
class WkdClientTest {
  private val context: Context = ApplicationProvider.getApplicationContext()

  private val mockWebServerRule = FlowCryptMockWebServerRule(
    TestConstants.MOCK_WEB_SERVER_PORT,
    object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        val gson = ApiHelper.getInstance(ApplicationProvider.getApplicationContext()).gson

        when (request.path) {
          "/.well-known/openpgpkey/policy" -> {
            return MockResponse().setResponseCode(HttpURLConnection.HTTP_OK)
          }

          genLookupUrlPath(EXISTING_EMAIL) -> {
            return MockResponse().setResponseCode(HttpURLConnection.HTTP_OK)
              .setBody(EXISTING_EMAIL_RESPONSE_BODY)
          }

          genLookupUrlPath(OVERSIZED_RESPONSE_EMAIL) -> {
            return MockResponse().setResponseCode(HttpURLConnection.HTTP_OK)
              .setBody(OVERSIZED_RESPONSE_BODY)
          }

          genLookupUrlPath(NOT_EXISTING_EMAIL) -> {
            return MockResponse().setResponseCode(HttpURLConnection.HTTP_NOT_FOUND)
              .setBody(
                gson.toJson(
                  ApiError(
                    code = HttpURLConnection.HTTP_NOT_FOUND,
                    message = "Public key not found"
                  )
                )
              )
          }
        }

        return MockResponse().setResponseCode(HttpURLConnection.HTTP_NOT_FOUND)
      }
    })

  @get:Rule
  var ruleChain: TestRule = RuleChain
    .outerRule(RetryRule.DEFAULT)
    .around(ClearAppSettingsRule())
    .around(GrantPermissionRuleChooser.grant(android.Manifest.permission.POST_NOTIFICATIONS))
    .around(mockWebServerRule)

  /**
   * [WkdClient] uses a read timeout of a few seconds and returns `null` when it expires.
   * Generating a key while handling a request can take longer on a slow CI emulator,
   * so the responses are prepared before the test sends any request.
   */
  @Before
  fun prepareResponses() {
    EXISTING_EMAIL_RESPONSE_BODY
    OVERSIZED_RESPONSE_BODY
  }

  @Test
  fun existingEmailFlowCryptDomainTest() = runBlocking {
    val keys = WkdClient.lookupEmail(context, EXISTING_EMAIL)
    assertTrue("There are no keys in the key collection", requireNotNull(keys).keyRings.hasNext())
  }

  @Test
  fun nonExistingEmailFlowCryptDomainTest() = runBlocking {
    val keys = WkdClient.lookupEmail(context, NOT_EXISTING_EMAIL)
    assertNull("Key found for non-existing email", keys)
  }

  @Test
  fun nonExistingEmailForKnownDomainTest() = runBlocking {
    val keys = WkdClient.lookupEmail(context, "doesnotexist@localhost")
    assertNull("Key found for non-existing email", keys)
  }

  @Test
  fun nonExistingDomainTest() = runBlocking {
    val keys = WkdClient.lookupEmail(
      context,
      "doesnotexist@thisdomaindoesnotexist.example"
    )
    assertNull("Key found for non-existing domain", keys)
  }

  @Test
  fun oversizedResponseTest() {
    val exception = assertThrows(IOException::class.java) {
      runBlocking { WkdClient.lookupEmail(context, OVERSIZED_RESPONSE_EMAIL) }
    }
    assertTrue(
      "Unexpected error: ${exception.message}",
      exception.message?.contains("exceeds the limit") == true
    )
  }

  companion object {

    const val EXISTING_EMAIL = "existing@flowcrypt.test"
    const val NOT_EXISTING_EMAIL = "not_existing@flowcrypt.test"
    const val OVERSIZED_RESPONSE_EMAIL = "oversized_response@flowcrypt.test"

    private val EXISTING_EMAIL_RESPONSE_BODY by lazy {
      PGPainless.getInstance().generateKey().simpleEcKeyRing(EXISTING_EMAIL).armor()
    }

    private val OVERSIZED_RESPONSE_BODY by lazy {
      val armoredKey = PGPainless.getInstance().generateKey()
        .simpleEcKeyRing(OVERSIZED_RESPONSE_EMAIL).toCertificate().toAsciiArmoredString()
      buildString {
        while (length <= WkdClient.MAX_RESPONSE_SIZE_IN_BYTES) append(armoredKey)
      }
    }

    private fun genLookupUrlPath(email: String): String {
      val user = email.substringBefore("@")
      val hu = ZBase32().encodeAsString(DigestUtils.sha1(user.toByteArray()))
      return "/.well-known/openpgpkey/hu/$hu?l=$user"
    }
  }
}

