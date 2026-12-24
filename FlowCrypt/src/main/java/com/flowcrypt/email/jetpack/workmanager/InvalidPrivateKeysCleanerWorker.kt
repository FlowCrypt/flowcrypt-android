/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.jetpack.workmanager

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.flowcrypt.email.BuildConfig
import com.flowcrypt.email.security.InvalidPrivateKeysCleaner
import com.flowcrypt.email.util.DraftsQuarantine

/**
 * It runs [InvalidPrivateKeysCleaner] when the app starts.
 */
class InvalidPrivateKeysCleanerWorker(context: Context, params: WorkerParameters) :
  BaseWorker(context, params) {

  override suspend fun doWork(): Result {
    InvalidPrivateKeysCleaner.clean(applicationContext)
    DraftsQuarantine.processIsolatedDrafts(applicationContext)
    return Result.success()
  }

  companion object {
    private const val GROUP_UNIQUE_TAG =
      BuildConfig.APPLICATION_ID + ".CLEAN_INVALID_PRIVATE_KEYS"

    fun enqueue(context: Context) {
      WorkManager
        .getInstance(context.applicationContext)
        .enqueueUniqueWork(
          GROUP_UNIQUE_TAG,
          ExistingWorkPolicy.KEEP,
          OneTimeWorkRequestBuilder<InvalidPrivateKeysCleanerWorker>()
            .addTag(GROUP_UNIQUE_TAG)
            .build()
        )
    }
  }
}
