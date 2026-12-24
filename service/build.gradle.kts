plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    application
}

dependencies {
    implementation(project(":core"))

    implementation(libs.bundles.ktor.server)
    implementation(libs.bundles.exposed)
    implementation(libs.flyway.core)
    runtimeOnly(libs.flyway.postgresql)
    implementation(libs.hikari)
    implementation(libs.postgres.driver)
    implementation(libs.koin.ktor)
    implementation(libs.logback)
    implementation(libs.snakeyaml)
    implementation(libs.pdfbox)
    implementation(libs.metadata.extractor)
    implementation(libs.tesseract)
    // The program itself lies in these: for the servers and GitHub (Linux) and for this computer (Windows), 19 MB together.
    for (platform in listOf("linux-x86_64", "windows-x86_64")) {
        for (library in listOf(libs.tesseract, libs.leptonica, libs.javacpp)) {
            runtimeOnly(library) { artifact { classifier = platform } }
        }
    }
    implementation(libs.bouncycastle)
    implementation(libs.anthropic)
    runtimeOnly(libs.swagger.ui)

    testImplementation(project(":devdb"))
    testImplementation(libs.bundles.kotest)
    testImplementation(libs.mockk)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.ktor.client.content.negotiation)
    testImplementation(libs.ktor.client.websockets)
    testImplementation(libs.schema.validator)
    testImplementation(libs.exposed.migration.jdbc)
}

application {
    applicationName = "masroof"
    mainClass = "masroof.service.MainKt"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}

// ./gradlew :service:run works in the repository folder, so that .env values and ./.files mean the same everywhere.
tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
}

tasks.named<ProcessResources>("processResources") {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("version.properties") {
        expand("version" to version)
    }
}
