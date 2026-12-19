import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// gradle.properties holds one line, "cleantube.milestone=mNN", that changes with every milestone zip. It becomes part
// of the version name, so the installed build can be told apart in Settings > Apps.
val milestone = providers.gradleProperty("cleantube.milestone").getOrElse("dev")

// UI preview zips (cleantube-uiNN) set cleantube.uiPreview=true. Their debug build then installs as its own app, so it never
// replaces a milestone test build and never touches its downloads.
val uiPreview = providers.gradleProperty("cleantube.uiPreview").getOrElse("false").toBoolean()

// Release signing comes from keystore.properties (not committed, see README.md) or, in CI, from environment variables.
val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

fun signingValue(property: String, environment: String): String? =
    (keystoreProps.getProperty(property) ?: System.getenv(environment))?.takeIf { it.isNotBlank() }

android {
    namespace = "com.example.cleantube"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.cleantube"
        minSdk = 24
        targetSdk = 35
        // Every milestone build keeps this version code, so any build installs over any other without an uninstall.
        versionCode = 8
        versionName = "1.9.0-$milestone"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // yt-dlp, Python and FFmpeg run as executables, so the native libraries must be extracted to disk.
    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }

    signingConfigs {
        create("release") {
            val storePath = signingValue("storeFile", "KEYSTORE_PATH")
            if (storePath != null) {
                storeFile = rootProject.file(storePath)
                storePassword = signingValue("storePassword", "KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // A different application ID lets a debug build sit beside the installed release build, with its own
            // sign-in, library and downloads.
            applicationIdSuffix = if (uiPreview) ".debug.ui" else ".debug"
            versionNameSuffix = "-debug"
            manifestPlaceholders["appLabel"] = if (uiPreview) "CleanTube UI" else "CleanTube debug"
        }
        release {
            manifestPlaceholders["appLabel"] = "CleanTube"
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

// Stop a release build with a clear message when no signing key is configured.
val releaseSigning = android.signingConfigs.getByName("release")
tasks.configureEach {
    if (name == "validateSigningRelease") {
        doFirst {
            if (releaseSigning.storeFile == null) {
                throw GradleException(
                    "Release signing is not configured. Create keystore.properties (see README.md) " +
                        "or set KEYSTORE_PATH, KEYSTORE_PASSWORD, KEY_ALIAS and KEY_PASSWORD."
                )
            }
        }
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
