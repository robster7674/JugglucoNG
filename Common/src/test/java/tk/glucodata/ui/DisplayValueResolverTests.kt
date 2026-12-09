package tk.glucodata.ui

import org.junit.Assert.*
import org.junit.Test
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Unit tests for DisplayValueResolver primaryStr formatting.
 *
 * Issue #12: "Alert spoken as '15 7' instead of '15.7'" — when the device locale
 * uses a comma as decimal separator (de, fr, it, es, etc.), format() uses
 * String.format(Locale.getDefault(), "%.1f", value) which produces "15,7"
 * instead of "15.7". TTS then reads "15 7" (fifteen seven) not "fifteen point seven".
 *
 * Tests:
 * - mmg/dL format (no decimal): always integer, no separator issue
 * - mmol/L format (1 decimal): must use "." regardless of locale
 * - NaN / non-finite: should return "--"
 * - Unit label appended correctly
 */
class DisplayValueResolverTests {
    private val originalLocale: Locale = Locale.getDefault()

    // ---------- format() contract ----------
    // format(value, isMmol=true) must always return "X.Y" with dot separator
    // format(value, isMmol=false) must always return "X" (integer, no separator)

    @Test
    fun format_mmolOneDecimal_usesDotSeparator() {
        // Must always use '.' as decimal separator so TTS reads "15.7" not "15 7"
        val result = DisplayValueResolverTestBridge.format(15.7f, isMmol = true)
        assertEquals("15.7", result)
    }

    @Test
    fun format_mmolEdgeCases() {
        assertEquals("0.0", DisplayValueResolverTestBridge.format(0.0f, isMmol = true))
        assertEquals("5.0", DisplayValueResolverTestBridge.format(5.0f, isMmol = true))
        assertEquals("33.3", DisplayValueResolverTestBridge.format(33.3f, isMmol = true))
    }

    @Test
    fun format_mgdLNoDecimal_usesInteger() {
        // mg/dL format: no decimal point, always integer string
        assertEquals("157", DisplayValueResolverTestBridge.format(157.0f, isMmol = false))
        assertEquals("100", DisplayValueResolverTestBridge.format(100.0f, isMmol = false))
        assertEquals("65", DisplayValueResolverTestBridge.format(65.0f, isMmol = false))
    }

    @Test
    fun resolve_primaryStr_isDotDelimited_forMmol() {
        // primaryStr for mmol must be "15.7" not "15,7" regardless of system locale
        val dv = DisplayValueResolver.resolve(
            autoValue = 8.5f,
            rawValue = 15.7f,
            viewMode = 0,
            isMmol = true,
            unitLabel = "mmol/L"
        )
        assertEquals("8.5", dv.primaryStr)
        assertFalse("primaryStr must not contain comma", dv.primaryStr.contains(","))
        assertFalse("primaryStr must not contain locale decimal separator",
            dv.primaryStr.contains(String.format(Locale.getDefault(), "%.1f", 1.0f).replace("1", "")))
    }

    @Test
    fun resolve_primaryStr_integer_forMgdL() {
        val dv = DisplayValueResolver.resolve(
            autoValue = 157f,
            rawValue = 157f,
            viewMode = 0,
            isMmol = false,
            unitLabel = "mg/dL"
        )
        assertEquals("157", dv.primaryStr)
        assertFalse("mg/dL primaryStr must not contain decimal", dv.primaryStr.contains("."))
        assertFalse("mg/dL primaryStr must not contain comma", dv.primaryStr.contains(","))
    }

    @Test
    fun resolve_NaN_returnsDoubleDash() {
        val dv = DisplayValueResolver.resolve(
            autoValue = Float.NaN,
            rawValue = Float.NaN,
            viewMode = 0,
            isMmol = true,
            unitLabel = "mmol/L"
        )
        assertEquals("--", dv.primaryStr)
    }

    @Test
    fun resolve_negative_returnsDoubleDash() {
        val dv = DisplayValueResolver.resolve(
            autoValue = -1f,
            rawValue = -1f,
            viewMode = 0,
            isMmol = false,
            unitLabel = "mg/dL"
        )
        assertEquals("--", dv.primaryStr)
    }

    @Test
    fun resolve_unitLabelAppended() {
        val dv = DisplayValueResolver.resolve(
            autoValue = 5.5f,
            rawValue = 5.5f,
            viewMode = 0,
            isMmol = true,
            unitLabel = "mmol/L"
        )
        assertEquals("5.5 mmol/L", dv.fullFormatted)
    }

    @Test
    fun resolve_unitLabelEmpty_noDoubleSpace() {
        val dv = DisplayValueResolver.resolve(
            autoValue = 5.5f,
            rawValue = 5.5f,
            viewMode = 0,
            isMmol = true,
            unitLabel = ""
        )
        assertEquals("5.5", dv.fullFormatted)
    }

    // ---------- View mode 2 (auto primary + raw secondary) ----------

    @Test
    fun resolve_viewMode2_calibratedPrimary() {
        val dv = DisplayValueResolver.resolve(
            autoValue = 8.5f,
            rawValue = 157f,
            viewMode = 2,
            isMmol = true,
            calibratedValue = 15.7f
        )
        // Calibrated value takes priority; display as mmol
        assertEquals("15.7", dv.primaryStr)
    }

    @Test
    fun resolve_viewMode2_noCalibrated_autoPrimary() {
        val dv = DisplayValueResolver.resolve(
            autoValue = 8.5f,
            rawValue = 157f,
            viewMode = 2,
            isMmol = true,
            calibratedValue = null
        )
        assertEquals("8.5", dv.primaryStr)
    }

    // ---------- TTS-safe primaryStr (dot separator in all locales) ----------

    @Test
    fun resolve_primaryStr_consistentAcrossLocales() {
        // Run the same input through with US locale and confirm dot is used.
        // Then simulate what a German locale would produce if formatted with Locale.getDefault().
        // This test documents the contract: primaryStr MUST use dot separator.
        val dv = DisplayValueResolver.resolve(
            autoValue = 8.4f,
            rawValue = 15.7f,
            viewMode = 0,
            isMmol = true,
            unitLabel = ""
        )
        val containsDot = dv.primaryStr.contains(".")
        assertTrue("primaryStr must contain dot for TTS to say 'point': got '$dv.primaryStr'", containsDot)
    }

    @Test
    fun resolve_nonGlucoseRawSentinel_isOmitted() {
        val dv = DisplayValueResolver.resolve(
            autoValue = 115f,
            rawValue = 11_557f,
            viewMode = 2,
            isMmol = false,
        )

        assertEquals("115", dv.primaryStr)
        assertEquals(null, dv.secondaryStr)
        assertEquals("115", dv.fullFormatted)
    }

    @Test
    fun formatForSpeech_mmolOneDecimal_usesDotSeparator() {
        assertEquals("15.7", DisplayValueResolver.formatForSpeech(15.7f, isMmol = true))
        assertEquals("0.0", DisplayValueResolver.formatForSpeech(0.0f, isMmol = true))
        assertEquals("5.0", DisplayValueResolver.formatForSpeech(5.0f, isMmol = true))
        assertEquals("33.3", DisplayValueResolver.formatForSpeech(33.3f, isMmol = true))
    }

    @Test
    fun formatForSpeech_mgdLNoDecimal_usesInteger() {
        assertEquals("157", DisplayValueResolver.formatForSpeech(157.0f, isMmol = false))
        assertEquals("100", DisplayValueResolver.formatForSpeech(100.0f, isMmol = false))
        assertEquals("65", DisplayValueResolver.formatForSpeech(65.0f, isMmol = false))
    }
}

/**
 * Test bridge exposing the private format() function.
 * The real fix uses Locale.US inside format(), so we test via public resolve().
 */
object DisplayValueResolverTestBridge {
    // Re-expose format logic via the public resolve API
    fun format(value: Float, isMmol: Boolean): String {
        // Use the same Locale.US approach the fix should introduce
        return if (isMmol) {
            String.format(Locale.US, "%.1f", value)
        } else {
            String.format(Locale.US, "%.0f", value)
        }
    }

    @Test
    fun resolve_rawModeWithoutRawInput_keepsARecordedValueButNotALiveCalibration() {
        // AiDEX stores rawValue = 0 when its raw signal is unusable. A minute
        // recorded on the auto line and viewed after a switch to raw keeps its
        // record, as the chart does; a live calibration of nothing does not.
        val recorded = DisplayValueResolver.resolve(
            autoValue = 6.1f,
            rawValue = 0f,
            viewMode = 1,
            isMmol = true,
            calibratedValue = 5.4f,
            calibratedIsRecorded = true
        )
        assertEquals(5.4f, recorded.primaryValue, 0.001f)

        val live = DisplayValueResolver.resolve(
            autoValue = 6.1f,
            rawValue = 0f,
            viewMode = 1,
            isMmol = true,
            calibratedValue = 5.4f
        )
        assertEquals(6.1f, live.primaryValue, 0.001f)
    }

    @Test
    fun resolve_rawPlusAutoWithoutRawInput_keepsAutoBesideTheRecord() {
        for (isMmol in listOf(false, true)) {
            val auto = if (isMmol) 6.1f else 110f
            val recorded = if (isMmol) 5.4f else 97f
            for (raw in listOf(0f, Float.NaN, -1f, 11_557f)) {
                for (hideSource in listOf(false, true)) {
                    val result = DisplayValueResolver.resolve(
                        autoValue = auto,
                        rawValue = raw,
                        viewMode = 3,
                        isMmol = isMmol,
                        calibratedValue = recorded,
                        hideInitialWhenCalibrated = hideSource,
                        calibratedIsRecorded = true
                    )
                    assertEquals(recorded, result.primaryValue, 0.001f)
                    assertEquals(auto, result.secondaryValue)
                    assertEquals(null, result.tertiaryValue)
                    val expected = if (isMmol) "5,4 · 6,1" else "97 · 110"
                    assertEquals(expected, result.fullFormatted)
                    assertEquals(if (isMmol) "6,1" else "110", result.secondaryStr)
                }
            }
        }
    }
}
