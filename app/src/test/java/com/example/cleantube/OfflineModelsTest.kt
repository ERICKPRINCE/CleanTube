package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineModelsTest {
    @Test
    fun everyPresetCanBeFoundAgainByItsName() {
        // The library stores a preset by name (OfflineItem.presetName) and looks it up when a download resumes.
        QualityPreset.values().forEach { assertSame(it, QualityPreset.valueOf(it.name)) }
    }

    @Test
    fun onlyTheAudioPresetIsAudioOnly() {
        assertEquals(listOf(QualityPreset.AUDIO), QualityPreset.values().filter { it.isAudioOnly })
    }

    @Test
    fun presetLabelsAreDistinctSoTheQualityPickerIsUnambiguous() {
        val labels = QualityPreset.values().map { it.label }
        assertEquals(labels.size, labels.toSet().size)
    }

    @Test
    fun aVideoPresetChoosesItsPictureSizeBySortOrderAloneAndNeverByAHeightFilter() {
        // "res" is the smaller side of the picture, so res:720 also finds the 720 x 1280 version of a Short, which
        // a "[height<=720]" filter would have turned down because its height is 1280.
        val sizes = mapOf(
            QualityPreset.HD_1080 to 1080,
            QualityPreset.HD_720 to 720,
            QualityPreset.SD_360 to 360
        )
        sizes.forEach { (preset, size) ->
            assertTrue("${preset.name} sort order", preset.sortOrder.startsWith("res:$size"))
            assertTrue("${preset.name} format selector", !preset.formatSelector.contains("height"))
        }
    }

    @Test
    fun anItemStartsWithoutProgressOrError() {
        val item = OfflineItem(
            id = "1",
            title = "t",
            channel = "",
            sourceUrl = "https://www.youtube.com/watch?v=abc",
            formatLabel = QualityPreset.HD_720.label,
            presetName = QualityPreset.HD_720.name,
            fileName = "1.mp4",
            isAudioOnly = false,
            isCompleted = false,
            status = "QUEUED"
        )
        assertEquals(null, item.errorReason)
        assertEquals(null, item.progressPercent)
        assertEquals(null, item.downloadedBytes)
        assertEquals(null, item.totalBytes)
    }
}
