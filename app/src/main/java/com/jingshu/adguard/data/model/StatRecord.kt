package com.jingshu.adguard.data.model

import androidx.room.*

@Entity(tableName = "stats", indices = [Index(value = ["timestamp"])])
data class StatRecord(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: StatType,
    val appPackage: String,
    val timestamp: Long = System.currentTimeMillis()
)

enum class StatType { AD_SKIPPED, AD_POPUP_CLOSED, AD_SKIP_TARGET_GONE, AD_POPUP_TARGET_GONE }
