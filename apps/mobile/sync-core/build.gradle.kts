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
    // Device API client (SPEC-M022). 4.x like React Native (which pins 4.9.2 with okhttp-urlconnection);
    // OkHttp 5 would override RN's copy for the whole app.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Reads filter-rules.json (JsonElement only, no compiler plugin). 1.9.x is the line built for
    // Kotlin 2.2 (newer lines carry metadata the 2.2 compiler may reject).
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")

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
    // The backend classifier rules, for FilterRulesDriftTest (SPEC §4.3). Lands as /classify/*.yml.
    from(rootDir.resolve("../../../hishaab-backend/src/main/resources")) {
        include("classify/*.yml")
    }
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
