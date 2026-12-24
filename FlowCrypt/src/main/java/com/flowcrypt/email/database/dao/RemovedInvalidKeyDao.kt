/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */

package com.flowcrypt.email.database.dao

import androidx.room.Dao
import androidx.room.Query
import com.flowcrypt.email.database.entity.RemovedInvalidKeyEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface RemovedInvalidKeyDao : BaseDao<RemovedInvalidKeyEntity> {
  @Query("SELECT * FROM removed_invalid_keys ORDER BY _id")
  fun getAllFlow(): Flow<List<RemovedInvalidKeyEntity>>

  @Query("DELETE FROM removed_invalid_keys WHERE _id IN (:ids)")
  suspend fun deleteByIds(ids: Collection<Long>): Int
}
