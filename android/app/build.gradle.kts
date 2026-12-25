plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.github.takahirom.roborazzi")
}

// A release build gets its version from the tag, v1.2.3, and its key from the environment. See docs/RELEASING.md.
val versionText = (System.getenv("DOTBOOK_VERSION") ?: "0.0.1").removePrefix("v")
val (major, minor, patch) = versionText.substringBefore('-').split('.').map { it.toInt() }
val keyFile: String? = System.getenv("DOTBOOK_KEYSTORE")

android {
    namespace = "dotbook.app"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "io.github.trevorswanson.dotbook"
        minSdk = 26
        targetSdk = 37
        versionCode = major * 1_000_000 + minor * 1_000 + patch
        versionName = versionText
    }
    signingConfigs {
        if (keyFile != null) create("release") {
            storeFile = file(keyFile)
            storePassword = System.getenv("DOTBOOK_KEYSTORE_PASSWORD")
            keyAlias = "dotbook"
            keyPassword = System.getenv("DOTBOOK_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true; buildConfig = true }
    testOptions.unitTests.isIncludeAndroidResources = true
    lint { warningsAsErrors = true; disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion", "OldTargetApi") }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.work:work-runtime:2.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.84.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.84.0")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

tasks.withType<Test>().configureEach {
    inputs.files(rootProject.file("../build/dotbook")).withPropertyName("server").optional()
    maxHeapSize = "2g"
    // Always draw the screens, so that there are pictures to look at.
    systemProperty("roborazzi.test.record", "true")
    System.getProperty("robolectric.dependency.repo.url")?.let { systemProperty("robolectric.dependency.repo.url", it) }
}
