package cn.edu.usst.jwgl

import cn.edu.usst.jwgl.ui.ai.AiAttachmentExtractor
import cn.edu.usst.jwgl.ui.ai.AiAttachmentRef
import cn.edu.usst.jwgl.ui.ai.AiAttachmentSource
import cn.edu.usst.jwgl.ui.ai.AiQuestionPayload
import cn.edu.usst.jwgl.ui.ai.AiTutorMode
import cn.edu.usst.jwgl.ui.ai.LegacyDocExtractor
import cn.edu.usst.jwgl.ui.ai.QuestionPromptBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AiAttachmentExtractorTest {

    @Test
    fun extractDocxParsesParagraphsTablesAndMedia() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("word/document.xml"))
            zos.write(
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:r><w:t>实验三：数字滤波</w:t></w:r></w:p>
                    <w:tbl>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>指标</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>阈值</w:t></w:r></w:p></w:tc>
                      </w:tr>
                      <w:tr>
                        <w:tc><w:p><w:r><w:t>PSNR</w:t></w:r></w:p></w:tc>
                        <w:tc><w:p><w:r><w:t>32dB</w:t></w:r></w:p></w:tc>
                      </w:tr>
                    </w:tbl>
                  </w:body>
                </w:document>
                """.trimIndent().toByteArray(StandardCharsets.UTF_8)
            )
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("word/media/image1.png"))
            zos.write(byteArrayOf(1, 2, 3, 4))
            zos.closeEntry()
        }

        val (text, media) = AiAttachmentExtractor.extractDocxFromStream(ByteArrayInputStream(baos.toByteArray()))
        assertTrue(text.contains("实验三：数字滤波"))
        assertTrue(text.contains("| 指标 | 阈值 |"))
        assertTrue(text.contains("| PSNR | 32dB |"))
        assertEquals(1, media.size)
        assertEquals(4, media[0].size)
    }

    @Test
    fun extractPptxOrdersSlidesNumerically() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("ppt/slides/slide2.xml"))
            zos.write("""<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:t>第二页内容</a:t></p:sld>""".toByteArray())
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("ppt/slides/slide1.xml"))
            zos.write("""<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:t>第一页标题</a:t></p:sld>""".toByteArray())
            zos.closeEntry()
        }

        val text = AiAttachmentExtractor.extractPptxFromStream(ByteArrayInputStream(baos.toByteArray()))
        assertTrue(text.indexOf("第一页标题") in 0 until text.indexOf("第二页内容"))
    }

    @Test
    fun extractPlainTextHandlesGbkAndTruncation() {
        val gbkBytes = "上海理工大学实验要求".toByteArray(Charset.forName("GBK"))
        assertEquals("上海理工大学实验要求", AiAttachmentExtractor.extractPlainText(gbkBytes))

        val longText = "a".repeat(50).toByteArray(StandardCharsets.UTF_8)
        val truncated = AiAttachmentExtractor.extractPlainText(longText, maxChars = 10)
        assertTrue(truncated.startsWith("aaaaaaaaaa"))
        assertTrue(truncated.contains("截断"))
    }

    @Test
    fun parsePageRangeAndAutoAttachRulesWorkCleanly() {
        assertEquals(listOf(1, 2, 3, 4), AiAttachmentExtractor.parsePageRange("", totalPages = 10))
        assertEquals(listOf(2, 5, 6, 7, 8), AiAttachmentExtractor.parsePageRange("2, 5-8, 20", totalPages = 8))

        val smallPdf = AiAttachmentRef(
            id = "tc_u_1",
            name = "lab3.pdf",
            extension = "pdf",
            sizeBytes = 1024L * 512,
            source = AiAttachmentSource.TRONCLASS,
            tronClassUploadId = 1L
        )
        val hugePdf = smallPdf.copy(id = "tc_u_2", sizeBytes = 10L * 1024 * 1024)

        val autoPayload = AiQuestionPayload(
            cacheKey = "hw_1",
            stemText = "题目要求见附件",
            attachments = listOf(hugePdf, smallPdf)
        )
        assertNotNull(AiAttachmentExtractor.shouldAutoAttach(autoPayload))
        assertEquals("tc_u_1", AiAttachmentExtractor.shouldAutoAttach(autoPayload)?.id)

        val longStemPayload = AiQuestionPayload(
            cacheKey = "hw_2",
            stemText = "请完成以下长题目描述：".repeat(10),
            attachments = listOf(smallPdf)
        )
        assertNull(AiAttachmentExtractor.shouldAutoAttach(longStemPayload))

        val msgs = QuestionPromptBuilder.buildInitialMessages(
            payload = AiQuestionPayload(cacheKey = "hw_3", stemText = "教师未提供文字说明", attachments = listOf(smallPdf)),
            mode = AiTutorMode.GUIDED_HINT,
            attachmentTexts = listOf("lab3.pdf" to "正文内容"),
            totalAttachedImages = 2
        )
        assertTrue(msgs[0].second.contains("2 张图片"))
        assertTrue(msgs[0].second.contains("附带附件文本内容"))
        assertTrue(msgs[1].second.contains("--- 附件：lab3.pdf ---"))
    }

    @Test
    fun shouldAutoAttachPrioritizesDocOverCsv() {
        val csv = AiAttachmentRef("tc_u_1", "data.csv", "csv", 26000, AiAttachmentSource.TRONCLASS, 1L)
        val doc = AiAttachmentRef("tc_u_2", "exp1.doc", "doc", 15000, AiAttachmentSource.TRONCLASS, 2L)
        val payload = AiQuestionPayload(
            cacheKey = "hw_doc_csv",
            stemText = "请见附件。",
            attachments = listOf(csv, doc)
        )
        assertEquals("tc_u_2", AiAttachmentExtractor.shouldAutoAttach(payload)?.id)
    }

    @Test
    fun legacyDocExtractorHandlesDisguisedDocxRtfHtmlAndRealOle2() {
        // 1. Disguised DOCX inside .doc
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("word/document.xml"))
            zos.write("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>伪装DOC的正文</w:t></w:r></w:p></w:body></w:document>""".toByteArray())
            zos.closeEntry()
        }
        val disguisedRes = LegacyDocExtractor.extract(baos.toByteArray())
        assertEquals("docx-in-doc", disguisedRes.format)
        assertTrue(disguisedRes.text.contains("伪装DOC的正文"))

        // 2. RTF inside .doc
        val rtfBytes = """{\rtf1\ansi\ansicpg936 {\fonttbl{\f0 SimSun;}} 实验目的：\par 用Python实现线性回归}""".toByteArray(Charset.forName("GBK"))
        val rtfRes = LegacyDocExtractor.extract(rtfBytes)
        assertEquals("rtf-in-doc", rtfRes.format)
        assertTrue(rtfRes.text.contains("实验目的"))
        assertTrue(rtfRes.text.contains("Python实现线性回归"))

        // 3. HTML inside .doc
        val htmlRes = LegacyDocExtractor.extract("<html><body><h2>实验1</h2><p>读取CSV数据</p></body></html>".toByteArray())
        assertEquals("html-xml-in-doc", htmlRes.format)
        assertTrue(htmlRes.text.contains("实验1"))
        assertTrue(htmlRes.text.contains("读取CSV数据"))

        // 4. Genuine OLE2 + WordDocument FIB + 1Table PieceTable (MiniStream for 1Table < 4096B)
        val ole2 = buildMinimalOle2Doc(compressedAscii = "Lab1: ", utf16Text = "人工智能实验\r")
        val oleRes = LegacyDocExtractor.extract(ole2)
        assertNull("OLE2 len=${ole2.size} head=${ole2.take(8).map { it.toInt() and 0xFF }} res=$oleRes", oleRes.errorMessage)
        assertEquals("ole2-word", oleRes.format)
        assertTrue(oleRes.text.contains("Lab1: 人工智能实验"))
    }

    private fun buildMinimalOle2Doc(compressedAscii: String, utf16Text: String): ByteArray {
        val asciiBytes = compressedAscii.toByteArray(StandardCharsets.ISO_8859_1)
        val utf16Bytes = utf16Text.toByteArray(StandardCharsets.UTF_16LE)
        val fibSize = 512
        val asciiOffset = fibSize
        val utf16Offset = fibSize + asciiBytes.size
        val wordStream = ByteArray(4096) // >= miniStreamCutoff (4096)
        val wb = ByteBuffer.wrap(wordStream).order(ByteOrder.LITTLE_ENDIAN)
        wb.putShort(0, 0xA5EC.toShort()) // wIdent
        wb.putShort(2, 0x00C1.toShort()) // nFib Word 97
        wb.putShort(10, 0x0200.toShort()) // fWhichTblStm = 1Table
        wb.putShort(32, 14.toShort()) // csw
        wb.putShort(62, 22.toShort()) // cslw
        wb.putInt(64 + 12, compressedAscii.length + utf16Text.length) // ccpText
        wb.putShort(152, 93.toShort()) // cbRgFcLcb

        val clx = ByteArray(1 + 4 + 3 * 4 + 2 * 8)
        val cb = ByteBuffer.wrap(clx).order(ByteOrder.LITTLE_ENDIAN)
        cb.put(0, 0x02) // Pcdt
        cb.putInt(1, 3 * 4 + 2 * 8) // lcb
        cb.putInt(5, 0)
        cb.putInt(9, compressedAscii.length)
        cb.putInt(13, compressedAscii.length + utf16Text.length)
        // Piece 0: compressed ANSI
        cb.putShort(17, 0)
        cb.putInt(19, (asciiOffset * 2) or 0x40000000)
        cb.putShort(23, 0)
        // Piece 1: UTF-16LE
        cb.putShort(25, 0)
        cb.putInt(27, utf16Offset)
        cb.putShort(31, 0)

        wb.putInt(418, 0) // fcClx at 0x01A2
        wb.putInt(422, clx.size) // lcbClx at 0x01A6
        System.arraycopy(asciiBytes, 0, wordStream, asciiOffset, asciiBytes.size)
        System.arraycopy(utf16Bytes, 0, wordStream, utf16Offset, utf16Bytes.size)

        // File layout in 512B sectors:
        // Header (0) | Sec 0: FAT | Sec 1: Dir | Sec 2: MiniFAT | Sec 3: MiniStream (1Table) | Sec 4..11: WordDocument (8 sectors)
        val totalFile = ByteArray(13 * 512)
        val hb = ByteBuffer.wrap(totalFile).order(ByteOrder.LITTLE_ENDIAN)
        byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte())
            .copyInto(totalFile, 0)
        hb.putShort(0x1E, 9) // 512
        hb.putShort(0x20, 6) // 64
        hb.putInt(0x30, 1) // firstDirSector
        hb.putInt(0x38, 4096) // miniStreamCutoff
        hb.putInt(0x3C, 2) // firstMiniFatSector
        hb.putInt(0x44, -2) // firstDifatSector
        hb.putInt(0x4C, 0) // difat[0] = sector 0
        for (i in 1 until 109) hb.putInt(0x4C + i * 4, -1)

        val fatBuf = ByteBuffer.wrap(totalFile, 512, 512).slice().order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 128) fatBuf.putInt(i * 4, -1)
        fatBuf.putInt(0 * 4, -3) // FATSECT
        fatBuf.putInt(1 * 4, -2) // Dir end
        fatBuf.putInt(2 * 4, -2) // MiniFAT end
        fatBuf.putInt(3 * 4, -2) // MiniStream end
        for (s in 4..10) fatBuf.putInt(s * 4, s + 1)
        fatBuf.putInt(11 * 4, -2)

        val dirOff = 2 * 512
        fun writeDir(idx: Int, name: String, type: Int, start: Int, size: Int) {
            val eOff = dirOff + idx * 128
            val nameBytes = (name + "\u0000").toByteArray(StandardCharsets.UTF_16LE)
            System.arraycopy(nameBytes, 0, totalFile, eOff, nameBytes.size)
            val eb = ByteBuffer.wrap(totalFile, eOff, 128).slice().order(ByteOrder.LITTLE_ENDIAN)
            eb.putShort(64, nameBytes.size.toShort())
            totalFile[eOff + 66] = type.toByte()
            eb.putInt(116, start)
            eb.putInt(120, size)
        }
        writeDir(0, "Root Entry", 5, 3, 64)
        writeDir(1, "WordDocument", 2, 4, wordStream.size)
        writeDir(2, "1Table", 2, 0, clx.size)

        val miniFatBuf = ByteBuffer.wrap(totalFile, 3 * 512, 512).slice().order(ByteOrder.LITTLE_ENDIAN)
        miniFatBuf.putInt(0, -2)
        System.arraycopy(clx, 0, totalFile, 4 * 512, clx.size)
        System.arraycopy(wordStream, 0, totalFile, 5 * 512, wordStream.size)
        return totalFile
    }
}
