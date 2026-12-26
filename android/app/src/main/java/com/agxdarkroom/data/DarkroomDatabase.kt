package com.agxdarkroom.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(entities = [NegativeEntity::class], version = 10, exportSchema = false)
abstract class DarkroomDatabase : RoomDatabase() {
    abstract fun negativeDao(): NegativeDao

    companion object {
        const val SCHEMA_VERSION = 10

        val MIGRATION_2_3_STATEMENTS: List<String> = listOf(
            "ALTER TABLE negatives ADD COLUMN wbMode INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE negatives ADD COLUMN exposureEv REAL NOT NULL DEFAULT 0.0",
            "ALTER TABLE negatives ADD COLUMN halationStrength REAL NOT NULL DEFAULT 1.0",
            "ALTER TABLE negatives ADD COLUMN grainStrength REAL NOT NULL DEFAULT 1.0",
            "ALTER TABLE negatives ADD COLUMN tempShiftK REAL NOT NULL DEFAULT 0.0",
            "ALTER TABLE negatives ADD COLUMN tintShift REAL NOT NULL DEFAULT 0.0",
            "ALTER TABLE negatives ADD COLUMN enlargerC REAL NOT NULL DEFAULT 0.0",
            "ALTER TABLE negatives ADD COLUMN enlargerM REAL NOT NULL DEFAULT 0.0",
            "ALTER TABLE negatives ADD COLUMN enlargerY REAL NOT NULL DEFAULT 0.0",
            "ALTER TABLE negatives ADD COLUMN emulsionMode INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE negatives ADD COLUMN lensProfileId INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE negatives ADD COLUMN opticalStopF REAL NOT NULL DEFAULT 2.0",
            "ALTER TABLE negatives ADD COLUMN negativeThumbPath TEXT",
            "ALTER TABLE negatives ADD COLUMN positiveThumbPath TEXT",
            "UPDATE negatives SET positiveThumbPath = thumbnailPath WHERE thumbnailPath IS NOT NULL AND positiveThumbPath IS NULL"
        )

        val MIGRATION_3_4_STATEMENTS: List<String> = listOf(
            "ALTER TABLE negatives ADD COLUMN aspectRatioMode INTEGER NOT NULL DEFAULT 0"
        )

        val MIGRATION_4_5_STATEMENTS: List<String> = listOf(
            "ALTER TABLE negatives ADD COLUMN pushPullStops REAL NOT NULL DEFAULT 0.0",
            "ALTER TABLE negatives ADD COLUMN bleachBypass REAL NOT NULL DEFAULT 0.0"
        )

        val MIGRATION_5_6_STATEMENTS: List<String> = listOf(
            "ALTER TABLE negatives ADD COLUMN baseEquivMm REAL NOT NULL DEFAULT 0.0"
        )

        val MIGRATION_6_7_STATEMENTS: List<String> = listOf(
            "ALTER TABLE negatives ADD COLUMN blackPoint REAL NOT NULL DEFAULT 0.0"
        )

        val MIGRATION_7_8_STATEMENTS: List<String> = listOf(
            "ALTER TABLE negatives ADD COLUMN dateStampMode INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE negatives ADD COLUMN dateStampFormat INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE negatives ADD COLUMN dateStampCustomYear INTEGER NOT NULL DEFAULT 1998"
        )

        val MIGRATION_8_9_STATEMENTS: List<String> = listOf(
            "ALTER TABLE negatives ADD COLUMN deletedAtMs INTEGER DEFAULT NULL"
        )

        val MIGRATION_9_10_STATEMENTS: List<String> = listOf(
            "ALTER TABLE negatives ADD COLUMN rotateQuarterTurns INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE negatives ADD COLUMN flipHorizontal INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE negatives ADD COLUMN straightenDegrees REAL NOT NULL DEFAULT 0.0",
            "ALTER TABLE negatives ADD COLUMN cropLeft REAL NOT NULL DEFAULT 0.0",
            "ALTER TABLE negatives ADD COLUMN cropTop REAL NOT NULL DEFAULT 0.0",
            "ALTER TABLE negatives ADD COLUMN cropRight REAL NOT NULL DEFAULT 1.0",
            "ALTER TABLE negatives ADD COLUMN cropBottom REAL NOT NULL DEFAULT 1.0",
            "ALTER TABLE negatives ADD COLUMN vignetteStrength REAL NOT NULL DEFAULT 0.0"
        )

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in MIGRATION_2_3_STATEMENTS) {
                    db.execSQL(sql)
                }
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in MIGRATION_3_4_STATEMENTS) {
                    db.execSQL(sql)
                }
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in MIGRATION_4_5_STATEMENTS) {
                    db.execSQL(sql)
                }
            }
        }

        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in MIGRATION_5_6_STATEMENTS) {
                    db.execSQL(sql)
                }
            }
        }

        val MIGRATION_6_7: Migration = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in MIGRATION_6_7_STATEMENTS) {
                    db.execSQL(sql)
                }
            }
        }

        val MIGRATION_7_8: Migration = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in MIGRATION_7_8_STATEMENTS) {
                    db.execSQL(sql)
                }
            }
        }

        val MIGRATION_8_9: Migration = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in MIGRATION_8_9_STATEMENTS) {
                    db.execSQL(sql)
                }
            }
        }

        val MIGRATION_9_10: Migration = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (sql in MIGRATION_9_10_STATEMENTS) {
                    db.execSQL(sql)
                }
            }
        }

        val ALL_MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10
        )

        @Volatile
        private var instance: DarkroomDatabase? = null

        fun getInstance(context: Context): DarkroomDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DarkroomDatabase::class.java,
                    "agx_darkroom_vault.db"
                )
                    .addMigrations(*ALL_MIGRATIONS)
                    // Never destructively migrate v2+ user negatives; only legacy pre-release v1 allowed
                    .fallbackToDestructiveMigrationFrom(true, 1)
                    .build()
                    .also { instance = it }
            }
    }
}
