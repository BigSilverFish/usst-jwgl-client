package cn.edu.usst.jwgl.data.network

import cn.edu.usst.jwgl.data.model.TronClassSubmission
import cn.edu.usst.jwgl.data.model.TronClassUpload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TronClassAssessmentApiTest {

    @Test
    fun `buildHomeworkSubmitPayload serializes uploads as deduplicated integer ids with slides`() {
        val uploads = listOf(
            TronClassUpload(id = 101L, name = "实验报告.pdf", size = 1024L),
            TronClassUpload(id = 202L, name = "源码.zip", size = 2048L),
            TronClassUpload(id = 101L, name = "实验报告.pdf", size = 1024L),
            TronClassUpload(id = 0L, name = "invalid.txt", size = 10L)
        )

        val payload = TronClassAssessmentApi.buildHomeworkSubmitPayload(
            comment = "已完成实验",
            uploads = uploads,
            isDraft = false,
            submissionId = 999L
        )

        assertEquals("已完成实验", payload.get("comment").asString)
        assertFalse(payload.get("is_draft").asBoolean)
        assertEquals(999L, payload.get("submission_id").asLong)
        assertEquals(0, payload.getAsJsonArray("slides").size())

        val uploadIds = payload.getAsJsonArray("uploads")
        assertEquals(2, uploadIds.size())
        assertTrue(uploadIds[0].isJsonPrimitive)
        assertEquals(101L, uploadIds[0].asLong)
        assertEquals(202L, uploadIds[1].asLong)
    }

    @Test
    fun `buildUploadInitPayload contains standard TronClass upload fields`() {
        val initPayload = TronClassAssessmentApi.buildUploadInitPayload(
            fileName = "实验报告.pdf",
            fileSize = 4096L,
            parentType = "activity"
        )

        assertEquals("实验报告.pdf", initPayload.get("name").asString)
        assertEquals(4096L, initPayload.get("size").asLong)
        assertEquals("activity", initPayload.get("parent_type").asString)
        assertEquals(0L, initPayload.get("parent_id").asLong)
        assertFalse(initPayload.get("is_scorm").asBoolean)
        assertFalse(initPayload.get("is_wmpkg").asBoolean)
        assertEquals("", initPayload.get("source").asString)
        assertEquals("", initPayload.get("embed_material_type").asString)
    }

    @Test
    fun `formatSubmitErrorMessage sanitizes html 500 pages and extracts json messages`() {
        val html500 = """
            <!doctype html>
            <html>
            <head><title>一网畅学</title></head>
            <body><div class="error-page-500">500</div></body>
            </html>
        """.trimIndent()
        assertEquals(
            "提交作业失败：服务器返回异常 (HTTP 500)",
            TronClassAssessmentApi.formatSubmitErrorMessage(500, html500)
        )

        val jsonErr = """{"message":"作业已超过截止时间，无法提交"}"""
        assertEquals(
            "提交作业失败 (HTTP 400): 作业已超过截止时间，无法提交",
            TronClassAssessmentApi.formatSubmitErrorMessage(400, jsonErr)
        )

        val longPlain = "x".repeat(250)
        val formattedLong = TronClassAssessmentApi.formatSubmitErrorMessage(400, longPlain)
        assertTrue(formattedLong.startsWith("提交作业失败 (HTTP 400): "))
        assertTrue(formattedLong.endsWith("..."))
    }

    @Test
    fun `buildRetractEndpoints prioritizes submissionId retract endpoint and fallback routes`() {
        val withId = TronClassAssessmentApi.buildRetractEndpoints(
            baseUrl = "https://1906.usst.edu.cn",
            activityId = 555L,
            submissionId = 888L
        )
        assertEquals(
            listOf(
                "PUT" to "https://1906.usst.edu.cn/api/submissions/888/retract",
                "PUT" to "https://1906.usst.edu.cn/api/course/activities/555/submissions/888/retract",
                "PUT" to "https://1906.usst.edu.cn/api/course/activities/555/submissions?retract=true",
                "DELETE" to "https://1906.usst.edu.cn/api/course/activities/555/submissions/888"
            ),
            withId
        )

        val withoutId = TronClassAssessmentApi.buildRetractEndpoints(
            baseUrl = "https://1906.usst.edu.cn",
            activityId = 555L,
            submissionId = null
        )
        assertEquals(
            listOf("PUT" to "https://1906.usst.edu.cn/api/course/activities/555/submissions?retract=true"),
            withoutId
        )
    }

    @Test
    fun `formatApiErrorMessage formats retract error messages safely`() {
        assertEquals(
            "撤回作业失败：服务器返回异常 (HTTP 500)",
            TronClassAssessmentApi.formatApiErrorMessage("撤回作业失败", 500, "<html><body>500</body></html>")
        )
        assertEquals(
            "撤回作业失败 (HTTP 403): 该作业不允许撤回",
            TronClassAssessmentApi.formatApiErrorMessage("撤回作业失败", 403, """{"message":"该作业不允许撤回"}""")
        )
    }

    @Test
    fun `TronClassSubmission retract and draft states affect isSubmitted and canRetractSubmission`() {
        val submitted = TronClassSubmission(id = 100L, submittedAt = "2026-11-30T08:00:00Z")
        assertTrue(submitted.isSubmitted())
        assertTrue(submitted.canRetractSubmission())

        val graded = submitted.copy(score = 95.0)
        assertTrue(graded.isSubmitted())
        assertFalse(graded.canRetractSubmission())

        val disallowed = submitted.copy(canRetract = false)
        assertTrue(disallowed.isSubmitted())
        assertTrue(disallowed.isServerRetractDisallowed())
        assertTrue(disallowed.canRetractSubmission())

        val draft = submitted.copy(isDraft = true)
        assertFalse(draft.isSubmitted())
        assertFalse(draft.canRetractSubmission())

        val retracted = submitted.copy(isRetracted = true, status = "retracted")
        assertFalse(retracted.isSubmitted())
        assertFalse(retracted.canRetractSubmission())
    }
}
