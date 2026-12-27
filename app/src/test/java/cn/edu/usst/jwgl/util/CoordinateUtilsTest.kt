package cn.edu.usst.jwgl.util

import org.junit.Assert.*
import org.junit.Test

class CoordinateUtilsTest {

    @Test
    fun testBuildingCount() {
        // 13 本部北校区 + 3 本部南校区 + 4 军工路1100号校区 + 2 外校区 = 22
        assertEquals(22, CoordinateUtils.USST_BUILDINGS.size)
    }

    @Test
    fun testUnknownBuildingReturnsNull() {
        assertNull(CoordinateUtils.findMatchingBuilding("未知教学地点"))
        assertTrue(CoordinateUtils.USST_BUILDINGS.all { it.id.isNotBlank() && it.name.isNotBlank() && it.campus.isNotBlank() })
    }

    @Test
    fun testFindMatchingBuilding_Jungong1100Buildings() {
        // 勤学楼、达理楼、乐学楼归为同一教学组团
        val qx = CoordinateUtils.findMatchingBuilding("1100号-勤学楼302")
        assertNotNull(qx)
        assertEquals("达理楼·勤学楼·乐学楼", qx?.name)
        assertEquals("军工路1100号", qx?.campus)

        val bx = CoordinateUtils.findMatchingBuilding("博学楼105")
        assertNotNull(bx)
        assertEquals("博学楼", bx?.name)
        assertEquals("军工路1100号", bx?.campus)

        val lx = CoordinateUtils.findMatchingBuilding("乐学楼201")
        assertNotNull(lx)
        assertEquals("达理楼·勤学楼·乐学楼", lx?.name)
        assertEquals("军工路1100号", lx?.campus)

        val gw = CoordinateUtils.findMatchingBuilding("格物楼401")
        assertNotNull(gw)
        assertEquals("格物楼·1100学生活动中心", gw?.name)
        assertEquals("军工路1100号", gw?.campus)

        val dl = CoordinateUtils.findMatchingBuilding("1100号图书馆报告厅")
        assertNotNull(dl)
        assertEquals("达理楼·勤学楼·乐学楼", dl?.name)
        assertEquals("军工路1100号", dl?.campus)

        val hd = CoordinateUtils.findMatchingBuilding("1100学生活动中心二楼")
        assertNotNull(hd)
        assertEquals("格物楼·1100学生活动中心", hd?.name)

        val jt = CoordinateUtils.findMatchingBuilding("1100申阶梯1")
        assertNotNull(jt)
        assertEquals("1100申阶梯·体育活动中心", jt?.name)
        assertEquals("军工路1100号", jt?.campus)

        val ty = CoordinateUtils.findMatchingBuilding("1100体育活动中心乒乓房")
        assertNotNull(ty)
        assertEquals("1100申阶梯·体育活动中心", ty?.name)
    }

    @Test
    fun testFindMatchingBuilding_CoverageRouting_Building1() {
        // Explicit directions
        assertEquals("一教东", CoordinateUtils.findMatchingBuilding("一教东201")?.name)
        assertEquals("一教西", CoordinateUtils.findMatchingBuilding("一教西102")?.name)
        assertEquals("一教东", CoordinateUtils.findMatchingBuilding("一教中101")?.name)

        // Room number based routing (<= 25 -> 东, > 25 -> 西)
        assertEquals("一教东", CoordinateUtils.findMatchingBuilding("一教101")?.name)
        assertEquals("一教东", CoordinateUtils.findMatchingBuilding("一教 204")?.name)
        assertEquals("一教东", CoordinateUtils.findMatchingBuilding("一教116")?.name)
        assertEquals("一教东", CoordinateUtils.findMatchingBuilding("一教221")?.name)

        // Offset > 25 -> 一教西
        assertEquals("一教西", CoordinateUtils.findMatchingBuilding("一教340")?.name)
        assertEquals("一教西", CoordinateUtils.findMatchingBuilding("第一教学楼150")?.name)

        // Default when no room number or direction
        assertEquals("一教东", CoordinateUtils.findMatchingBuilding("第一教学楼")?.name)
        assertEquals("一教东", CoordinateUtils.findMatchingBuilding("一教")?.name)
    }

    @Test
    fun testFindMatchingBuilding_CoverageRouting_Building3And4() {
        // Building 3 (已统一为单点三教)
        assertEquals("三教", CoordinateUtils.findMatchingBuilding("三教西105")?.name)
        assertEquals("三教", CoordinateUtils.findMatchingBuilding("三教东201")?.name)
        assertEquals("三教", CoordinateUtils.findMatchingBuilding("三教106")?.name)
        assertEquals("三教", CoordinateUtils.findMatchingBuilding("三教217")?.name)
        assertEquals("三教", CoordinateUtils.findMatchingBuilding("三教")?.name)

        // Building 4 (已统一为单点四教)
        assertEquals("四教", CoordinateUtils.findMatchingBuilding("四教西201")?.name)
        assertEquals("四教", CoordinateUtils.findMatchingBuilding("四教东302")?.name)
        assertEquals("四教", CoordinateUtils.findMatchingBuilding("四教105")?.name)
        assertEquals("四教", CoordinateUtils.findMatchingBuilding("四教221")?.name)
        assertEquals("四教", CoordinateUtils.findMatchingBuilding("四教")?.name)
    }

    @Test
    fun testFindMatchingBuilding_IndependentComprehensiveBuildings() {
        // Zone A
        assertEquals("综合楼A区", CoordinateUtils.findMatchingBuilding("综合楼A区201")?.name)
        assertEquals("综合楼A区", CoordinateUtils.findMatchingBuilding("综A101")?.name)
        assertEquals("综合楼A区", CoordinateUtils.findMatchingBuilding("综合A204")?.name)

        // Zone B
        assertEquals("综合楼B区", CoordinateUtils.findMatchingBuilding("综合楼B区105")?.name)
        assertEquals("综合楼B区", CoordinateUtils.findMatchingBuilding("综B203")?.name)

        // Zone C
        assertEquals("综合楼C区", CoordinateUtils.findMatchingBuilding("综合楼C区317")?.name)
        assertEquals("综合楼C区", CoordinateUtils.findMatchingBuilding("综C110")?.name)

        // Zone D
        assertEquals("综合楼D区", CoordinateUtils.findMatchingBuilding("综合楼D区402")?.name)
        assertEquals("综合楼D区", CoordinateUtils.findMatchingBuilding("综D301")?.name)

        // Fallback for general 综合楼 without zone
        assertEquals("综合楼A区", CoordinateUtils.findMatchingBuilding("教学综合楼")?.name)
    }

    @Test
    fun testFindMatchingBuilding_OtherPoints() {
        val zy = CoordinateUtils.findMatchingBuilding("卓越楼101")
        assertEquals("卓越楼", zy?.name)
        assertEquals("本部南校区", zy?.campus)

        val yj = CoordinateUtils.findMatchingBuilding("一教中201")
        assertEquals("一教东", yj?.name)
        assertEquals("本部北校区", yj?.campus)

        val sj = CoordinateUtils.findMatchingBuilding("四教西101")
        assertEquals("四教", sj?.name)
        assertEquals("本部南校区", sj?.campus)

        assertEquals("公共实验楼", CoordinateUtils.findMatchingBuilding("公共实验楼302")?.name)
        assertEquals("计算中心", CoordinateUtils.findMatchingBuilding("计算中心机房")?.name)
        assertEquals("光仪所", CoordinateUtils.findMatchingBuilding("光仪所201")?.name)
        assertEquals("国合楼", CoordinateUtils.findMatchingBuilding("国合楼报告厅")?.name)
        assertEquals("580体育活动中心", CoordinateUtils.findMatchingBuilding("580体育活动中心")?.name)
        assertEquals("580体育活动中心", CoordinateUtils.findMatchingBuilding("体育活动中心")?.name)
        assertEquals("新体育健身中心", CoordinateUtils.findMatchingBuilding("新体育健身中心")?.name)
        assertEquals("北校田径场", CoordinateUtils.findMatchingBuilding("北校田径场")?.name)
    }

    @Test
    fun testFindMatchingBuilding_NewCampuses() {
        val fx = CoordinateUtils.findMatchingBuilding("复兴路教学楼301")
        assertNotNull(fx)
        assertEquals("复兴路教学楼", fx?.name)
        assertEquals("复兴路校区", fx?.campus)

        val yk = CoordinateUtils.findMatchingBuilding("营口路教学楼102")
        assertNotNull(yk)
        assertEquals("营口路教学楼", yk?.name)
        assertEquals("营口路校区", yk?.campus)
    }

    @Test
    fun testWgs84Gcj02RoundTripAndDistance() {
        val lat = 31.2304
        val lng = 121.4737
        val (gcjLat, gcjLng) = CoordinateUtils.wgs84ToGcj02(lat, lng)
        assertNotEquals(lat, gcjLat, 0.0001)
        assertNotEquals(lng, gcjLng, 0.0001)
        val (backLat, backLng) = CoordinateUtils.gcj02ToWgs84(gcjLat, gcjLng)
        assertEquals(lat, backLat, 0.001)
        assertEquals(lng, backLng, 0.001)

        // 境外坐标不做偏转
        val (outLat, outLng) = CoordinateUtils.wgs84ToGcj02(37.7749, -122.4194)
        assertEquals(37.7749, outLat, 0.0)
        assertEquals(-122.4194, outLng, 0.0)

        assertEquals(0.0, CoordinateUtils.calculateDistance(lat, lng, lat, lng), 0.0001)
        assertTrue(CoordinateUtils.calculateDistance(lat, lng, gcjLat, gcjLng) > 100.0)
    }
}
