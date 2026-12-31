/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.jetpack.viewmodel

import android.app.Application
import androidx.annotation.MainThread
import androidx.lifecycle.viewModelScope
import com.flowcrypt.email.database.entity.RemovedInvalidKeyEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * It provides invalid private keys that the app removed, until the user confirms the warning about
 * them.
 */
class RemovedInvalidKeysViewModel(application: Application) : RoomBasicViewModel(application) {
  val removedKeysFlow: Flow<List<RemovedInvalidKeyEntity>> =
    roomDatabase.removedInvalidKeyDao().getAllFlow()

  //the database is updated asynchronously, so removedKeysFlow can still have confirmed keys
  private val confirmedIds = mutableSetOf<Long>()

  @MainThread
  fun filterUnconfirmed(keys: List<RemovedInvalidKeyEntity>): List<RemovedInvalidKeyEntity> =
    keys.filter { it.id !in confirmedIds }

  @MainThread
  fun confirm(ids: Collection<Long>) {
    confirmedIds.addAll(ids)
    viewModelScope.launch {
      roomDatabase.removedInvalidKeyDao().deleteByIds(ids)
    }
  }
}
