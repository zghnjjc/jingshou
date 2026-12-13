package com.jingshu.adguard.data.db

import androidx.room.*
import com.jingshu.adguard.data.model.StatRecord
import com.jingshu.adguard.data.model.StatType
import kotlinx.coroutines.flow.Flow

@Dao
interface StatDao {
    @Insert
    suspend fun insert(record: StatRecord)
    @Query("SELECT appPackage, COUNT(*) AS count FROM stats WHERE timestamp >= :since AND timestamp < :until AND type IN ('AD_SKIPPED', 'AD_POPUP_CLOSED') GROUP BY appPackage ORDER BY count DESC, appPackage ASC LIMIT 3")
    fun getTopBlockedApps(since: Long, until: Long): Flow<List<AppCount>>
    @Query("SELECT date(timestamp / 1000, 'unixepoch', 'localtime') AS day, COUNT(*) AS count FROM stats WHERE timestamp >= :since AND timestamp < :until AND type IN ('AD_SKIPPED', 'AD_POPUP_CLOSED') GROUP BY day ORDER BY day")
    fun getDailyBlockedCounts(since: Long, until: Long): Flow<List<DayCount>>
    @Query("SELECT type, COUNT(*) as count FROM stats WHERE timestamp >= :dayStart AND timestamp < :dayEnd GROUP BY type")
    fun getTodayCountByType(dayStart: Long, dayEnd: Long): Flow<List<TypeCount>>
    @Query("SELECT COUNT(*) FROM stats WHERE timestamp >= :dayStart AND timestamp < :dayEnd AND type IN ('AD_SKIPPED', 'AD_POPUP_CLOSED')")
    fun getTodayBlockedCount(dayStart: Long, dayEnd: Long): Flow<Int>
    @Query("SELECT type, COUNT(*) as count FROM stats WHERE timestamp >= :dayStart AND timestamp < :dayEnd GROUP BY type")
    suspend fun getTodayCountByTypeOnce(dayStart: Long, dayEnd: Long): List<TypeCount>
    @Query("DELETE FROM stats WHERE timestamp < :cutoff")
    suspend fun deleteOlderThan(cutoff: Long): Int
    @Query("DELETE FROM stats")
    suspend fun clearAll()
}

data class TypeCount(val type: StatType, val count: Int)
data class AppCount(val appPackage: String, val count: Int)
data class DayCount(val day: String, val count: Int)
