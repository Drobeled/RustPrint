package com.rustprint.print

import android.content.Context
import com.rustprint.engine.PageMarginsMm
import com.rustprint.engine.PpdDriverInfo
import com.rustprint.engine.PpdMediaType
import com.rustprint.engine.PpdResolution
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class SavedPpdDriver(
    val id: String = UUID.randomUUID().toString(),
    val fileName: String,
    val importedAtMs: Long = System.currentTimeMillis(),
    val info: PpdDriverInfo
)

class PpdStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("rustprint_ppd_drivers", Context.MODE_PRIVATE)

    fun loadDrivers(): List<SavedPpdDriver> {
        val raw = prefs.getString(KEY_DRIVERS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx ->
                parseDriver(arr.optJSONObject(idx))
            }
        }.getOrDefault(emptyList())
    }

    fun saveDrivers(drivers: List<SavedPpdDriver>) {
        val arr = JSONArray()
        drivers.forEach { arr.put(serializeDriver(it)) }
        prefs.edit().putString(KEY_DRIVERS, arr.toString()).apply()
    }

    fun loadActiveDriverId(): String? = prefs.getString(KEY_ACTIVE_ID, null)

    fun saveActiveDriverId(id: String?) {
        if (id == null) prefs.edit().remove(KEY_ACTIVE_ID).apply()
        else prefs.edit().putString(KEY_ACTIVE_ID, id).apply()
    }

    private fun serializeDriver(d: SavedPpdDriver): JSONObject = JSONObject().apply {
        put("id", d.id)
        put("fileName", d.fileName)
        put("importedAtMs", d.importedAtMs)
        put("modelName", d.info.modelName)
        put("nickName", d.info.nickName)
        put("manufacturer", d.info.manufacturer)
        put("colorDevice", d.info.colorDevice)
        put("hasA4Margins", d.info.hasA4Margins)
        put("marginLeft", d.info.a4MarginsMm.left)
        put("marginTop", d.info.a4MarginsMm.top)
        put("marginRight", d.info.a4MarginsMm.right)
        put("marginBottom", d.info.a4MarginsMm.bottom)
        put("defaultMediaType", d.info.defaultMediaType ?: "")
        put("defaultResolutionDpi", d.info.defaultResolutionDpi?.toInt() ?: -1)

        val mediaArr = JSONArray()
        d.info.mediaTypes.forEach { m ->
            mediaArr.put(JSONObject().apply {
                put("keyword", m.keyword)
                put("displayName", m.displayName)
                put("ippKeyword", m.ippKeyword)
            })
        }
        put("mediaTypes", mediaArr)

        val resArr = JSONArray()
        d.info.resolutions.forEach { r ->
            resArr.put(JSONObject().apply {
                put("dpi", r.dpi.toInt())
                put("label", r.label)
            })
        }
        put("resolutions", resArr)
        put("filters", JSONArray(d.info.filters))
    }

    private fun parseDriver(obj: JSONObject?): SavedPpdDriver? {
        if (obj == null) return null
        val id = obj.optString("id").ifBlank { return null }
        val mediaArr = obj.optJSONArray("mediaTypes")
        val mediaTypes = if (mediaArr != null) {
            (0 until mediaArr.length()).mapNotNull { i ->
                val m = mediaArr.optJSONObject(i) ?: return@mapNotNull null
                PpdMediaType(
                    keyword = m.optString("keyword"),
                    displayName = m.optString("displayName"),
                    ippKeyword = m.optString("ippKeyword", "stationery")
                )
            }
        } else emptyList()

        val resArr = obj.optJSONArray("resolutions")
        val resolutions = if (resArr != null) {
            (0 until resArr.length()).mapNotNull { i ->
                val r = resArr.optJSONObject(i) ?: return@mapNotNull null
                val dpi = r.optInt("dpi", 0)
                if (dpi <= 0) return@mapNotNull null
                PpdResolution(dpi = dpi.toUInt(), label = r.optString("label", "$dpi DPI"))
            }
        } else emptyList()

        val filtersArr = obj.optJSONArray("filters")
        val filters = if (filtersArr != null) {
            (0 until filtersArr.length()).mapNotNull { filtersArr.optString(it).takeIf { s -> s.isNotBlank() } }
        } else emptyList()

        val defDpi = obj.optInt("defaultResolutionDpi", -1)
        val info = PpdDriverInfo(
            modelName = obj.optString("modelName", "Custom PPD"),
            nickName = obj.optString("nickName", "Custom PPD"),
            manufacturer = obj.optString("manufacturer", "Unknown"),
            colorDevice = obj.optBoolean("colorDevice", true),
            a4MarginsMm = PageMarginsMm(
                left = obj.optDouble("marginLeft", 0.0),
                top = obj.optDouble("marginTop", 0.0),
                right = obj.optDouble("marginRight", 0.0),
                bottom = obj.optDouble("marginBottom", 0.0)
            ),
            hasA4Margins = obj.optBoolean("hasA4Margins", false),
            defaultMediaType = obj.optString("defaultMediaType", "").ifBlank { null },
            mediaTypes = mediaTypes,
            defaultResolutionDpi = if (defDpi > 0) defDpi.toUInt() else null,
            resolutions = resolutions,
            filters = filters
        )
        return SavedPpdDriver(
            id = id,
            fileName = obj.optString("fileName", "driver.ppd"),
            importedAtMs = obj.optLong("importedAtMs", 0L),
            info = info
        )
    }

    companion object {
        private const val KEY_DRIVERS = "drivers_json"
        private const val KEY_ACTIVE_ID = "active_driver_id"
    }
}
