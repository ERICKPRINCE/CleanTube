package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadOptionsTest {
    private val template = "/data/user/0/com.example.cleantube.debug/files/offline/1-2.%(ext)s"
    private val cookies = "/data/user/0/com.example.cleantube.debug/cache/yt-session-cookies.txt"
    private val agent = "Mozilla/5.0 (Linux; Android 17; SM-A165F) AppleWebKit/537.36 Chrome/159.0.0.0 Mobile Safari/537.36"

    private fun build(preset: QualityPreset, cookieFile: String? = cookies, userAgent: String? = agent) =
        DownloadOptions.build(template, preset, cookieFile, userAgent)

    private fun names(options: List<YtDlpOption>) = options.map { it.name }

    private fun valueOf(options: List<YtDlpOption>, name: String): String? = options.firstOrNull { it.name == name }?.value

    @Test
    fun aVideoDownloadAtSevenTwentyUsesExactlyTheseOptions() {
        assertEquals(
            "--no-playlist --remote-components ejs:github -o <output template> -f bv*+ba[ext=m4a]/b " +
                "-S res:720,vcodec:h264,acodec:m4a --merge-output-format mp4 --cookies <cookie file> " +
                "--user-agent <web view's user agent>",
            DownloadOptions.describe(build(QualityPreset.HD_720))
        )
    }

    @Test
    fun anAudioDownloadExtractsM4aAndDoesNotMerge() {
        val options = build(QualityPreset.AUDIO)
        assertEquals(
            "--no-playlist --remote-components ejs:github -o <output template> -f ba[ext=m4a]/ba -S abr,acodec:m4a " +
                "-x --audio-format m4a --cookies <cookie file> --user-agent <web view's user agent>",
            DownloadOptions.describe(options)
        )
        assertFalse(names(options).contains("--merge-output-format"))
    }

    @Test
    fun theCookieFileAndTheUserAgentAreLeftOutWhenThereAreNone() {
        val none = names(build(QualityPreset.HD_720, cookieFile = null, userAgent = null))
        assertFalse(none.contains("--cookies"))
        assertFalse(none.contains("--user-agent"))
        val blank = names(build(QualityPreset.HD_720, cookieFile = "", userAgent = "   "))
        assertFalse(blank.contains("--cookies"))
        assertFalse(blank.contains("--user-agent"))
    }

    @Test
    fun theValuesPassThroughUnchanged() {
        val options = build(QualityPreset.HD_720)
        assertEquals(template, valueOf(options, "-o"))
        assertEquals(cookies, valueOf(options, "--cookies"))
        assertEquals(agent, valueOf(options, "--user-agent"))
        assertEquals(QualityPreset.HD_720.formatSelector, valueOf(options, "-f"))
        assertEquals(QualityPreset.HD_720.sortOrder, valueOf(options, "-S"))
    }

    @Test
    fun theLogLineNamesPathsCookiesAndTheUserAgentInsteadOfPrintingThem() {
        val line = DownloadOptions.describe(build(QualityPreset.HD_720))
        assertFalse(line, line.contains("/data/user"))
        assertFalse(line, line.contains("Mozilla"))
        assertFalse(line, line.contains("yt-session-cookies"))
    }

    @Test
    fun noPresetLimitsTheHeightInTheFormatSelector() {
        // A Short is 1080 wide and 1920 high; "[height<=720]" would turn its 720p version down and give 360p.
        QualityPreset.values().forEach { assertFalse(it.name, it.formatSelector.contains("height")) }
    }

    @Test
    fun theSizeOfAVideoPresetIsChosenByTheSortOrderAlone() {
        val sizes = mapOf(QualityPreset.HD_1080 to 1080, QualityPreset.HD_720 to 720, QualityPreset.SD_360 to 360)
        sizes.forEach { (preset, size) ->
            assertTrue(preset.name, valueOf(build(preset), "-S")!!.startsWith("res:$size,"))
        }
        assertEquals(1, sizes.keys.map { it.formatSelector }.toSet().size)
    }

    @Test
    fun nothingTurnsCertificateCheckingOff() {
        QualityPreset.values().forEach { preset ->
            names(build(preset)).forEach { name ->
                assertFalse("${preset.name} $name", name.contains("check-certificate", ignoreCase = true))
            }
        }
    }

    @Test
    fun noOptionCarriesAnAddressOrBeginsWithTheWrongKindOfText() {
        QualityPreset.values().forEach { preset ->
            build(preset).forEach { option ->
                assertTrue(option.name, option.name.startsWith("-"))
                assertFalse(option.name, option.name.startsWith("http"))
                assertFalse("${option.name} value", option.value.orEmpty().startsWith("http"))
            }
        }
    }

    @Test
    fun aFlagHasNoValueAndPrintsAsItsName() {
        assertEquals("--no-playlist", DownloadOptions.describe(listOf(YtDlpOption("--no-playlist"))))
        assertEquals("", DownloadOptions.describe(emptyList()))
    }
}
