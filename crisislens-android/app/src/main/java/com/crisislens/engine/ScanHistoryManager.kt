package com.crisislens.engine

import org.json.JSONArray
import org.json.JSONObject

data class ScanRecord(
    val timestamp: Long,
    val payload: String,
    val bytes: Int
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("timestamp", timestamp)
        put("payload", payload)
        put("bytes", bytes)
    }

    companion object {
        fun fromJson(obj: JSONObject): ScanRecord = ScanRecord(
            timestamp = obj.getLong("timestamp"),
            payload = obj.getString("payload"),
            bytes = obj.getInt("bytes")
        )
    }
}

object ScanHistoryManager {
    fun saveScan(settings: com.crisislens.AppSettings, record: ScanRecord) {
        val history = loadHistory(settings)
        val newHistory = listOf(record) + history.take(19) // keep last 20
        val jsonArray = JSONArray()
        newHistory.forEach { jsonArray.put(it.toJson()) }
        settings.scanHistoryJson = jsonArray.toString()
    }

    fun loadHistory(settings: com.crisislens.AppSettings): List<ScanRecord> {
        return try {
            val arr = JSONArray(settings.scanHistoryJson)
            (0 until arr.length()).map { i ->
                ScanRecord.fromJson(arr.getJSONObject(i))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun clearHistory(settings: com.crisislens.AppSettings) {
        settings.scanHistoryJson = "[]"
    }
}
