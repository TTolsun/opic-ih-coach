package com.opicih.coach.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ScriptEntity::class, ScriptRevisionEntity::class, ImportSourceEntity::class, PracticeAttemptEntity::class,
        ErrorPatternEntity::class, ChunkEntity::class, MorningReviewEntity::class, DailyLogEntity::class, MockTestEntity::class,
        ExamEntity::class, StoryEntity::class, QuestionEntity::class,
        ExamRegistrationEntity::class, ExamStatusEventEntity::class, ExamTrainingSessionEntity::class, ExamDataUpdateEntity::class,
        WordLookupEntity::class, SentenceFrameEntity::class, ScriptSegmentEntity::class,
        GlossaryEntryEntity::class,
    ],
    version = 14,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): AppDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, "opic_ih_coach.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14)
                .build()

        /** v2: exam debrief columns. Keeps all existing learning data. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V1_TO_V2.forEach(db::execSQL)
            }
        }

        /** v3: multi-exam schedule tables. Adds only; every v2 row is kept. */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V2_TO_V3.forEach(db::execSQL)
            }
        }

        /** v4: script glossary lookups. Adds one table; every v3 row is kept. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V3_TO_V4.forEach(db::execSQL)
            }
        }

        /** v5: sentence frames. Adds one table; every v4 row is kept. */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V4_TO_V5.forEach(db::execSQL)
            }
        }

        /** v6: English-Korean script segments. Adds one table; every v5 row is kept. */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V5_TO_V6.forEach(db::execSQL)
            }
        }

        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V6_TO_V7.forEach(db::execSQL)
            }
        }

        val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V7_TO_V8.forEach(db::execSQL)
            }
        }

        val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V8_TO_V9.forEach(db::execSQL)
            }
        }

        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V13_TO_V14.forEach(db::execSQL)
            }
        }

        val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V12_TO_V13.forEach(db::execSQL)
            }
        }

        val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V11_TO_V12.forEach(db::execSQL)
            }
        }

        val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V10_TO_V11.forEach(db::execSQL)
            }
        }

        /** v10: AI-made glossary entries. Adds one table; every v9 row is kept. */
        val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                MigrationSql.V9_TO_V10.forEach(db::execSQL)
            }
        }
    }
}
