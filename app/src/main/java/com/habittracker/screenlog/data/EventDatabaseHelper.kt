package com.habittracker.screenlog.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class EventDatabaseHelper private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_EVENTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                timestamp INTEGER NOT NULL,
                event_type INTEGER NOT NULL,
                package_name TEXT NOT NULL,
                app_name TEXT NOT NULL,
                UNIQUE(timestamp, event_type, package_name)
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_events_timestamp ON $TABLE_EVENTS(timestamp)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Future schema migrations
    }

    fun insertEvents(events: List<RawUsageEvent>): Int {
        if (events.isEmpty()) return 0
        val db = writableDatabase
        var inserted = 0
        db.beginTransaction()
        try {
            val values = ContentValues()
            for (e in events) {
                values.clear()
                values.put("timestamp", e.timestamp)
                values.put("event_type", e.eventType)
                values.put("package_name", e.packageName)
                values.put("app_name", e.appName)
                val rowId = db.insertWithOnConflict(
                    TABLE_EVENTS,
                    null,
                    values,
                    SQLiteDatabase.CONFLICT_IGNORE
                )
                if (rowId != -1L) inserted++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return inserted
    }

    fun getLatestTimestamp(): Long {
        val db = readableDatabase
        db.rawQuery("SELECT MAX(timestamp) FROM $TABLE_EVENTS", null).use { cursor ->
            return if (cursor.moveToFirst() && !cursor.isNull(0)) {
                cursor.getLong(0)
            } else {
                0L
            }
        }
    }

    fun getEarliestTimestamp(): Long {
        val db = readableDatabase
        db.rawQuery("SELECT MIN(timestamp) FROM $TABLE_EVENTS", null).use { cursor ->
            return if (cursor.moveToFirst() && !cursor.isNull(0)) {
                cursor.getLong(0)
            } else {
                0L
            }
        }
    }

    fun getTotalEventCount(): Int {
        val db = readableDatabase
        db.rawQuery("SELECT COUNT(*) FROM $TABLE_EVENTS", null).use { cursor ->
            return if (cursor.moveToFirst()) cursor.getInt(0) else 0
        }
    }

    fun getAllEvents(): List<RawUsageEvent> {
        val db = readableDatabase
        val result = mutableListOf<RawUsageEvent>()
        db.rawQuery(
            "SELECT timestamp, event_type, package_name, app_name FROM $TABLE_EVENTS ORDER BY timestamp ASC, id ASC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    RawUsageEvent(
                        timestamp = cursor.getLong(0),
                        eventType = cursor.getInt(1),
                        packageName = cursor.getString(2),
                        appName = cursor.getString(3)
                    )
                )
            }
        }
        return result
    }

    fun getEventsBetween(startMs: Long, endMs: Long): List<RawUsageEvent> {
        val db = readableDatabase
        val result = mutableListOf<RawUsageEvent>()
        db.rawQuery(
            """
            SELECT timestamp, event_type, package_name, app_name
            FROM $TABLE_EVENTS
            WHERE timestamp >= ? AND timestamp <= ?
            ORDER BY timestamp ASC, id ASC
            """.trimIndent(),
            arrayOf(startMs.toString(), endMs.toString())
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    RawUsageEvent(
                        timestamp = cursor.getLong(0),
                        eventType = cursor.getInt(1),
                        packageName = cursor.getString(2),
                        appName = cursor.getString(3)
                    )
                )
            }
        }
        return result
    }

    fun getAllRecordedDates(): List<LocalDate> {
        val earliest = getEarliestTimestamp()
        val latest = getLatestTimestamp()
        if (earliest == 0L || latest == 0L) return emptyList()

        val zone = ZoneId.systemDefault()
        var current = Instant.ofEpochMilli(earliest).atZone(zone).toLocalDate()
        val end = Instant.ofEpochMilli(latest).atZone(zone).toLocalDate()
        val dates = mutableListOf<LocalDate>()
        while (!current.isAfter(end)) {
            dates.add(current)
            current = current.plusDays(1)
        }
        return dates
    }

    companion object {
        private const val DB_NAME = "screen_habit_log.db"
        private const val DB_VERSION = 1
        private const val TABLE_EVENTS = "usage_events"

        @Volatile
        private var instance: EventDatabaseHelper? = null

        fun getInstance(context: Context): EventDatabaseHelper {
            return instance ?: synchronized(this) {
                instance ?: EventDatabaseHelper(context).also { instance = it }
            }
        }
    }
}
