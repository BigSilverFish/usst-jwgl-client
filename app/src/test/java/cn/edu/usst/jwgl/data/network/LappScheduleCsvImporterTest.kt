package cn.edu.usst.jwgl.data.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class LappScheduleCsvImporterTest {

    @Test
    fun testUtf8BomCsvWithReal24ColumnRowsAndQuotedCommas() {
        val csv = """
            id,xn,xq,kcdm,kcmc,kclx,xf,xs,xy,bjdm,bjmc,lsmc,lsgh,lszc,zj,jc,jccd,classTimeBegin,classTimeEnd,jsdd,jsbh,qsz,jsz,zc
            001095d8-43a1-4856-acdb-98fa60b404bd,2026-2027,2,23004200,大学德语(2),通识,20.0,25,中德学院,5F91479792155469E0630100007F9158,(2026-2027-2)-23004200-01,石惠,06513,讲师（高校）,5,1,4,08:00:00,11:10:00,国合楼312,JCG15,1,16,",1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,"
            001223f1-6b20-42cf-82af-0067291bbe8b,2026-2027,2,22000220,高等数学A(2),通识,6.0,6,基础学部,60262C7CCD24B994E0630100007FA843,(2026-2027-2)-22000220-20,李想,06479,讲师,5,1,2,08:00:00,09:25:00,乐学楼202,XSC202,1,16,",1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,"
            004a3c94-505c-4e2a-863f-ae2f25b7dbbe,2026-2027,2,31100240,羽毛球(4),必修,1.0,1,体育教学部,60E880473843F3B2E0630100007FE03F,(2026-2027-2)-31100240-13,饶智勇,09584,讲师,4,3,2,09:45:00,11:10:00,,,1,16,",1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,"
            001223f1-6b20-42cf-82af-0067291bbe8c,2026-2027,2,22000220,高等数学A(2),通识,6.0,6,基础学部,60262C7CCD24B994E0630100007FA843,(2026-2027-2)-22000220-20,李想,06479,讲师,1,1,2,08:00:00,09:25:00,乐学楼202,XSC202,1,16,",1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,"
        """.trimIndent() + "\r\n"

        val bomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + csv.toByteArray(Charsets.UTF_8)
        val preview = LappScheduleCsvImporter.parseBytes(bomBytes, fileName = "usst_schedule_2026_2027_2.csv").getOrThrow()

        assertEquals("UTF-8 (BOM)", preview.encoding)
        assertEquals(4, preview.totalRows)
        assertEquals(4, preview.validItems)
        assertEquals(0, preview.skippedRows)
        assertEquals(1, preview.termGroups.size)

        val group = preview.termGroups[0]
        assertEquals("2026-2027", group.xn)
        assertEquals("2", group.xq)
        assertEquals(3, group.teachingClassCount)

        val german = group.items[0]
        assertEquals("23004200", german.kcdm)
        assertEquals("大学德语(2)", german.kcmc)
        assertEquals(",1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,", german.zc)
        assertEquals(16, german.weekList.size)
        assertEquals("08:00-11:10", german.formattedTime)

        val badminton = group.items[2]
        assertEquals("", badminton.jsdd)
        assertEquals("", badminton.jsbh)
    }

    @Test
    fun testGb18030FallbackWithoutBom() {
        val csv = """
            id,xn,xq,kcdm,kcmc,lsmc,zj,jc,jccd,jsdd,zc
            gbk-1,2026-2027,2,12002050,电路原理,张晨,2,3,3,一教201,"1,2,3,4"
        """.trimIndent()
        val gbkBytes = csv.toByteArray(Charset.forName("GB18030"))

        val preview = LappScheduleCsvImporter.parseBytes(gbkBytes, fileName = "schedule.csv").getOrThrow()
        assertEquals("GB18030", preview.encoding)
        assertEquals(1, preview.validItems)
        val item = preview.termGroups[0].items[0]
        assertEquals("电路原理", item.kcmc)
        assertEquals("张晨", item.lsmc)
        assertEquals("一教201", item.jsdd)
    }

    @Test
    fun testReorderedHeadersNullCleaningDeduplicationAndSkippedRows() {
        val csv = listOf(
            "KCMC,JC,ZJ,JCCD,classTimeBegin,classTimeEnd,id,xn,xq,kcdm,zc",
            "\"高等数学,下\",1,1,2,null,null,dup-1,2026-2027,2,22000220,\"1,2\"",
            "\"高等数学,下\",1,1,2,null,null,dup-1,2026-2027,2,22000220,\"1,2\"",
            ",,,,,,bad-row,2026-2027,2,,",
            "\"算法\"\"导论\"\"\",3,2,3,09:45:00,11:55:00,ok-2,2026-2027,2,12000100,\"1-16\"",
            ",,,,,,,,,,"
        ).joinToString("\n")

        val preview = LappScheduleCsvImporter.parseText(csv, fileName = "reordered.csv").getOrThrow()
        assertEquals(4, preview.totalRows) // trailing completely blank row ignored; 2 dup + 1 bad + 1 ok = 4 non-blank rows
        assertEquals(1, preview.skippedRows) // bad-row with blank kcmc & kcdm
        assertEquals(2, preview.validItems) // dup-1 deduplicated to 1 + ok-2

        val items = preview.termGroups[0].items
        assertEquals("高等数学,下", items[0].kcmc)
        assertEquals("", items[0].classTimeBegin)
        assertEquals("08:00-09:25", items[0].formattedTime)
        assertEquals("算法\"导论\"", items[1].kcmc)
    }

    @Test
    fun testTermResolutionFallbacksAndMultiSemesterGrouping() {
        val csv = """
            id,xn,xq,kcdm,kcmc,bjmc,zj,jc,jccd
            t1,,,22000220,高数A,(2025-2026-2)-22000220-01,1,1,2
            t2,,,12002050,电路原理,,2,3,2
            t3,2026-2027,1,31000010,体育(1),(2026-2027-1)-31000010-01,5,6,2
        """.trimIndent()

        // t2 has no xn/xq and no bjmc -> resolves from filename usst_schedule_2026_2027_2.csv
        val preview = LappScheduleCsvImporter.parseText(
            text = csv,
            fileName = "usst_schedule_2026_2027_2.csv",
            fallbackXn = "2024-2025",
            fallbackXq = "1"
        ).getOrThrow()

        assertEquals(3, preview.termGroups.size)
        val keys = preview.termGroups.map { "${it.xn}-${it.xq}" }.toSet()
        assertEquals(setOf("2025-2026-2", "2026-2027-2", "2026-2027-1"), keys)

        // When filename also has no term, fallbackXn/fallbackXq is used
        val csvFallbackOnly = """
            kcmc,zj,jc
            独立选修课,4,8
        """.trimIndent()
        val fallbackPreview = LappScheduleCsvImporter.parseText(
            text = csvFallbackOnly,
            fileName = "export.csv",
            fallbackXn = "2026-2027",
            fallbackXq = "2"
        ).getOrThrow()
        assertEquals("2026-2027", fallbackPreview.termGroups[0].xn)
        assertEquals("2", fallbackPreview.termGroups[0].xq)
    }

    @Test
    fun testInvalidInputsAndManualImportSelfHealProtection() {
        val emptyRes = LappScheduleCsvImporter.parseBytes(ByteArray(0))
        assertTrue(emptyRes.isFailure)

        val missingHeaderRes = LappScheduleCsvImporter.parseText("id,kcdm,lsmc\n1,100,张三")
        assertTrue(missingHeaderRes.isFailure)

        // Manual CSV import must NOT be overwritten by bundled preset self-heal
        assertFalse(
            LappClient.shouldSelfHealWithPreset(
                localSize = 100,
                locallyVerified = true,
                presetSize = 8000,
                isManualImport = true
            )
        )
        // Non-manual small cache still triggers preset self-heal
        assertTrue(
            LappClient.shouldSelfHealWithPreset(
                localSize = 100,
                locallyVerified = true,
                presetSize = 8000,
                isManualImport = false
            )
        )
    }
}
