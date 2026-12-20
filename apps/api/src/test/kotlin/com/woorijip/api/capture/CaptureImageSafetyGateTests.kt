package com.woorijip.api.capture

import com.woorijip.api.ai.AiSensitiveInputGuard
import com.woorijip.api.error.ApiException
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CaptureImageSafetyGateTests {
    @Test
    fun acceptsMaskedCardIdentifiers() {
        safetyGate(
            listOf(
                word("테스트마트", 20, 200),
                word("12,000원", 350, 200),
                word("본인", 20, 240),
                word("351*", 80, 240),
                word("(0051)", 160, 240),
            ),
        ).prepareForAnalysis(imageBytes())
    }

    @Test
    fun masksOnlyRecognizedRowsAndLeavesTheUploadUnchanged() {
        val words = listOf(
            word("테스트마트", 10, 10),
            word("12,000원", 310, 10),
            word("승", 10, 51),
            word("인", 50, 48),
            word("번호", 80, 50),
            word("12345678", 310, 50),
            word("가맹점번호", 10, 90),
            word("사업자번호", 10, 130),
            word("123456789", 310, 90),
            word("1234567890", 310, 130),
            word("사업자등록번호 123-45-67890", 10, 170),
            word("대표자명", 10, 210),
            word("홍길동", 310, 210),
            word("전화번호", 10, 250),
            word("02-123-4567", 310, 250),
            word("가맹점", 10, 290),
            word("031-1234-5678", 310, 290),
        )
        for (format in listOf("png", "jpeg")) {
            val source = imageBytes(format)
            val original = source.copyOf()
            val prepared = safetyGate(words).prepareForAnalysis(source)
            assertContentEquals(original, source)
            val image = ImageIO.read(ByteArrayInputStream(prepared))
            for (y in listOf(50, 90, 130, 170, 210, 250)) {
                assertEquals(Color.WHITE.rgb, image.getRGB(10, y))
                assertEquals(Color.WHITE.rgb, image.getRGB(409, y + 19))
            }
            assertEquals(Color.WHITE.rgb, image.getRGB(320, 300))
            assertEquals(Color.BLACK.rgb, image.getRGB(20, 300))
            assertEquals(Color.BLACK.rgb, image.getRGB(20, 20))
            assertEquals(Color.BLACK.rgb, image.getRGB(320, 20))
        }
    }

    @Test
    fun rejectsAmbiguousNumbersAndSensitiveDataEvenNearRecognizedFields() {
        val merchant = word("가맹점번호", 10, 10)
        for (words in listOf(
            listOf(merchant, word("12345678", 300, 80)),
            listOf(merchant, word("0101234567", 300, 10)),
            listOf(merchant, word("4111111111111111", 300, 10)),
            listOf(word("사업자번호 123456789", 10, 10)),
            listOf(word("사업자등록번호 1234567890", 10, 10), word("87654321", 300, 80)),
            listOf(word("승인번호", 10, 10), word("12345678", 300, 10), word("계좌번호", 10, 50)),
            listOf(word("승인번호 12345678", 10, 10), word("010-1234-5678", 10, 50)),
            listOf(word("전화번호 010-1234-5678", 10, 10)),
            listOf(word("승인번호 12345678", 10, 10), word("비밀번호 secret", 10, 50)),
            listOf(word("승인번호", 10, 10), word("12345678", 480, 10)),
            listOf(word("1234", 10, 10), word("5678", 10, 40)),
            emptyList(),
        )) {
            assertFailsWith<ApiException> { safetyGate(words).prepareForAnalysis(imageBytes()) }
        }
    }

    @Test
    fun rejectsSensitiveTextBeforeExternalProcessing() {
        for (text in listOf(
            "4111111111111111",
            "계좌 1234567890",
            "010-1234-5678",
            "test@example.com",
            "고객명 홍길동",
            "1234567890",
        )) {
            assertFailsWith<ApiException>(text) {
                safetyGate(listOf(word("테스트마트", 20, 200), word(text, 20, 240))).prepareForAnalysis(imageBytes())
            }
        }
    }

    @Test
    fun rejectsEmptyOversizedCorruptAndUnsupportedFilesBeforeOcr() {
        val gate = safetyGate(emptyList())
        for (bytes in listOf(byteArrayOf(), ByteArray(4 * 1024 * 1024 + 1), "not an image".toByteArray(), imageBytes("gif"))) {
            assertFailsWith<ApiException> { gate.prepareForAnalysis(bytes) }
        }
    }

    private fun safetyGate(words: List<CaptureWord>) = CaptureImageSafetyGate(
        CaptureTextReader { words },
        AiSensitiveInputGuard(),
    )

    companion object {
        fun word(text: String, x: Int, y: Int) = CaptureWord(text, 95.0, x, y, 100, 20)

        fun imageBytes(format: String = "png"): ByteArray {
            val image = BufferedImage(500, 400, BufferedImage.TYPE_INT_RGB)
            return ByteArrayOutputStream().use { out ->
                ImageIO.write(image, format, out)
                out.toByteArray()
            }
        }
    }
}
