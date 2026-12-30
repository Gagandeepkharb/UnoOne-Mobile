pluginManagement {
    // LiteRT-LM 0.13.1 publishes Kotlin 2.3 metadata (verified in its actual classes).
    // Override AGP's embedded shrinker using the R8 project's documented mechanism.
    // Keep AGP/Kotlin/Gradle and all inference backend pins unchanged.
    buildscript {
        repositories { google(); mavenCentral() }
        dependencies { classpath("com.android.tools:r8:8.13.19") }
    }
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
        maven { url = uri("https://k2-fsa.github.io/sherpa/onnx/android/") }
    }
}

rootProject.name = "UnoOneAgent"

include(
    ":app",
    ":core",
    ":storage",
    ":modelmanager",
    ":languagepacks",
    ":localbrain",
    ":voice",
    ":agentrouter",
    ":safetyguard",
    ":phonecontrol",
    ":memory",
    ":skills",
    ":observability",
    ":accessibilitycontrol",
    ":vault"
)
