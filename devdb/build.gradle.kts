plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

dependencies {
    api(libs.embedded.postgres)
    implementation(platform(libs.embedded.postgres.binaries.bom))
    runtimeOnly(libs.logback)
}

application {
    mainClass = "masroof.devdb.MainKt"
    applicationDefaultJvmArgs = listOf("-Xmx64m", "-XX:+UseSerialGC", "--enable-native-access=ALL-UNNAMED")
}

// ./gradlew :devdb:run starts PostgreSQL on port 55017 and keeps its data in .pgdata of the repository.
tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
    standardInput = System.`in`
}
