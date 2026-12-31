plugins { alias(libs.plugins.kotlin.jvm) }

// What the robot understands, answers and remembers, in pure Kotlin: no Android, so sentences and dates can be tested without a device.
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies { testImplementation(libs.junit) }
