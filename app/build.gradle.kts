import java.util.Properties

plugins {
    id("com.android.application")
}

// Persistent signing key in the project's .local/ (never the default debug
// keystore, which is regenerated when the build machine is replaced).
val signingPropsFile = rootProject.file(".local/signing.properties")
val signingProps = Properties().apply {
    if (signingPropsFile.exists()) signingPropsFile.inputStream().use { load(it) }
}
val hasPersistentSigning = signingPropsFile.exists() &&
    rootProject.file(".local/amateur.keystore").exists()

android {
    namespace = "com.taigashinohara.amateurmusic"
    // 安定版の最新は Android 17 の SDK 37.2。targetSdk は API 37
    // （37.2 は同じ API 37 のマイナー更新で、対象SDKの挙動変更は無い）。
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "com.taigashinohara.amateurmusic"
        minSdk = 26
        targetSdk = 37
        versionCode = 18
        versionName = "0.15.3"
    }

    signingConfigs {
        if (hasPersistentSigning) {
            create("persistent") {
                storeFile = rootProject.file(".local/amateur.keystore")
                storePassword = signingProps.getProperty("storePassword")
                keyAlias = signingProps.getProperty("keyAlias")
                keyPassword = signingProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            if (hasPersistentSigning) signingConfig = signingConfigs.getByName("persistent")
        }
        release {
            isMinifyEnabled = false
            if (hasPersistentSigning) signingConfig = signingConfigs.getByName("persistent")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // 組み込み Kotlin の jvmTarget は compileOptions に揃う。
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.activity:activity-ktx:1.13.0")
    // Shelf / inbox / sheet lists: RecyclerView + DiffUtil (v0.12.0).
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // Local-only library storage (SPEC_v1: 端末内のみ).
    // Playback: Media3 ExoPlayer + MediaSession (background, lock screen).
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-session:1.11.1")
    implementation("androidx.media3:media3-common:1.11.1")

    testImplementation("junit:junit:4.13.2")
    // Pre-delivery UI verification on the JVM (no emulator in the build VM).
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.82.0")
}

tasks.withType<Test>().configureEach {
    jvmArgs("-Djava.net.preferIPv4Stack=true")
    maxHeapSize = "1536m"
    // Robolectric extracts its native runtime (hundreds of MB) into
    // java.io.tmpdir; /tmp is a 512MB tmpfs in this VM and fills up mid-run
    // ("No space left on device" -> UnsatisfiedLinkError). Use the project's
    // disk-backed tmp instead (see ~/workspace/tools/ANDROID_BUILD_NOTES.md).
    // AMATEUR_ROBOLECTRIC_ONLINE=1 (CI / any machine with normal network):
    // keep the default tmpdir and let Robolectric download android-all from
    // Maven Central. Unset (the author's VM): disk-backed tmp + offline jars.
    val robolectricOnline = System.getenv("AMATEUR_ROBOLECTRIC_ONLINE") == "1"
    if (!robolectricOnline) {
        val diskTmp = rootProject.file(".local/tmp")
        doFirst { diskTmp.mkdirs() }
        systemProperty("java.io.tmpdir", diskTmp.absolutePath)
        // Robolectric resolves its android-all runtime at test time; the test
        // JVM has no usable network here, so use the pre-downloaded jars.
        systemProperty("robolectric.offline", "true")
        systemProperty(
            "robolectric.dependency.dir",
            rootProject.file(".local/robolectric-deps").absolutePath,
        )
    }
    systemProperty("user.timezone", "Asia/Tokyo")
    val record = System.getenv("ROBORAZZI_RECORD") == "1"
    systemProperty("roborazzi.test.record", record.toString())
    systemProperty("roborazzi.test.verify", (!record).toString())
}
