package cn.edu.usst.jwgl.ui.tronclass

import cn.edu.usst.jwgl.ui.tronclass.ChaoXingNavigator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChaoXingWebSignTest {

    @Test
    fun buildPreSignUrlIncludesUidAndEncodesParams() {
        val withUid = ChaoXingNavigator.buildPreSignUrl(
            courseId = "123 45",
            classId = "c+1",
            activeId = 7000180993584L,
            uid = "987654"
        )
        assertEquals(
            "https://mobilelearn.chaoxing.com/newsign/preSign?courseId=123+45&classId=c%2B1&activePrimaryId=7000180993584&general=1&sys=1&ls=1&appType=15&ut=s&uid=987654",
            withUid
        )

        val withoutUid = ChaoXingNavigator.buildPreSignUrl(
            courseId = "2233",
            classId = "4455",
            activeId = 42L,
            uid = "  "
        )
        assertEquals(
            "https://mobilelearn.chaoxing.com/newsign/preSign?courseId=2233&classId=4455&activePrimaryId=42&general=1&sys=1&ls=1&appType=15&ut=s",
            withoutUid
        )
    }

    @Test
    fun ensureUidInPreSignUrlHandlesMissingEmptyExistingAndNonPreSignUrls() {
        val noUid = "https://mobilelearn.chaoxing.com/newsign/preSign?courseId=1&classId=2&activePrimaryId=3"
        assertEquals(
            "$noUid&uid=10086",
            ChaoXingNavigator.ensureUidInPreSignUrl(noUid, "10086")
        )

        val emptyUid = "https://mobilelearn.chaoxing.com/newsign/preSign?courseId=1&uid=&activePrimaryId=3"
        assertEquals(
            "https://mobilelearn.chaoxing.com/newsign/preSign?courseId=1&uid=10086&activePrimaryId=3",
            ChaoXingNavigator.ensureUidInPreSignUrl(emptyUid, "10086")
        )

        val existingUid = "https://mobilelearn.chaoxing.com/newsign/preSign?courseId=1&uid=999&activePrimaryId=3"
        assertEquals(
            existingUid,
            ChaoXingNavigator.ensureUidInPreSignUrl(existingUid, "10086")
        )

        val qrWidgetUrl = "https://mobilelearn.chaoxing.com/widget/sign/e?id=7000180993584&c=285939&enc=ABC"
        assertEquals(
            qrWidgetUrl,
            ChaoXingNavigator.ensureUidInPreSignUrl(qrWidgetUrl, "10086")
        )
    }

    @Test
    fun normalizeChaoXingSignUrlUpgradesHttpsAndPreservesQuery() {
        val rawHttpMobileLearn = "  http://mobilelearn.chaoxing.com/widget/sign/e?id=700018&c=123&enc=a%2Bb%2F0#frag  "
        assertEquals(
            "https://mobilelearn.chaoxing.com/widget/sign/e?id=700018&c=123&enc=a%2Bb%2F0#frag",
            ChaoXingNavigator.normalizeChaoXingSignUrl(rawHttpMobileLearn)
        )

        val fanyaHttp = "http://usst.fanya.chaoxing.com/portal"
        assertEquals(
            fanyaHttp,
            ChaoXingNavigator.normalizeChaoXingSignUrl(fanyaHttp)
        )

        val alreadyHttps = "https://mobilelearn.chaoxing.com/newsign/preSign?activePrimaryId=42"
        assertEquals(
            alreadyHttps,
            ChaoXingNavigator.normalizeChaoXingSignUrl(alreadyHttps)
        )
    }

    @Test
    fun isSignSuccessUrlRecognizesPositiveAndRejectsNegativeOrUntrusted() {
        assertTrue(ChaoXingNavigator.isSignSuccessUrl("https://mobilelearn.chaoxing.com/newsign/tiaozhuanSuc?id=1"))
        assertTrue(ChaoXingNavigator.isSignSuccessUrl("https://mobilelearn.chaoxing.com/widget/sign/success?id=1"))
        assertTrue(ChaoXingNavigator.isSignSuccessUrl("https://mooc1.chaoxing.com/signSuccess?activeId=1"))

        assertFalse(ChaoXingNavigator.isSignSuccessUrl("https://mobilelearn.chaoxing.com/newsign/preSign?activePrimaryId=42"))
        assertFalse(ChaoXingNavigator.isSignSuccessUrl("https://evil.example.com/tiaozhuanSuc?success=1"))
        assertFalse(ChaoXingNavigator.isSignSuccessUrl("https://evilchaoxing.com/sign/success"))
        assertFalse(ChaoXingNavigator.isSignSuccessUrl(null))
        assertFalse(ChaoXingNavigator.isSignSuccessUrl("   "))
    }

    @Test
    fun isSignSuccessPageTextRespectsPositiveAndNegativeMarkers() {
        assertTrue(ChaoXingNavigator.isSignSuccessPageText("签到成功\n2026-12-02 15:10"))
        assertTrue(ChaoXingNavigator.isSignSuccessPageText("您已签到过了，无需重复操作"))
        assertTrue(ChaoXingNavigator.isSignSuccessPageText("状态：已签到"))

        assertFalse(ChaoXingNavigator.isSignSuccessPageText("签到成功但签到失败"))
        assertFalse(ChaoXingNavigator.isSignSuccessPageText("未签到，已过教师设置的截止时间"))
        assertFalse(ChaoXingNavigator.isSignSuccessPageText("已签到状态已失效，活动已结束"))
        assertFalse(ChaoXingNavigator.isSignSuccessPageText("请拖动滑块完成验证"))
        assertFalse(ChaoXingNavigator.isSignSuccessPageText(""))
        assertFalse(ChaoXingNavigator.isSignSuccessPageText(null))
    }

    @Test
    fun isAllowedChaoXingSignSubframeHostValidatesExactOrSubdomainOnly() {
        assertTrue(ChaoXingNavigator.isAllowedChaoXingSignSubframeHost("captcha.chaoxing.com"))
        assertTrue(ChaoXingNavigator.isAllowedChaoXingSignSubframeHost("cstaticdun.126.net"))
        assertTrue(ChaoXingNavigator.isAllowedChaoXingSignSubframeHost("static.geetest.com"))
        assertTrue(ChaoXingNavigator.isAllowedChaoXingSignSubframeHost("webapi.amap.com"))
        assertTrue(ChaoXingNavigator.isAllowedChaoXingSignSubframeHost("api.map.baidu.com"))
        assertTrue(ChaoXingNavigator.isAllowedChaoXingSignSubframeHost("apis.map.qq.com"))

        assertFalse(ChaoXingNavigator.isAllowedChaoXingSignSubframeHost("evilchaoxing.com"))
        assertFalse(ChaoXingNavigator.isAllowedChaoXingSignSubframeHost("not126.net"))
        assertFalse(ChaoXingNavigator.isAllowedChaoXingSignSubframeHost("example.com"))
        assertFalse(ChaoXingNavigator.isAllowedChaoXingSignSubframeHost(null))
        assertFalse(ChaoXingNavigator.isAllowedChaoXingSignSubframeHost(""))
    }
}
