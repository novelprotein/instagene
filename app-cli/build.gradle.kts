import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JvmVendorSpec

plugins {
    id("buildsrc.convention.kotlin-jvm")
    application
    alias(libs.plugins.graalvmNative)
}

val nativeImageJavaLauncher = javaToolchains.launcherFor {
    languageVersion.set(JavaLanguageVersion.of(21))
    vendor.set(JvmVendorSpec.GRAAL_VM)
}
val graalVmHome = providers.environmentVariable("GRAALVM_HOME")

graalvmNative {
    metadataRepository {
        enabled.set(false)
    }
    binaries {
        named("main") {
            if (!graalVmHome.isPresent) {
                javaLauncher.set(nativeImageJavaLauncher)
            }
            mainClass.set("org.instagene.app.cli.CliMainKt")
            imageName.set("instagene")
            buildArgs.addAll(
                "-H:+ReportExceptionStackTraces",
                "--no-fallback",
                "-march=compatibility",
                "--initialize-at-build-time",
            )
        }
    }
}

application {
    mainClass.set("org.instagene.app.cli.CliMainKt")
}

distributions {
    main {
        distributionBaseName = "instagene-cli"
    }
}

dependencies {
    implementation(project(":engine"))
    implementation(libs.kotlinxSerialization)
}

tasks.register<JavaExec>("runCli") {
    group = "application"
    description = "Runs the command-line front-end directly."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.instagene.app.cli.CliMainKt")
}

tasks.register<JavaExec>("bench") {
    group = "application"
    description = "Run performance benchmarks. Usage: python scripts/gradle.py :app-cli:bench [-Pinput=sequence.fa]"
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.instagene.app.cli.CliMainKt")
    val input = providers.gradleProperty("input").orNull
    args = if (input.isNullOrBlank()) listOf("bench") else listOf("bench", input)
}
