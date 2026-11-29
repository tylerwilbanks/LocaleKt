import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform") version "2.4.21"
    kotlin("jvm") version "2.4.21" apply false
    `maven-publish`
}

group = "com.minutesock"
version = "3"

repositories { mavenCentral() }

kotlin {
    jvmToolchain(17)
    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    sourceSets {
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
        }
        jvmTest.dependencies {
            implementation(kotlin("test-junit"))
        }
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        artifactId = when (name) {
            "kotlinMultiplatform" -> "localekt"
            else -> "localekt-${name.lowercase()}"
        }
        pom {
            name.set("LocaleKt")
            description.set("Kotlin Multiplatform localization with typed languages, templates, and catalogs")
        }
    }
}

tasks.withType<org.gradle.api.publish.maven.tasks.PublishToMavenLocal>().configureEach {
    dependsOn(tasks.named("check"))
}

tasks.named("check") { dependsOn(":gradle-plugin:check") }
tasks.named("publishToMavenLocal") { dependsOn(":gradle-plugin:publishToMavenLocal") }
