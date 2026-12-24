import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.spotless)
}

allprojects {
    group = "masroof"
    version = "1.0.0"
}

spotless {
    val ktlintVersion = libs.versions.ktlint.get()
    kotlin {
        target("*/src/**/*.kt")
        ktlint(ktlintVersion)
    }
    kotlinGradle {
        target("*.gradle.kts", "*/*.gradle.kts")
        ktlint(ktlintVersion)
    }
    format("text") {
        target("*.md", "docs/**/*.md", ".github/**/*.yml", "*.yaml", "*/src/**/*.sql", "*/src/**/*.yaml", "gradle/*.toml")
        trimTrailingWhitespace()
        endWithNewline()
    }
}

subprojects {
    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<KotlinJvmProjectExtension> {
            jvmToolchain(25)
            compilerOptions {
                // The compiler is the first linter: a warning stops the build.
                allWarningsAsErrors = true
                freeCompilerArgs.add("-Xjsr305=strict")
            }
        }
    }
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        maxHeapSize = "640m"
        jvmArgs("-XX:+UseSerialGC", "--enable-native-access=ALL-UNNAMED")
        testLogging {
            events("failed")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
        addTestListener(
            object : TestListener {
                override fun beforeSuite(suite: TestDescriptor) = Unit

                override fun beforeTest(testDescriptor: TestDescriptor) = Unit

                override fun afterTest(
                    testDescriptor: TestDescriptor,
                    result: TestResult,
                ) = Unit

                override fun afterSuite(
                    suite: TestDescriptor,
                    result: TestResult,
                ) {
                    if (suite.parent == null) {
                        println("${result.testCount} tests, ${result.failedTestCount} failed, ${result.skippedTestCount} skipped")
                    }
                }
            },
        )
    }
}
