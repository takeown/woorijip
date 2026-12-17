package com.woorijip.api.capture

import com.woorijip.api.ai.AiSensitiveInputGuard
import com.woorijip.api.error.ApiException
import com.woorijip.api.error.ErrorCode
import org.springframework.stereotype.Component
import java.awt.Color
import java.awt.Rectangle
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.abs

internal fun invalidCapture(message: String): Nothing = throw ApiException(ErrorCode.INVALID_REQUEST, message)

data class CaptureWord(val text: String, val confidence: Double, val x: Int, val y: Int, val width: Int, val height: Int) {
    val centerY: Int get() = y + height / 2
    val bounds: Rectangle get() = Rectangle(x, y, width, height)
}

fun interface CaptureTextReader {
    fun read(image: BufferedImage): List<CaptureWord>
}

@Component
class TesseractCaptureTextReader : CaptureTextReader {
    override fun read(image: BufferedImage): List<CaptureWord> {
        val directory = Files.createTempDirectory("woorijip-capture-")
        val input = directory.resolve("input.png")
        val output = directory.resolve("output")
        var process: Process? = null
        try {
            ImageIO.write(image, "png", input.toFile())
            process = ProcessBuilder("tesseract", input.toString(), output.toString(), "-l", "kor+eng", "--psm", "11", "tsv")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .apply { environment()["OMP_THREAD_LIMIT"] = "1" }
                .start()
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0) {
                invalidCapture("이미지를 안전하게 읽지 못했습니다. 선명한 캡처로 다시 시도해 주세요.")
            }
            val tsv = output.resolveSibling("output.tsv")
            if (!Files.exists(tsv) || Files.size(tsv) > 2_000_000) invalidCapture("캡처에 글자가 너무 많습니다.")
            return Files.readAllLines(tsv).drop(1).mapNotNull { line ->
                val fields = line.split('\t', limit = 12)
                if (fields.size != 12 || fields[0] != "5" || fields[11].isBlank()) return@mapNotNull null
                CaptureWord(fields[11], fields[10].toDouble(), fields[6].toInt(), fields[7].toInt(), fields[8].toInt(), fields[9].toInt())
            }.also { if (it.size > 2000) invalidCapture("캡처에 글자가 너무 많습니다.") }
        } catch (exception: ApiException) {
            throw exception
        } catch (_: Exception) {
            throw ApiException(ErrorCode.AI_DRAFT_UNAVAILABLE, "이미지 안전 검사를 사용할 수 없습니다. 잠시 후 다시 시도해 주세요.")
        } finally {
            process?.takeIf { it.isAlive }?.let {
                it.destroyForcibly()
                it.waitFor(5, TimeUnit.SECONDS)
            }
            Files.list(directory).use { paths -> paths.forEach(Files::deleteIfExists) }
            Files.deleteIfExists(directory)
        }
    }
}

@Component
class CaptureImageSafetyGate(
    private val reader: CaptureTextReader,
    private val guard: AiSensitiveInputGuard,
) {
    fun prepareForAnalysis(bytes: ByteArray): ByteArray {
        if (bytes.isEmpty() || bytes.size > 4 * 1024 * 1024) {
            invalidCapture("PNG·JPEG 캡처를 장당 4MB 이하로 선택해 주세요.")
        }
        val image = decode(bytes)
        try {
            val words = reader.read(image)
            val bounds = Rectangle(image.width, image.height)
            if (words.none { it.text.isNotBlank() } || words.any { !bounds.contains(it.bounds) }) {
                invalidCapture("캡처의 글자와 위치를 확인할 수 없습니다.")
            }
            val masked = mutableSetOf<CaptureWord>()
            val regions = mutableListOf<Rectangle>()
            for (row in rows(words)) {
                val text = row.joinToString(" ") { it.text }
                val compact = text.replace(WHITESPACE, "")
                if (!guard.isSafeForExternalProcessing(text) || !guard.isSafeForExternalProcessing(compact)) reject()
                if (MASKED_FIELDS.any { it.matches(compact) }) {
                    masked.addAll(row)
                    val band = row.map { it.bounds }.reduce(Rectangle::union)
                    regions.add(Rectangle(0, band.y, image.width, band.height))
                } else {
                    if (PERSONAL_LABEL.containsMatchIn(compact)) reject()
                    for (word in row.filter { LANDLINE.matches(it.text) }) {
                        masked.add(word)
                        regions.add(word.bounds)
                    }
                    checkRemaining(row, masked)
                }
            }
            checkRemaining(words, masked)
            return maskedPng(image, regions)
        } finally {
            image.flush()
        }
    }

    private fun rows(words: List<CaptureWord>): List<List<CaptureWord>> {
        val rows = mutableListOf<MutableList<CaptureWord>>()
        for (word in words.sortedBy { it.centerY }) {
            val first = rows.lastOrNull()?.first()
            if (first == null || abs(word.centerY - first.centerY) > minOf(first.height, word.height) / 2) {
                rows.add(mutableListOf(word))
            } else {
                rows.last().add(word)
            }
        }
        return rows.map { row -> row.sortedBy { it.x } }
    }

    private fun checkRemaining(words: List<CaptureWord>, masked: Set<CaptureWord>) {
        val text = words.joinToString(" ") { if (it in masked) "#" else it.text }
        if (!guard.isSafeForExternalProcessing(text) || LONG_UNMASKED_NUMBER.containsMatchIn(text.replace(WHITESPACE, " "))) reject()
    }

    private fun reject(): Nothing =
        invalidCapture("개인정보나 확인할 수 없는 번호를 가린 뒤 다시 선택해 주세요.")

    private fun maskedPng(image: BufferedImage, regions: List<Rectangle>): ByteArray {
        val output = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
        val graphics = output.createGraphics()
        try {
            graphics.drawImage(image, 0, 0, Color.WHITE, null)
            graphics.color = Color.WHITE
            for (region in regions) {
                val padding = maxOf(4, region.height / 4)
                region.grow(padding, padding)
                graphics.fill(region)
            }
            val bytes = ByteArrayOutputStream()
            MemoryCacheImageOutputStream(bytes).use {
                if (!ImageIO.write(output, "png", it)) invalidCapture("캡처를 안전하게 처리할 수 없습니다.")
            }
            return bytes.toByteArray()
        } finally {
            graphics.dispose()
            output.flush()
        }
    }

    private fun decode(bytes: ByteArray): BufferedImage = try {
        MemoryCacheImageInputStream(ByteArrayInputStream(bytes)).use { stream ->
            val readers = ImageIO.getImageReaders(stream)
            if (!readers.hasNext()) invalidCapture("PNG·JPEG 캡처만 지원합니다.")
            val decoder = readers.next()
            try {
                if (decoder.formatName.lowercase() !in setOf("png", "jpeg", "jpg")) invalidCapture("PNG·JPEG 캡처만 지원합니다.")
                decoder.input = stream
                val width = decoder.getWidth(0)
                val height = decoder.getHeight(0)
                if (width !in 200..4000 || height !in 200..6000 || width.toLong() * height > 8_000_000) {
                    invalidCapture("캡처 크기가 너무 크거나 작습니다. 일반 화면 캡처를 선택해 주세요.")
                }
                decoder.read(0)
            } finally {
                decoder.dispose()
            }
        }
    } catch (exception: ApiException) {
        throw exception
    } catch (_: Exception) {
        invalidCapture("손상된 이미지입니다. 다시 캡처해 주세요.")
    }

    private companion object {
        val WHITESPACE = Regex("""\s+""")
        val LANDLINE = Regex("""0(?:2|3[1-3]|4[1-4]|5[1-5]|6[1-4]|70)-\d{3,4}-\d{4}""")
        val MASKED_FIELDS = listOf(
            Regex("""승인번호[:：]?\d{6,8}"""),
            Regex("""가맹점번호[:：]?\d{8,10}"""),
            Regex("""사업자(?:등록)?번호[:：]?(?:\d{10}|\d{3}-\d{2}-\d{5})"""),
            Regex("""대표자명?[:：]?[가-힣]{2,5}"""),
            Regex("""(?:가맹점|대표)?전화번호[:：]?${LANDLINE.pattern}"""),
        )
        val PERSONAL_LABEL = Regex("승인번호|대표자명|카드번호|계좌번호|성명|이름|고객명|회원명|전화번호|이메일|주민등록")
        val LONG_UNMASKED_NUMBER = Regex("""\d(?:[ -]?\d){7}""")
    }
}
