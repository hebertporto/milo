plugins { alias(libs.plugins.kotlin.jvm) }

// Recognition rules in pure Kotlin: no Android or OpenCV, so they can be tested with any clock.
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies { testImplementation(libs.junit) }
