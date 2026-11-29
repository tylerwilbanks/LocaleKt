plugins {
    kotlin("jvm")
    `java-gradle-plugin`
    `maven-publish`
}

group = rootProject.group
version = rootProject.version

repositories { mavenCentral() }
kotlin { jvmToolchain(17) }

val functionalTestPlugins by configurations.creating

dependencies {
    compileOnly("org.jetbrains.kotlin:kotlin-gradle-plugin-api:2.4.21")
    compileOnly("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.4.21")
    testImplementation(kotlin("test-junit"))
    testImplementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.4.21")
    functionalTestPlugins("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
}

tasks.pluginUnderTestMetadata { pluginClasspath.from(functionalTestPlugins) }

gradlePlugin {
    plugins {
        create("localeKt") {
            id = "com.minutesock.localekt"
            implementationClass = "com.minutesock.localekt.gradle.LocaleKtPlugin"
            displayName = "LocaleKt resource factories"
            description = "Generate named resource factories from LocaleKt enum templates"
        }
    }
}

publishing {
    publications.withType<MavenPublication>().configureEach {
        if (name == "pluginMaven") artifactId = "localekt-gradle-plugin"
    }
}

java { withSourcesJar() }

tasks.test {
    dependsOn(rootProject.tasks.named("jvmJar"))
    val runtimeJar = rootProject.tasks.named<Jar>("jvmJar").flatMap { it.archiveFile }
    inputs.file(runtimeJar)
    systemProperty("localekt.runtimeJar", runtimeJar.get().asFile.absolutePath)
    systemProperty("localekt.kotlinVersion", "2.4.21")
    maxHeapSize = "768m"
}

tasks.withType<org.gradle.api.publish.maven.tasks.PublishToMavenLocal>().configureEach {
    dependsOn(tasks.named("check"))
}
