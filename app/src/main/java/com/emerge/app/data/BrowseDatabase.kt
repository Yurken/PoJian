package com.emerge.app.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(entities = [BrowseEvent::class, AudioSession::class, AudioTranscript::class, ObservedWork::class, BrowseSample::class, BrowseSemantic::class, MonitorTask::class, MonitorTaskInput::class, WorkThumbnail::class, WorkOriginal::class, DailyTopicRollupEntity::class, RollupContribution::class, RollupFact::class, RollupDirty::class, RollupMetadata::class], version = 11, exportSchema = true)
abstract class BrowseDatabase : RoomDatabase() {
    companion object {
        val MIGRATION_10_11 = object : androidx.room.migration.Migration(10, 11) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                // Legacy rows stay UNKNOWN: the surface that produced them was never observed.
                db.execSQL("ALTER TABLE browse_events ADD COLUMN entrySource TEXT NOT NULL DEFAULT 'UNKNOWN'")
            }
        }
        val MIGRATION_9_10 = object : androidx.room.migration.Migration(9, 10) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                DailyTopicRollupSchema.create(db)
            }
        }
        val MIGRATION_8_9 = object : androidx.room.migration.Migration(8, 9) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE work_originals (workKey TEXT NOT NULL PRIMARY KEY,
                    url TEXT NOT NULL, source TEXT NOT NULL, savedAt INTEGER NOT NULL,
                    FOREIGN KEY(workKey) REFERENCES observed_works(workKey) ON UPDATE NO ACTION ON DELETE CASCADE)""")
            }
        }
        val MIGRATION_7_8 = object : androidx.room.migration.Migration(7, 8) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE observed_works ADD COLUMN identityEvidence TEXT NOT NULL DEFAULT 'legacy'")
                db.execSQL("ALTER TABLE observed_works ADD COLUMN nativeId TEXT NOT NULL DEFAULT ''")
                db.execSQL("""CREATE TABLE work_thumbnails (workKey TEXT NOT NULL PRIMARY KEY, packageName TEXT NOT NULL,
                    fileName TEXT NOT NULL, capturedAt INTEGER NOT NULL, kind TEXT NOT NULL, width INTEGER NOT NULL,
                    height INTEGER NOT NULL, byteCount INTEGER NOT NULL,
                    FOREIGN KEY(workKey) REFERENCES observed_works(workKey) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("CREATE UNIQUE INDEX index_work_thumbnails_fileName ON work_thumbnails(fileName)")
            }
        }
        val MIGRATION_6_7 = object : androidx.room.migration.Migration(6, 7) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE browse_events ADD COLUMN parentEventId INTEGER REFERENCES browse_events(id) ON DELETE CASCADE DEFAULT NULL")
                db.execSQL("CREATE INDEX index_browse_events_parentEventId ON browse_events(parentEventId)")
                MonitorTaskSchema.installTriggers(db)
            }
        }
        val MIGRATION_5_6 = object : androidx.room.migration.Migration(5, 6) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE browse_events ADD COLUMN visibilityIntervals TEXT DEFAULT NULL")
                MonitorTaskSchema.create(db)
            }
        }
        val MIGRATION_4_5 = object : androidx.room.migration.Migration(4, 5) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS browse_semantics (
                    eventId INTEGER NOT NULL PRIMARY KEY, inputText TEXT NOT NULL,
                    analyzedAt INTEGER NOT NULL, claimsJson TEXT NOT NULL, inputKind TEXT NOT NULL,
                    FOREIGN KEY(eventId) REFERENCES browse_events(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
            }
        }
        val MIGRATION_3_4 = object : androidx.room.migration.Migration(3, 4) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE browse_events ADD COLUMN workKey TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE browse_events ADD COLUMN identityMethod TEXT NOT NULL DEFAULT 'unknown'")
                db.execSQL("CREATE TABLE IF NOT EXISTS observed_works (workKey TEXT NOT NULL PRIMARY KEY, packageName TEXT NOT NULL, title TEXT NOT NULL, author TEXT NOT NULL, identityMethod TEXT NOT NULL, firstSeenAt INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS browse_samples (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, visitId INTEGER NOT NULL, capturedAt INTEGER NOT NULL, eventType INTEGER NOT NULL, visibleText TEXT NOT NULL, FOREIGN KEY(visitId) REFERENCES browse_events(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_browse_samples_visitId ON browse_samples(visitId)")
                // Keep legacy identity unknown rather than inventing post IDs or duration.
            }
        }
        val MIGRATION_1_2 = object : androidx.room.migration.Migration(1, 2) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE browse_events ADD COLUMN endTimestamp INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE browse_events ADD COLUMN durationMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE browse_events ADD COLUMN sampleCount INTEGER NOT NULL DEFAULT 0")
            }
        }
        val MIGRATION_2_3 = object : androidx.room.migration.Migration(2, 3) {
            override fun migrate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS audio_sessions (
                    id TEXT NOT NULL PRIMARY KEY, packageName TEXT NOT NULL, source TEXT NOT NULL,
                    title TEXT NOT NULL, startedAt INTEGER NOT NULL, status TEXT NOT NULL DEFAULT 'created',
                    generation INTEGER NOT NULL DEFAULT 0, durationMillis INTEGER NOT NULL DEFAULT 0,
                    errorMessage TEXT DEFAULT NULL, analysisJson TEXT DEFAULT NULL, contentVersion INTEGER NOT NULL DEFAULT 0,
                    modelId TEXT NOT NULL DEFAULT 'zipformer-zh-14M-2023-02-23/int8')""")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_audio_sessions_packageName ON audio_sessions(packageName)")
                // Rebuild to add the session FK while preserving every legacy record and id.
                db.execSQL("""CREATE TABLE browse_events_v3 (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, packageName TEXT NOT NULL,
                    timestamp INTEGER NOT NULL, eventType INTEGER NOT NULL, visibleText TEXT NOT NULL,
                    endTimestamp INTEGER NOT NULL DEFAULT 0, durationMillis INTEGER NOT NULL DEFAULT 0,
                    sampleCount INTEGER NOT NULL DEFAULT 0, sourceType TEXT NOT NULL DEFAULT 'accessibility',
                    audioSessionId TEXT DEFAULT NULL, mediaStartMillis INTEGER NOT NULL DEFAULT 0,
                    mediaEndMillis INTEGER NOT NULL DEFAULT 0,
                    FOREIGN KEY(audioSessionId) REFERENCES audio_sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("""INSERT INTO browse_events_v3
                    (id, packageName, timestamp, eventType, visibleText, endTimestamp, durationMillis, sampleCount)
                    SELECT id, packageName, timestamp, eventType, visibleText, endTimestamp, durationMillis, sampleCount FROM browse_events""")
                db.execSQL("DROP TABLE browse_events")
                db.execSQL("ALTER TABLE browse_events_v3 RENAME TO browse_events")
                db.execSQL("CREATE INDEX index_browse_events_audioSessionId ON browse_events(audioSessionId)")
                db.execSQL("""CREATE TABLE IF NOT EXISTS audio_transcripts (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, sessionId TEXT NOT NULL,
                    browseEventId INTEGER NOT NULL, offsetStartMillis INTEGER NOT NULL,
                    offsetEndMillis INTEGER NOT NULL, originalText TEXT NOT NULL,
                    correctedText TEXT DEFAULT NULL, createdAt INTEGER NOT NULL,
                    FOREIGN KEY(sessionId) REFERENCES audio_sessions(id) ON UPDATE NO ACTION ON DELETE CASCADE,
                    FOREIGN KEY(browseEventId) REFERENCES browse_events(id) ON UPDATE NO ACTION ON DELETE CASCADE)""")
                db.execSQL("CREATE INDEX index_audio_transcripts_sessionId ON audio_transcripts(sessionId)")
                db.execSQL("CREATE UNIQUE INDEX index_audio_transcripts_browseEventId ON audio_transcripts(browseEventId)")
                db.execSQL("CREATE UNIQUE INDEX index_audio_transcripts_sessionId_offsetStartMillis_offsetEndMillis ON audio_transcripts(sessionId, offsetStartMillis, offsetEndMillis)")
            }
        }
    }
    abstract fun dailyTopicRollupDao(): DailyTopicRollupDao
    abstract fun browseEventDao(): BrowseEventDao
    abstract fun workThumbnailDao(): WorkThumbnailDao
    abstract fun workOriginalDao(): WorkOriginalDao
    abstract fun audioDao(): AudioDao
    abstract fun monitorTaskDao(): MonitorTaskDao
}
