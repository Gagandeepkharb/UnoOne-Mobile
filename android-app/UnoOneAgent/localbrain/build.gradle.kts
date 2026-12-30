plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.unoone.agent.localbrain"
    compileSdk = 35
    ndkVersion = "27.2.12479018"
    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" }
    }
    sourceSets.getByName("main").resources.srcDir("src/main/cpp/licenses")

    defaultConfig {
        minSdk = 28
        targetSdk = 35
        ndk { abiFilters += "arm64-v8a" }
        consumerProguardFiles("src/main/cpp/owl-consumer-rules.pro")
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
                targets += listOf("unoone_owl", "unoone_llama_backend", "mtmd", "llama", "ggml", "ggml-base", "ggml-cpu")
            }
        }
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
    implementation(project(":observability"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")

    // LiteRT-LM for Gemma 4 E2B on-device inference with manual, safety-gated tool calling.
    // (Owner decision 2026-10-24: E4B/Qwen/LFM runtimes removed; LiteRT-LM remains the E2B lane.)
    // The brain runtime. 0.13.1 is the version verified on the owner's phone and stays the default.
    // To try a newer runtime WITHOUT editing files:  ./gradlew :app:assembleDebug -Punoone.litertlm=0.16.1
    // Checked in the build sandbox on 2026-11-16: 0.16.1 is the newest version that builds with this project's
    // Kotlin 2.2 (0.17 and later are built with Kotlin 2.4 and need the whole project's Kotlin upgraded first).
    // With 0.16.1 the code compiles and the JVM tests pass; it has NEVER been run on a phone.
    implementation("com.google.ai.edge.litertlm:litertlm-android:" + ((findProperty("unoone.litertlm") as String?) ?: "0.13.1"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12")
}