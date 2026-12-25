import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The key of public versions is kept outside this project. Never add it here.
val keyFile = file((findProperty("ledge.key") as String?) ?: "../../ledge-android-key/key.properties")
val key = Properties().apply { if (keyFile.exists()) keyFile.inputStream().use(::load) }

android {
    namespace = "ledge.app"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "37.0.0"
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "io.github.kgp_wtf.ledge"
        minSdk = 28
        targetSdk = 36
        versionCode = 4
        versionName = "1.0.0"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    signingConfigs {
        if (keyFile.exists()) create("ledge") {
            storeFile = keyFile.resolveSibling(key.getProperty("file"))
            storePassword = key.getProperty("password")
            keyAlias = key.getProperty("alias")
            keyPassword = key.getProperty("password")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without the key, a build can be tried but can't update Ledge.
            signingConfig = signingConfigs.findByName("ledge") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures { compose = true }
    packaging { resources.excludes += listOf("META-INF/*.version", "META-INF/{AL2.0,LGPL2.1}", "kotlin/**", "DebugProbesKt.bin") }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all {
                // -Pledge.core=C:/path/ledge_core.dll lets tests on a PC use the real Rust code.
                (project.findProperty("ledge.core") as String?)?.let { path ->
                    it.systemProperty("ledge.core", path)
                    it.inputs.file(path)
                }
                it.systemProperty("ledge.shots", layout.buildDirectory.dir("shots").get().asFile.path)
                it.systemProperty("robolectric.graphicsMode", "NATIVE")
                // Draw as a phone does, so blur shows up in the pictures.
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                it.maxHeapSize = "2g"
                it.maxParallelForks = 3
                it.jvmArgs("--enable-native-access=ALL-UNNAMED", "-XX:+EnableDynamicAgentLoading")
            }
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.core:core-ktx:1.20.0")

    testImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("junit:junit:4.13.2")
}
