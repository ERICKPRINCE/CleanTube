package com.example.cleantube

// Plain data types shared by the repository, the services and the screens. Keep this file free of Android
// imports: it lets JVM unit tests (and the checks that run without the Android SDK) use these types.

enum class QualityPreset(
    val label: String,
    val formatSelector: String,
    val sortOrder: String,
    val isAudioOnly: Boolean
) {
    // The picture size is chosen by the sort order alone (res is the smaller side of the picture, so a vertical Short gets
    // its 720p version); the format selector has no height limit, which would read a Short's 1920 as too tall.
    HD_1080("1080p Full HD (MP4)", VIDEO_FORMAT, "res:1080,vcodec:h264,acodec:m4a", false),
    HD_720("720p HD (MP4)", VIDEO_FORMAT, "res:720,vcodec:h264,acodec:m4a", false),
    SD_360("360p Data Saver (MP4)", VIDEO_FORMAT, "res:360,vcodec:h264,acodec:m4a", false),
    AUDIO("Audio Only (M4A)", "ba[ext=m4a]/ba", "abr,acodec:m4a", true)
}

private const val VIDEO_FORMAT = "bv*+ba[ext=m4a]/b"

data class OfflineItem(
    val id: String,
    var title: String,
    var channel: String,
    var sourceUrl: String,
    var formatLabel: String,
    var presetName: String,
    var fileName: String,
    var isAudioOnly: Boolean,
    var isCompleted: Boolean,
    var status: String,
    var errorReason: String? = null,
    var actualResolution: String? = null,
    var actualSizeMb: String? = null,
    var progressPercent: Int? = null,
    var downloadedBytes: Long? = null,
    var totalBytes: Long? = null
)
