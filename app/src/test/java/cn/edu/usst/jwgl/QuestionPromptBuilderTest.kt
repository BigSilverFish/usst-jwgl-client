package cn.edu.usst.jwgl

import cn.edu.usst.jwgl.data.model.ChaoXingQuestionItem
import cn.edu.usst.jwgl.data.model.ChaoXingQuestionOption
import cn.edu.usst.jwgl.data.model.TronClassSubject
import cn.edu.usst.jwgl.data.model.TronClassSubjectOption
import cn.edu.usst.jwgl.ui.ai.AiTutorMode
import cn.edu.usst.jwgl.ui.ai.QuestionPromptBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuestionPromptBuilderTest {

    @Test
    fun stripHtmlAndBuildersProduceCleanQuestionPrompts() {
        val subject = TronClassSubject(
            id = 101L,
            description = "<p>图像<strong>平移变换</strong>不改变什么属性？</p>",
            type = "single_selection",
            options = listOf(
                TronClassSubjectOption(id = 1L, content = "<p>灰度值</p>"),
                TronClassSubjectOption(id = 2L, content = "<p>空间位置</p>")
            )
        )
        val payload = QuestionPromptBuilder.fromTronClassSubject(
            courseName = "数字图像处理A",
            subject = subject,
            indexZeroBased = 0,
            userAnswerRaw = 2L,
            correctAnswerRaw = 1L,
            isReviewMode = true
        )

        assertEquals("tc_101", payload.cacheKey)
        assertEquals("图像平移变换不改变什么属性？", payload.stemText)
        assertEquals(listOf("A. 灰度值", "B. 空间位置"), payload.optionsText)
        assertEquals("B", payload.myAnswerText)
        assertEquals("A", payload.correctAnswerText)

        val hintMsgs = QuestionPromptBuilder.buildInitialMessages(payload, AiTutorMode.GUIDED_HINT)
        assertTrue(hintMsgs[0].second.contains("轻量思路启发模式"))
        assertTrue(hintMsgs[1].second.contains("【我的作答】B"))
        assertTrue(hintMsgs[1].second.contains("【参考/标准答案】A"))

        val cx = ChaoXingQuestionItem(
            index = 2,
            id = "q2",
            typeName = "多选题",
            stemHtml = "以下哪些属于几何变换？<br/>",
            options = listOf(
                ChaoXingQuestionOption("A", "旋转", isSelected = true, isCorrect = false),
                ChaoXingQuestionOption("B", "中值滤波", isSelected = false, isCorrect = false)
            )
        )
        val cxPayload = QuestionPromptBuilder.fromChaoXingQuestion("数字图像处理A", cx)
        assertEquals("cx_q2", cxPayload.cacheKey)
        assertFalse(cxPayload.isReviewMode)

        val fullMsgs = QuestionPromptBuilder.buildInitialMessages(cxPayload, AiTutorMode.FULL_EXPLANATION)
        assertTrue(fullMsgs[0].second.contains("完整详细解析模式"))
        assertFalse(fullMsgs[1].second.contains("【我的作答】"))
    }

    @Test
    fun extractImageUrlsAndMultimodalPromptsWorkForHomeworkAndSubjects() {
        val extracted = QuestionPromptBuilder.extractImageUrls(
            """<p>如图所示：</p><img src="//img.example.com/a.png"><img data-src="/api/uploads/123">"""
        )
        assertEquals(
            listOf("https://img.example.com/a.png", "https://1906.usst.edu.cn/api/uploads/123"),
            extracted
        )

        val hwPayload = QuestionPromptBuilder.fromHomeworkRequirement(
            courseName = "数字图像处理A",
            homeworkId = "tc_999",
            homeworkTitle = "区域生长法图像分割",
            requirementText = "教师未提供文字说明",
            imageUrls = listOf("https://1906.usst.edu.cn/api/uploads/999")
        )
        assertEquals(1, hwPayload.imageUrls.size)
        val hwMsgs = QuestionPromptBuilder.buildInitialMessages(hwPayload, AiTutorMode.GUIDED_HINT)
        assertTrue(hwMsgs[0].second.contains("附带了 1 张图片"))
        assertTrue(hwMsgs[0].second.contains("LaTeX"))
        assertTrue(hwMsgs[1].second.contains("题目内容见附带图片"))

        val subjectWithImg = TronClassSubject(
            id = 202L,
            description = """<p>观察下图矩阵<img src="https://1906.usst.edu.cn/q.png"/></p>""",
            type = "single_selection",
            options = listOf(
                TronClassSubjectOption(id = 1L, content = """<img src="https://1906.usst.edu.cn/optA.png">""")
            )
        )
        val subjPayload = QuestionPromptBuilder.fromTronClassSubject(
            courseName = "数字图像处理A",
            subject = subjectWithImg,
            indexZeroBased = 0,
            userAnswerRaw = null,
            correctAnswerRaw = null,
            isReviewMode = false
        )
        assertEquals(
            listOf("https://1906.usst.edu.cn/q.png", "https://1906.usst.edu.cn/optA.png"),
            subjPayload.imageUrls
        )
    }
}
