/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.core.content.contentValuesOf
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import androidx.test.platform.app.InstrumentationRegistry
import com.flowcrypt.email.api.email.JavaEmailConstants
import com.flowcrypt.email.util.CacheManager
import com.flowcrypt.email.util.FileAndDirectoryUtils
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException


/**
 * @author Denys Bondarenko
 */
@SmallTest
@RunWith(AndroidJUnit4::class)
class MigrationTest {
  // Array of all migrations which we are going to test
  private val arrayOfMigrations = arrayOf(
    FlowCryptRoomDatabase.MIGRATION_19_20,
    FlowCryptRoomDatabase.MIGRATION_20_21,
    FlowCryptRoomDatabase.MIGRATION_21_22,
    FlowCryptRoomDatabase.MIGRATION_22_23,
    FlowCryptRoomDatabase.MIGRATION_23_24,
    FlowCryptRoomDatabase.MIGRATION_24_25,
    FlowCryptRoomDatabase.MIGRATION_25_26,
    FlowCryptRoomDatabase.MIGRATION_26_27,
    FlowCryptRoomDatabase.MIGRATION_27_28,
    FlowCryptRoomDatabase.MIGRATION_28_29,
    FlowCryptRoomDatabase.MIGRATION_29_30,
    FlowCryptRoomDatabase.MIGRATION_30_31,
    FlowCryptRoomDatabase.MIGRATION_31_32,
    FlowCryptRoomDatabase.MIGRATION_32_33,
    FlowCryptRoomDatabase.MIGRATION_33_34,
    FlowCryptRoomDatabase.MIGRATION_34_35,
    FlowCryptRoomDatabase.MIGRATION_35_36,
    FlowCryptRoomDatabase.MIGRATION_36_37,
    FlowCryptRoomDatabase.MIGRATION_37_38,
    FlowCryptRoomDatabase.MIGRATION_38_39,
    FlowCryptRoomDatabase.MIGRATION_39_40,
    FlowCryptRoomDatabase.MIGRATION_40_41,
    FlowCryptRoomDatabase.MIGRATION_41_42,
    FlowCryptRoomDatabase.Migration42to43(InstrumentationRegistry.getInstrumentation().targetContext),
    FlowCryptRoomDatabase.MIGRATION_43_44,
    FlowCryptRoomDatabase.MIGRATION_44_45,
    FlowCryptRoomDatabase.MIGRATION_45_46,
    FlowCryptRoomDatabase.Migration46to47(InstrumentationRegistry.getInstrumentation().targetContext),
  )

  private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

  @get:Rule
  val migrationTestHelper: MigrationTestHelper = MigrationTestHelper(
    InstrumentationRegistry.getInstrumentation(),
    FlowCryptRoomDatabase::class.java
  )

  @Before
  @After
  fun deleteDrafts() {
    FileAndDirectoryUtils.cleanDir(CacheManager.getDraftDirectory(context))
    FileAndDirectoryUtils.cleanDir(File(context.cacheDir, "drafts_quarantine"))
  }

  @Test
  @Throws(IOException::class)
  fun testAllMigrations() {
    // Create earliest version of the database.
    migrationTestHelper.createDatabase(FlowCryptRoomDatabase.DB_NAME, INIT_DATABASE_VERSION).apply {
      close()
    }

    // Open latest version of the DB. Room will validate the schema once all migrations execute.
    Room.databaseBuilder(
      InstrumentationRegistry.getInstrumentation().targetContext,
      FlowCryptRoomDatabase::class.java, FlowCryptRoomDatabase.DB_NAME
    ).addMigrations(*arrayOfMigrations).build().apply {
      openHelper.writableDatabase
      close()
    }
  }

  @Test
  fun testDeletePublicKeysOfDeletedPrivateKeys() {
    createDatabaseWithPublicKeys(
      ACCOUNT to EXISTING_KEY,
      ACCOUNT to DELETED_KEY,
      CONTACT to DELETED_KEY,
      CONTACT to KEY_OF_CONTACT
    )

    migrateToVersion47().use {
      assertEquals(listOf(ACCOUNT to EXISTING_KEY, CONTACT to KEY_OF_CONTACT), getPublicKeys(it))
    }
  }

  @Test
  fun testDeletePublicKeysOfDeletedPrivateKeysLinkedOnlyToAlias() {
    createDatabaseWithPublicKeys(
      ACCOUNT to EXISTING_KEY,
      ALIAS.uppercase() to DELETED_KEY,
      CONTACT to KEY_OF_CONTACT
    )

    migrateToVersion47().use {
      assertEquals(listOf(ACCOUNT to EXISTING_KEY, CONTACT to KEY_OF_CONTACT), getPublicKeys(it))
      assertEquals(EXPECTED_STATES_OF_BLOCKED_MESSAGES, getMessageStates(it))
    }
  }

  /**
   * The worker can't find a private key that was deleted before the update, so the migration has to
   * block messages that could be encrypted for it.
   */
  @Test
  fun testBlockMessagesAndDraftsEncryptedForDeletedPrivateKeys() {
    val preparedDraft = addPreparedDraft()
    createDatabaseWithPublicKeys(ACCOUNT to EXISTING_KEY, ACCOUNT to DELETED_KEY)

    migrateToVersion47().use {
      assertEquals(EXPECTED_STATES_OF_BLOCKED_MESSAGES, getMessageStates(it))
    }
    assertFalse(preparedDraft.exists())
  }

  @Test
  fun testKeepMessagesAndDraftsWithoutDeletedPrivateKeys() {
    val preparedDraft = addPreparedDraft()
    createDatabaseWithPublicKeys(ACCOUNT to EXISTING_KEY, CONTACT to KEY_OF_CONTACT)

    migrateToVersion47().use {
      assertEquals(MESSAGES.map { message -> message.state }, getMessageStates(it))
    }
    assertTrue(preparedDraft.exists())
  }

  private fun createDatabaseWithPublicKeys(vararg publicKeys: Pair<String, String>) {
    migrationTestHelper.createDatabase(FlowCryptRoomDatabase.DB_NAME, 46).use { database ->
      database.insert(
        "accounts", SQLiteDatabase.CONFLICT_FAIL, contentValuesOf(
          "email" to ACCOUNT,
          "account_type" to ACCOUNT_TYPE,
          "username" to "",
          "password" to "",
          "imap_server" to "",
          "smtp_server" to "",
          "service_pgp_passphrase" to "",
          "service_pgp_private_key" to ByteArray(0)
        )
      )
      database.insert(
        "accounts_aliases", SQLiteDatabase.CONFLICT_FAIL, contentValuesOf(
          "email" to ACCOUNT,
          "account_type" to ACCOUNT_TYPE,
          "send_as_email" to ALIAS
        )
      )
      database.insert(
        "keys", SQLiteDatabase.CONFLICT_FAIL, contentValuesOf(
          "fingerprint" to EXISTING_KEY,
          "account" to ACCOUNT,
          "account_type" to ACCOUNT_TYPE,
          "source" to "backup",
          "private_key" to ByteArray(0)
        )
      )
      publicKeys.map { it.first }.distinct().forEach {
        database.insert(
          "recipients", SQLiteDatabase.CONFLICT_FAIL, contentValuesOf("email" to it)
        )
      }
      for ((recipient, fingerprint) in publicKeys) {
        database.insert(
          "public_keys", SQLiteDatabase.CONFLICT_FAIL, contentValuesOf(
            "recipient" to recipient,
            "fingerprint" to fingerprint,
            "public_key" to ByteArray(0)
          )
        )
      }
      MESSAGES.forEachIndexed { index, message ->
        database.insert(
          "messages", SQLiteDatabase.CONFLICT_FAIL, contentValuesOf(
            "account" to ACCOUNT,
            "account_type" to ACCOUNT_TYPE,
            "folder" to message.folder,
            "uid" to index,
            "state" to message.state.value,
            "is_encrypted" to message.isEncrypted
          )
        )
      }
    }
  }

  private fun migrateToVersion47() = migrationTestHelper.runMigrationsAndValidate(
    FlowCryptRoomDatabase.DB_NAME, 47, true, FlowCryptRoomDatabase.Migration46to47(context)
  )

  private fun getPublicKeys(database: SupportSQLiteDatabase): List<Pair<String, String>> =
    database.query("SELECT recipient, fingerprint FROM public_keys ORDER BY _id").use {
      generateSequence { if (it.moveToNext()) it.getString(0) to it.getString(1) else null }
        .toList()
    }

  private fun getMessageStates(database: SupportSQLiteDatabase): List<MessageState> =
    database.query("SELECT state FROM messages ORDER BY _id").use {
      generateSequence { if (it.moveToNext()) MessageState.generate(it.getInt(0)) else null }
        .toList()
    }

  private fun addPreparedDraft(): File {
    val directory = FileAndDirectoryUtils.getDir("1", CacheManager.getDraftDirectory(context))
    return File(directory, "1").apply { writeText("draft") }
  }

  private data class TestMessage(
    val folder: String,
    val state: MessageState,
    val isEncrypted: Boolean?
  )

  companion object {
    private const val ACCOUNT = "default@flowcrypt.test"
    private const val ACCOUNT_TYPE = "flowcrypt.test"
    private const val ALIAS = "alias@flowcrypt.test"
    private const val CONTACT = "contact@flowcrypt.test"
    private const val EXISTING_KEY = "EXISTING_KEY"
    private const val DELETED_KEY = "DELETED_KEY"
    private const val KEY_OF_CONTACT = "KEY_OF_CONTACT"
    private const val OUTBOX = JavaEmailConstants.FOLDER_OUTBOX

    private val MESSAGES = listOf(
      TestMessage(OUTBOX, MessageState.QUEUED, isEncrypted = true),
      TestMessage(OUTBOX, MessageState.ERROR_SENDING_FAILED, isEncrypted = null),
      TestMessage(OUTBOX, MessageState.QUEUED, isEncrypted = false),
      TestMessage(OUTBOX, MessageState.SENT, isEncrypted = true),
      TestMessage(OUTBOX, MessageState.SENT_WITHOUT_LOCAL_COPY, isEncrypted = true),
      TestMessage(OUTBOX, MessageState.QUEUED_MAKE_COPY_IN_SENT_FOLDER, isEncrypted = true),
      TestMessage(OUTBOX, MessageState.ERROR_COPY_NOT_SAVED_IN_SENT_FOLDER, isEncrypted = true),
      TestMessage(JavaEmailConstants.FOLDER_INBOX, MessageState.NONE, isEncrypted = true)
    )
    private val EXPECTED_STATES_OF_BLOCKED_MESSAGES =
      List(2) { MessageState.ERROR_ENCRYPTED_FOR_INVALID_KEY } + MESSAGES.drop(2).map { it.state }

    const val INIT_DATABASE_VERSION = 19
  }
}
