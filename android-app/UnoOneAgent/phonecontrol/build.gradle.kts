plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.unoone.agent.phonecontrol"
    compileSdk = 35

    defaultConfig {
        minSdk = 28
        targetSdk = 35
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.9.0")
    implementation(project(":accessibilitycontrol"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    
    // Bundled, fully offline English + Hindi OCR. The Devanagari recognizer supports both Latin
    // and Devanagari scripts, so one model covers the two production languages without downloads.
    implementation("com.google.mlkit:text-recognition-devanagari:16.0.1")

    // Android-compatible PDFBox fork for fully offline AcroForm inspection and save-as-copy.
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") {
        // PDF signing/encryption is outside DocumentFillEngine's contract. Keeping the optional
        // Bouncy Castle stack would also package its trust-all TLS helper, which Android lint
        // correctly rejects. AcroForm inspection/filling does not require these modules.
        exclude(group = "org.bouncycastle", module = "bcprov-jdk15to18")
        exclude(group = "org.bouncycastle", module = "bcpkix-jdk15to18")
        exclude(group = "org.bouncycastle", module = "bcutil-jdk15to18")
    }

    // CameraX for the camera text-reader preview
    // 1.4.2 replaces the old 4-KiB-only image-processing JNI; APK ELF checks enforce 16-KiB alignment.
    val cameraVersion = "1.4.2"
    implementation("androidx.camera:camera-core:$cameraVersion")
    implementation("androidx.camera:camera-camera2:$cameraVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraVersion")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12")
}
