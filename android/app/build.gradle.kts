import java.net.URI
import java.security.MessageDigest
import java.util.HexFormat

plugins { id("com.android.application"); id("org.jetbrains.kotlin.android"); id("org.jetbrains.kotlin.plugin.compose") }

// Keep the extractor current independently of the Android runtime that executes it.
val ytDlpVersion = "2026.11.23"
val ytDlpSha256 = "e8665ed64d6b9172773e812f891fb707a0cb1ee8d9ef4fc1acb00cabee4c5256"
val extractorResources = layout.buildDirectory.dir("generated/yt-dlp/res")
val tvBuild = providers.gradleProperty("tvBuild").map(String::toBoolean).getOrElse(false)
val syncExtractor by tasks.registering {
    val output = extractorResources.map { it.file("raw/ytdlp") }
    inputs.property("version", ytDlpVersion)
    inputs.property("sha256", ytDlpSha256)
    outputs.file(output)
    doLast {
        val connection = URI("https://github.com/yt-dlp/yt-dlp/releases/download/$ytDlpVersion/yt-dlp")
            .toURL().openConnection().apply { connectTimeout = 20_000; readTimeout = 30_000 }
        val payload = connection.getInputStream().use { it.readNBytes(8_000_001) }
        val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload))
        check(digest == ytDlpSha256) { "yt-dlp release checksum did not match." }
        output.get().asFile.apply { parentFile.mkdirs(); writeBytes(payload) }
    }
}
android {
    namespace = "de.oabos.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "de.oabos.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 25
        versionName = "0.5.2"
        buildConfigField("boolean", "TV_BUILD", tvBuild.toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    val releaseSigning = signingConfigs.create("release") {
        // Debug builds (including pull requests) do not need release credentials.
        // Release signing still requires the keystore and password below.
        val password = file("signing/oabos-release.password")
            .takeIf { it.isFile }?.readText()?.trim().orEmpty()
        storeFile = file("signing/oabos-release.p12")
        storeType = "PKCS12"
        storePassword = password
        keyAlias = "oabos-release"
        keyPassword = password
    }
    buildTypes {
        getByName("release") {
            ndk {
                abiFilters += if (tvBuild) setOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64") else setOf("arm64-v8a")
            }
            signingConfig = releaseSigning
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    packaging { jniLibs { useLegacyPackaging = true } }
    sourceSets.getByName("main").res.srcDir(extractorResources)
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
tasks.named("preBuild").configure { dependsOn(syncExtractor) }
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.4")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-svg:2.7.0")
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
