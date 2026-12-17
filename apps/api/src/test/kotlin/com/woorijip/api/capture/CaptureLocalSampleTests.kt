package com.woorijip.api.capture

import com.woorijip.api.ai.AiSensitiveInputGuard
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertTrue

@EnabledIfEnvironmentVariable(named = "CAPTURE_SAMPLE_DIR", matches = ".+")
class CaptureLocalSampleTests {
    @ParameterizedTest(name = "{0}.png")
    @ValueSource(strings = ["shinhan", "kb", "hyundai", "woori"])
    fun acceptsLocallySuppliedMaskedSamplesWithoutCallingExternalService(issuer: String) {
        val sample = Path.of(System.getenv("CAPTURE_SAMPLE_DIR"), "$issuer.png")
        assumeTrue(Files.isRegularFile(sample), "$issuer.png not supplied")
        val gate = CaptureImageSafetyGate(TesseractCaptureTextReader(), AiSensitiveInputGuard())
        val prepared = gate.prepareForAnalysis(Files.readAllBytes(sample))
        assertTrue(prepared.contentEquals(gate.prepareForAnalysis(prepared)), "Additional masking required after re-scan")
    }
}
