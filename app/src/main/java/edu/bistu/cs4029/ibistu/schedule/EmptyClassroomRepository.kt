package edu.bistu.cs4029.ibistu.schedule

import android.util.Log
import edu.bistu.cs4029.ibistu.login.BistuLogin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "EmptyClassroomRepo"

/** 从教务系统 jsjy 模块查询空闲教室。 */
suspend fun fetchEmptyClassrooms(
    login: BistuLogin,
    query: EmptyClassroomQuery,
    pageSize: Int = 200,
    pageNumber: Int = 1
): List<EmptyClassroom> = withContext(Dispatchers.IO) {
    require(pageSize > 0) { "pageSize must be positive" }
    require(pageNumber > 0) { "pageNumber must be positive" }

    // 1. 先访问教室借用模块首页以获取所需 Cookie
    try {
        login.get(
            "https://jwxt.bistu.edu.cn/jwapp/sys/jsjy/*default/index.do" +
                "?THEME=indigo&EMAP_LANG=zh&forceApp=jsjy"
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "jsjy 模块首页访问失败（session 可能已过期）: ${e.message}")
    }

    val querySettingJson = query.toQuerySetting().toString()

    val url = "https://jwxt.bistu.edu.cn/jwapp/sys/jsjy/modules/jsjysq/cxkxjs.do"
    Log.d(TAG, "querySetting: $querySettingJson")
    Log.d(TAG, "表单参数: KSRQ=${query.startDate} JSRQ=${query.endDate} KSJC=${query.startSection} JSJC=${query.endSection}")
    val classrooms = mutableListOf<EmptyClassroom>()
    var currentPage = pageNumber
    var hasMore: Boolean
    do {
        val formBody = linkedMapOf(
            "querySetting" to querySettingJson,
            "KSRQ" to query.startDate,
            "JSRQ" to query.endDate,
            "KSJC" to query.startSection.toString(),
            "JSJC" to query.endSection.toString(),
            "*order" to "+LC,+SKZWS,+WID",
            "pageSize" to pageSize.toString(),
            "pageNumber" to currentPage.toString()
        )
        val root = JSONObject(login.post(url, formBody))
        val code = root.optString("code", "")
        if (code != "0") {
            val msg = root.optString("msg", "")
            Log.w(TAG, "cxkxjs.do 返回 code=$code${if (msg.isNotBlank()) " msg=$msg" else ""}")
            throw IllegalStateException(
                if (msg.isNotBlank()) msg else "cxkxjs.do 返回 code=$code"
            )
        }

        val data = root.optJSONObject("datas")?.optJSONObject("cxkxjs")
        val rows = checkNotNull(data?.optJSONArray("rows")) { "教务系统返回的空教室列表格式异常" }
        val totalSize = data.optInt("totalSize", 0)
        Log.d(TAG, "响应: page=$currentPage totalSize=$totalSize rows=${rows.length()}")

        for (i in 0 until rows.length()) {
            val r = rows.getJSONObject(i)
            classrooms.add(
                EmptyClassroom(
                    name = r.optString("JASMC", ""),
                    buildingCode = r.optString("JXLDM", ""),
                    buildingName = r.optString("JXLDM_DISPLAY", ""),
                    campusCode = r.optString("XXXQDM", ""),
                    campusName = r.optString("XXXQDM_DISPLAY", ""),
                    floor = r.optDouble("LC", 0.0).toInt(),
                    classSeats = r.optDouble("SKZWS", 0.0).toInt(),
                    examSeats = r.optDouble("KSZWS", 0.0).toInt(),
                    typeCode = r.optString("JASLXDM", ""),
                    typeName = r.optString("JASLXDM_DISPLAY", ""),
                    roomCode = r.optString("JASDM", ""),
                    id = r.optString("WID", ""),
                    note = r.optString("BZ", "").let { if (it == "null" || it.isBlank()) "" else it },
                    allowSchedule = r.optString("SFYXPK", "") == "1",
                    allowBorrow = r.optString("SFYXJY", "") == "1",
                    allowExam = r.optString("SFYXKS", "") == "1"
                )
            )
        }
        currentPage++
        hasMore = rows.length() > 0 && (currentPage - 1L) * pageSize < totalSize
    } while (hasMore)

    classrooms
}

/** 保持教务系统筛选顺序，座位数是数字，其余筛选值是字符串。 */
private fun EmptyClassroomQuery.toQuerySetting(): JSONArray {
    val filters = JSONArray()
    fun condition(
        name: String, caption: String, value: Any, display: String? = null,
        type: String = "cbl_List", operator: String = "equal"
    ) {
        filters.put(JSONObject().apply {
            put("name", name)
            put("caption", caption)
            put("linkOpt", "AND")
            put("builderList", type)
            put("builder", operator)
            put("value", value)
            if (display != null) put("value_display", display)
        })
    }

    val campus = campusName.trim().takeIf { it.isNotEmpty() } ?: CampusCodes.nameOf(campusCode)
    condition("XXXQDM", "校区", campusCode, campus)
    condition("KSJC", "开始节次", startSection.toString(), sectionDisplayName(startSection))
    condition("JSJC", "结束节次", endSection.toString(), sectionDisplayName(endSection))
    condition("KSRQ", "开始日期", startDate, type = "cbl_String", operator = "include")
    condition("JSRQ", "结束日期", endDate, type = "cbl_String", operator = "include")
    condition("SKZWS", "上课座位数", minSeats, type = "cbl_Other", operator = "moreEqual")
    if (!buildingCode.isNullOrBlank()) condition("JXLDM", "教学楼", buildingCode)
    if (!roomName.isNullOrBlank()) condition("JASMC", "教室名称", roomName, type = "cbl_String", operator = "include")
    return filters.put(JSONObject().put("name", "DZLYLX").put("value", "JSJY"))
}
