import org.gradle.kotlin.dsl.dependencies

plugins {
    kotlin("jvm") version "2.1.20"
    kotlin("plugin.serialization") version "2.1.20"
    application
    id("com.github.johnrengelman.shadow") version "8.1.1"
}

group = "io.github.footermandev"
version = "1.0.0"

repositories {
    mavenCentral()
}

val jda        = "5.6.1"
dependencies {
    implementation("net.dv8tion:JDA:$jda")

    implementation("io.ktor:ktor-client-core:3.2.2")
    implementation("io.ktor:ktor-client-cio:3.2.2")
    implementation("io.ktor:ktor-client-content-negotiation:3.2.2")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.2.2")

    implementation("io.github.pdvrieze.xmlutil:serialization:0.91.2")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}

application { mainClass.set("io.github.footermandev.mmkb.MainKt")}

tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    archiveClassifier.set("all")
}