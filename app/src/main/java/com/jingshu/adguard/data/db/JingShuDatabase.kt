package com.jingshu.adguard.data.db

import android.content.Context
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.jingshu.adguard.data.model.StatRecord

@Database(entities = [StatRecord::class], version = 4, exportSchema = false)
abstract class JingShuDatabase : RoomDatabase() {
    abstract fun statDao(): StatDao

    companion object {
        private fun migration(from: Int, to: Int, vararg sql: String) = object : Migration(from, to) {
            override fun migrate(db: SupportSQLiteDatabase) = sql.forEach(db::execSQL)
        }

        internal val MIGRATION_1_2 = migration(1, 2, "CREATE INDEX IF NOT EXISTS index_stats_timestamp ON stats (timestamp)")
        internal val MIGRATION_2_3 = migration(
            2, 3,
            "DELETE FROM rules WHERE ruleType = 'DOWNLOAD_BLOCK'",
            "DELETE FROM stats WHERE type IN ('DOWNLOAD_BLOCKED', 'DOWNLOAD_ALLOWED')"
        )
        internal val MIGRATION_3_4 = migration(3, 4, "DROP TABLE IF EXISTS rules")
        @Volatile private var INSTANCE: JingShuDatabase? = null

        fun getInstance(context: Context): JingShuDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(context.applicationContext, JingShuDatabase::class.java, "jingshu.db")
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .fallbackToDestructiveMigrationOnDowngrade().build().also { INSTANCE = it }
            }
    }
}
