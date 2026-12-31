plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

// Microphone and speech, with what Android already has on the device.
android {
    namespace = "io.github.hebertporto.milo.voice"
    compileSdk = 36
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":eyes"))
    implementation(project(":conversation"))
    implementation(libs.coroutines.android)
    implementation(libs.onnx)
    testImplementation(libs.junit)
    // The same version, for the computer: tests the real "Hey Milo", without the phone.
    testImplementation(libs.onnx.computer)
    testImplementation(libs.robolectric)
}
