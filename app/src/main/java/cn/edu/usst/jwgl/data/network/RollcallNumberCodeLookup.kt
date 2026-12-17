package cn.edu.usst.jwgl.data.network

import cn.edu.usst.jwgl.data.model.NumberCodeLookupResult
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import org.json.JSONObject

internal object RollcallNumberCodeLookup {

    fun coerceNumberCodeString(raw: String?): String? {
        val text = raw?.trim() ?: return null
        return if (text.matches(Regex("^[0-9]{4}$"))) text else null
    }

    fun parse(body: String, target: TronClassRollcall): NumberCodeLookupResult {
        val targetId = target.getEffectiveId()
        if (targetId <= 0L || target.courseId <= 0L || target.getNormalizedType() != "number") {
            return NumberCodeLookupResult.Unavailable(isTerminal = true, message = "缺少明确的数字签到活动和课程")
        }
        if (target.isExpired) {
            return NumberCodeLookupResult.Unavailable(isTerminal = true, message = "所选签到活动已结束")
        }

        val obj = try {
            JSONObject(body)
        } catch (_: Exception) {
            return NumberCodeLookupResult.Unavailable(isTerminal = false, message = "签到详情格式无法识别")
        }

        val records = mutableListOf(obj)

        if (obj.has("rollcall") && !obj.isNull("rollcall")) {
            val rc = obj.optJSONObject("rollcall")
                ?: return NumberCodeLookupResult.Unavailable(isTerminal = false, message = "签到详情格式无法识别")
            records.add(rc)
        }

        if (obj.has("data") && !obj.isNull("data")) {
            val dataObj = obj.optJSONObject("data")
            if (dataObj != null) {
                records.add(dataObj)
                if (dataObj.has("rollcall") && !dataObj.isNull("rollcall")) {
                    dataObj.optJSONObject("rollcall")?.let { records.add(it) }
                }
            }
        }

        if (obj.has("item") && !obj.isNull("item")) {
            obj.optJSONObject("item")?.let { records.add(it) }
        }

        val codeKeys = listOf("number_code", "numberCode", "code", "pin", "sign_code")
        val codes = mutableSetOf<String>()

        for (record in records) {
            if (record.has("is_expired") && !record.isNull("is_expired")) {
                val rawExp = record.opt("is_expired")
                if (rawExp !is Boolean) {
                    return NumberCodeLookupResult.Unavailable(isTerminal = false, message = "签到有效状态格式无法识别")
                }
                if (rawExp) {
                    return NumberCodeLookupResult.Unavailable(isTerminal = true, message = "所选签到活动已结束")
                }
            }
            for (key in listOf("rollcall_id", "rollcallId")) {
                if (record.has(key) && longField(record, key) != targetId) {
                    return NumberCodeLookupResult.Unavailable(isTerminal = true, message = "详情活动与所选活动不一致")
                }
            }
            if (record.has("id") && longField(record, "id") != targetId) {
                return NumberCodeLookupResult.Unavailable(isTerminal = true, message = "详情活动与所选活动不一致")
            }
            for (key in listOf("course_id", "courseId")) {
                if (record.has(key) && longField(record, key) != target.courseId) {
                    return NumberCodeLookupResult.Unavailable(isTerminal = true, message = "详情课程与所选课程不一致")
                }
            }

            for (key in codeKeys) {
                if (!record.has(key) || record.isNull(key)) continue
                val coerced = coerceNumberCodeValue(record.opt(key))
                    ?: return NumberCodeLookupResult.Unavailable(isTerminal = false, message = "服务器返回的数字码格式无法确认")
                codes.add(coerced)
            }
        }

        return when (codes.size) {
            0 -> NumberCodeLookupResult.Unavailable(
                isTerminal = false,
                message = "服务器未返回本活动数字码，请使用课堂提供的口令"
            )
            1 -> NumberCodeLookupResult.Found(codes.single(), targetId, target.courseId)
            else -> NumberCodeLookupResult.Unavailable(
                isTerminal = true,
                message = "详情中存在不一致的数字码，已停止取码"
            )
        }
    }

    fun coerceNumberCodeValue(rawValue: Any?): String? {
        return when (rawValue) {
            is Number -> {
                val l = rawValue.toLong()
                if (rawValue.toDouble() == l.toDouble() && l in 1000L..9999L) l.toString() else null
            }
            is String -> {
                if (rawValue.matches(Regex("^[0-9]{4}$"))) rawValue else null
            }
            else -> null
        }
    }

    private fun longField(obj: JSONObject, key: String): Long? = try {
        if (obj.isNull(key)) null else obj.opt(key)?.toString()?.toLongOrNull()
    } catch (_: Exception) {
        null
    }
}
