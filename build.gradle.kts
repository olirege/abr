plugins {
    kotlin("jvm") version "2.1.21"
    kotlin("plugin.serialization") version "2.1.21"
    application
    id("com.gradleup.shadow") version "8.3.6"
}

group = "dev.abr"
version = "0.1.0"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

application {
    mainClass.set("dev.abr.MainKt")
    applicationName = "abr"
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.4")
    testImplementation("com.networknt:json-schema-validator:1.5.6")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
    }
    // Fixture integration tests invoke real Android Gradle builds.
    maxParallelForks = 1
    systemProperty("abr.repoRoot", rootProject.projectDir.absolutePath)
    environment("ABR_REPO_ROOT", rootProject.projectDir.absolutePath)
}

tasks.named<Jar>("jar") {
    manifest {
        attributes["Implementation-Title"] = "abr"
        attributes["Implementation-Version"] = project.version
    }
}

tasks.shadowJar {
    archiveBaseName.set("abr")
    archiveClassifier.set("all")
    archiveVersion.set(project.version.toString())
    manifest {
        attributes["Main-Class"] = "dev.abr.MainKt"
        attributes["Implementation-Title"] = "abr"
        attributes["Implementation-Version"] = project.version
    }
    mergeServiceFiles()
}

tasks.register<Copy>("dist") {
    group = "distribution"
    description = "Build the fat jar and copy it next to the abr launcher."
    dependsOn(tasks.shadowJar)
    from(tasks.shadowJar)
    from("scripts/abr")
    into(layout.buildDirectory.dir("dist"))
    rename { name -> if (name.endsWith(".jar")) "abr.jar" else name }
    filesMatching("abr") {
        filePermissions {
            unix("rwxr-xr-x")
        }
    }
}
