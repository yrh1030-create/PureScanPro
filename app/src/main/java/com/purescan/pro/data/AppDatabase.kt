package com.purescan.pro.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DocumentEntity::class, PageEntity::class, CategoryEntity::class, CloudSyncEntity::class],
    version = 3,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao
    abstract fun pageDao(): PageDao
    abstract fun categoryDao(): CategoryDao
    abstract fun cloudSyncDao(): CloudSyncDao

    companion object {
        /** 内置分类标签（“全部”是筛选项，不入库） */
        val BUILT_IN_CATEGORIES = listOf("会议纪要", "合同", "工程资料", "财务票据", "证件", "空白表格")

        /** v1 -> v2：新增云同步状态表 */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `cloud_sync` (" +
                        "`documentId` INTEGER NOT NULL, `provider` TEXT NOT NULL, `syncedVersion` INTEGER NOT NULL, " +
                        "`remoteRef` TEXT, `remoteName` TEXT, `lastError` TEXT, `updatedAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`documentId`, `provider`))"
                )
            }
        }

        /** v2 -> v3：记录左右两页来自同一张照片 */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `pages` ADD COLUMN `splitOf` INTEGER")
            }
        }

        fun build(context: Context, name: String = "purescan.db"): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        BUILT_IN_CATEGORIES.forEachIndexed { i, name ->
                            db.execSQL(
                                "INSERT OR IGNORE INTO categories(name, isBuiltIn, sortOrder) VALUES(?, 1, ?)",
                                arrayOf<Any>(name, i)
                            )
                        }
                    }
                })
                .build()
    }
}
