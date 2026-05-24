package com.crisislens.engine

import org.json.JSONException
import org.json.JSONObject

object Enforcer {
    private val REQUIRED_TYPES = setOf("flood", "fire", "injury", "blockage", "structural", "hazmat")
    private val REQUIRED_SEVS = setOf("low", "med", "high", "crit")
    private val REQUIRED_CONFS = setOf("low", "med", "high")

    fun enforce200Bytes(rawInput: String, lat: Double?, lng: Double?): String {
        var cleanInput = rawInput.trim()
        if (cleanInput.startsWith("```json")) {
            cleanInput = cleanInput.removePrefix("```json").trim()
        } else if (cleanInput.startsWith("```")) {
            cleanInput = cleanInput.removePrefix("```").trim()
        }
        if (cleanInput.endsWith("```")) {
            cleanInput = cleanInput.removeSuffix("```").trim()
        }

        val jsonObject = try {
            JSONObject(cleanInput)
        } catch (e: JSONException) {
            // If it completely fails to parse, return a generic safe payload with GPS
            val loc = if (lat != null && lng != null) "%.4f,%.4f".format(lat, lng) else "GPS unavailable"
            return """{"loc":"$loc","type":"blockage","sev":"med","inj":0,"desc":"Parse failed","act":"Verify manually","conf":"low"}"""
        }

        // Normalize enums
        val type = jsonObject.optString("type", "")
        if (type !in REQUIRED_TYPES) jsonObject.put("type", "blockage")

        val sev = jsonObject.optString("sev", "")
        if (sev !in REQUIRED_SEVS) jsonObject.put("sev", "med")

        val conf = jsonObject.optString("conf", "")
        if (conf !in REQUIRED_CONFS) jsonObject.put("conf", "low")

        // Make sure inj is int
        val injVal = jsonObject.opt("inj")
        if (injVal is Number) {
            jsonObject.put("inj", injVal.toInt())
        } else {
            val injStr = injVal?.toString()?.toIntOrNull()
            jsonObject.put("inj", injStr ?: 0)
        }

        // Inject GPS location - model never generates this
        val loc = if (lat != null && lng != null) "%.4f,%.4f".format(lat, lng) else "GPS unavailable"
        jsonObject.put("loc", loc)

        // Reorder keys for consistent output
        val ordered = org.json.JSONObject()
        ordered.put("loc", jsonObject.optString("loc"))
        ordered.put("type", jsonObject.optString("type"))
        ordered.put("sev", jsonObject.optString("sev"))
        ordered.put("inj", jsonObject.optInt("inj"))
        ordered.put("desc", jsonObject.optString("desc"))
        ordered.put("act", jsonObject.optString("act"))
        ordered.put("conf", jsonObject.optString("conf"))

        var resultStr = dumpCompact(ordered)

        if (resultStr.toByteArray(Charsets.UTF_8).size <= 200) {
            return resultStr
        }

        // Trim desc first (word boundary)
        while (resultStr.toByteArray(Charsets.UTF_8).size > 200 && ordered.optString("desc").isNotEmpty()) {
            val currentDesc = ordered.optString("desc")
            val lastSpace = currentDesc.lastIndexOf(' ')
            if (lastSpace != -1) {
                ordered.put("desc", currentDesc.substring(0, lastSpace))
            } else {
                ordered.put("desc", "")
            }
            resultStr = dumpCompact(ordered)
        }

        // Trim act if still over (word boundary)
        while (resultStr.toByteArray(Charsets.UTF_8).size > 200 && ordered.optString("act").isNotEmpty()) {
            val currentAct = ordered.optString("act")
            val lastSpace = currentAct.lastIndexOf(' ')
            if (lastSpace != -1) {
                ordered.put("act", currentAct.substring(0, lastSpace))
            } else {
                ordered.put("act", "")
            }
            resultStr = dumpCompact(ordered)
        }

        return resultStr
    }

    private fun dumpCompact(jsonObject: JSONObject): String {
        // org.json.JSONObject.toString() already omits spaces unless you pass an indent factor.
        return jsonObject.toString()
    }
}
