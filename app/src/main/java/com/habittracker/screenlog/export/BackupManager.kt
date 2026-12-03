package com.habittracker.screenlog.export

import com.habittracker.screenlog.data.EventDatabaseHelper
import com.habittracker.screenlog.data.RawUsageEvent
import org.json.JSONArray
import org.json.JSONObject

object BackupManager {

    fun exportBackupJson(dbHelper: EventDatabaseHelper): Pair<String, Int> {
        val events = dbHelper.getAllEvents()
        val root = JSONObject()
        root.put("schemaVersion", 1)
        root.put("exportedAt", System.currentTimeMillis())
        root.put("count", events.size)

        val arr = JSONArray()
        for (e in events) {
            val obj = JSONObject()
            obj.put("t", e.timestamp)
            obj.put("e", e.eventType)
            obj.put("p", e.packageName)
            obj.put("a", e.appName)
            arr.put(obj)
        }
        root.put("events", arr)
        return root.toString() to events.size
    }

    fun restoreBackupJson(dbHelper: EventDatabaseHelper, jsonText: String): Int {
        val root = JSONObject(jsonText)
        val arr = root.getJSONArray("events")
        val events = ArrayList<RawUsageEvent>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            events.add(
                RawUsageEvent(
                    timestamp = obj.getLong("t"),
                    eventType = obj.getInt("e"),
                    packageName = obj.getString("p"),
                    appName = obj.optString("a", obj.getString("p"))
                )
            )
        }
        return dbHelper.insertEvents(events)
    }
}
