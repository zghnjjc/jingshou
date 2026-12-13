package com.jingshu.adguard.data.db

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jingshu.adguard.data.model.StatType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DatabaseMigrationTest {
    @Test fun versionOnePreservesAdvertisingData() = verifyUpgrade(1)

    @Test fun versionTwoPreservesAdvertisingData() = verifyUpgrade(2)

    @Test fun versionThreePreservesAdvertisingData() = verifyUpgrade(3)

    private fun verifyUpgrade(version: Int) = runBlocking<Unit> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-$version-test.db"
        val now = System.currentTimeMillis()
        context.deleteDatabase(name)
        try {
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(name)
                    .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL("CREATE TABLE rules (ruleId TEXT NOT NULL PRIMARY KEY, appPackage TEXT NOT NULL, ruleType TEXT NOT NULL, matchConditions TEXT NOT NULL, action TEXT NOT NULL, priority INTEGER NOT NULL, enabled INTEGER NOT NULL, version INTEGER NOT NULL, contributor TEXT)")
                            db.execSQL("CREATE TABLE stats (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, type TEXT NOT NULL, appPackage TEXT NOT NULL, timestamp INTEGER NOT NULL)")
                            if (version >= 2) {
                                db.execSQL("CREATE INDEX index_stats_timestamp ON stats (timestamp)")
                            }
                            for (type in listOf("SPLASH_AD", "POPUP_AD", "DOWNLOAD_BLOCK")) {
                                db.execSQL(
                                    "INSERT INTO rules VALUES (?, 'example.app', ?, '{}', '{}', 100, 1, 1, NULL)",
                                    arrayOf(type, type)
                                )
                            }
                            // 版本 2 升级到 3 时已删除下载类记录，v3 库里不可能再有它们。
                            val seededTypes = if (version <= 2) {
                                listOf("AD_SKIPPED", "AD_POPUP_CLOSED", "AD_SKIP_TARGET_GONE",
                                    "AD_POPUP_TARGET_GONE", "DOWNLOAD_BLOCKED", "DOWNLOAD_ALLOWED")
                            } else {
                                listOf("AD_SKIPPED", "AD_POPUP_CLOSED", "AD_SKIP_TARGET_GONE",
                                    "AD_POPUP_TARGET_GONE")
                            }
                            for (type in seededTypes) {
                                db.execSQL(
                                    "INSERT INTO stats (type, appPackage, timestamp) VALUES (?, 'example.app', ?)",
                                    arrayOf(type, now)
                                )
                            }
                        }

                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    }).build()
            ).use { it.writableDatabase }

            val db = Room.databaseBuilder(context, JingShuDatabase::class.java, name)
                .addMigrations(
                    JingShuDatabase.MIGRATION_1_2,
                    JingShuDatabase.MIGRATION_2_3,
                    JingShuDatabase.MIGRATION_3_4
                )
                .build()
            try {
                assertEquals(4, db.openHelper.writableDatabase.version)
                assertEquals(
                    StatType.entries.associateWith { 1 },
                    db.statDao().getTodayCountByTypeOnce(0, Long.MAX_VALUE).associate { it.type to it.count }
                )
                assertEquals(listOf(AppCount("example.app", 2)),
                    db.statDao().getTopBlockedApps(0, Long.MAX_VALUE).first())
                assertEquals(2, db.statDao().getDailyBlockedCounts(0, Long.MAX_VALUE).first().single().count)
                db.openHelper.writableDatabase
                    .query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'rules'")
                    .use { cursor -> assertEquals(0, cursor.count) }
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
