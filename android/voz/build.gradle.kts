plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

// Microphone and speech, with what Android already has on the device.
android {
    namespace = "br.casa.robo.voz"
    compileSdk = 36
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation(project(":olhos"))
    implementation(project(":conversa"))
    implementation(libs.coroutines.android)
    implementation(libs.onnx)
    testImplementation(libs.junit)
    // The same version, for the computer: tests the real "Hey Milo", without the phone.
    testImplementation(libs.onnx.computador)
    testImplementation(libs.robolectric)
}
