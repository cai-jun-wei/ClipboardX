plugins {
    id("org.jetbrains.kotlin.jvm")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // Argon2id + ChaCha20-Poly1305 for desktop-compatible .cbx archives
    api("org.bouncycastle:bcprov-jdk18on:1.79")
    // Streaming JSON (works the same on Android and the JVM test runner)
    api("com.google.code.gson:gson:2.11.0")
    // Hanzi -> pinyin for search (full spelling + initials, like the desktop `pinyin` crate)
    api("com.belerweb:pinyin4j:2.5.1")

    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    useJUnit()
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// `./gradlew :core:test -Pcbx.writeFixtures=true` rewrites the Android-made .cbx fixtures
// that crates/clipboardx-core/tests/android_cbx_interop.rs imports on the desktop side.
tasks.test {
    if (project.hasProperty("cbx.writeFixtures")) {
        systemProperty("cbx.fixtureDir", "$projectDir/src/test/resources/cbx")
        outputs.upToDateWhen { false }
    }
}
