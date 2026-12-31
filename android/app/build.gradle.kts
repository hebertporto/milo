import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

// Fixed key, outside the repository. Without it, the machine's debug key is used.
val signing = Properties().apply {
    val file = rootProject.file("signing.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "io.github.hebertporto.milo"
    compileSdk = 36

    defaultConfig {
        // Another build of your own can sit beside this one: -PmiloApplicationId=com.example.milo
        applicationId = providers.gradleProperty("miloApplicationId").getOrElse("io.github.hebertporto.milo")
        minSdk = 29 // Galaxy S9 on Android 10
        targetSdk = 36
        versionCode = 31
        versionName = "1.0"
        ndk { abiFilters += "arm64-v8a" } // The S9+ and any phone from recent years.
    }

    signingConfigs {
        if (signing.isNotEmpty()) create("milo") {
            storeFile = rootProject.file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("password")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("password")
        }
    }

    buildTypes {
        // Performance is only measured in release: Compose in debug is much slower.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("milo") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Uncompressed, the library would take twice the space in the APK with no gain here.
    packaging { jniLibs { useLegacyPackaging = true } }
    buildFeatures { compose = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

tasks.withType<Test>().configureEach {
    maxHeapSize = "2g"
    for (p in listOf("preview", "photos")) System.getProperty(p)?.let { systemProperty(p, it) }
}

dependencies {
    implementation(project(":eyes"))
    implementation(project(":faces"))
    implementation(project(":conversation"))
    implementation(project(":voice"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.view)
    implementation(libs.opencv)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    // The same OpenCV version, for the computer: tests real recognition, without the phone.
    testImplementation(libs.opencv.computer)
}
