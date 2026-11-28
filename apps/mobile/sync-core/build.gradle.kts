import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

// Pure Kotlin/JVM: the sync logic that can be wrong in subtle ways, tested on the laptop with only a JDK
// (SPEC-M020, AC-M002-3). The Android module compiles these same sources (modules/hishaab-sync/android).
plugins {
    kotlin("jvm") version "2.2.21"
}

kotlin {
    compilerOptions {
        // The app compiles these sources with Expo's Kotlin (2.2.x) for Android: keep the same language.
        languageVersion.set(KotlinVersion.KOTLIN_2_2)
        apiVersion.set(KotlinVersion.KOTLIN_2_2)
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

// Keep these versions in step with modules/hishaab-sync/android/build.gradle, which compiles the same sources.
dependencies {
    implementation("com.cronutils:cron-utils:9.2.1")

    // 1.9.x is the line built for Kotlin 2.2 (newer lines carry metadata the 2.2 compiler may reject).
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testImplementation(platform("org.junit:junit-bom:6.1.3"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Shared contract vectors are read straight from the backend's test resources, never copied
// into this project (SPEC-M020 task 1). They land on the test classpath as /contract/*.json.
tasks.processTestResources {
    from(rootDir.resolve("../../../hishaab-backend/src/test/resources")) {
        include("contract/*.json")
    }
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
