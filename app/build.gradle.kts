import java.io.File
import java.net.URL
import java.util.zip.ZipInputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Offline wake-word model is downloaded at build time into this folder (see fetchWakeModel below)
val wakeAssetsDir = layout.buildDirectory.dir("wake/assets")

android {
    namespace = "com.nova.agent"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.nova.agent"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.3.0"
        // Vosk native libs: phones are arm; drops x86 to keep the APK small
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }
    buildTypes {
        // Not debuggable: blocks adb run-as / debugger access to Nova's private data
        debug { isDebuggable = false }
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    sourceSets { getByName("main") { assets.srcDir(wakeAssetsDir) } }
    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation(platform("androidx.compose:compose-bom:2024.06.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-service:2.8.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
}

// Offline wake-word model (Vosk small English, ~40 MB) is downloaded at build time and bundled into the APK.
val fetchWakeModel by tasks.registering {
    val out = wakeAssetsDir
    outputs.dir(out)
    onlyIf {
        !file("src/main/assets/model-en-us/am/final.mdl").exists() &&
            !out.get().file("model-en-us/am/final.mdl").asFile.exists()
    }
    doLast {
        val dest = out.get().asFile
        dest.deleteRecursively()
        File(dest, "model-en-us").mkdirs()
        val root = File(dest, "model-en-us").canonicalFile
        URL("https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip").openStream().buffered().use { raw ->
            ZipInputStream(raw).use { zin ->
                var e = zin.nextEntry
                while (e != null) {
                    val rel = e.name.substringAfter("/", "")
                    if (rel.isNotEmpty()) {
                        val f = File(root, rel).canonicalFile
                        if (!f.path.startsWith(root.path + File.separator)) throw GradleException("Bad zip entry: ${e.name}")
                        if (e.isDirectory) f.mkdirs() else { f.parentFile.mkdirs(); f.outputStream().use { zin.copyTo(it) } }
                    }
                    e = zin.nextEntry
                }
            }
        }
        if (!File(root, "am/final.mdl").exists()) throw GradleException("Wake-word model download incomplete")
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(fetchWakeModel) }
