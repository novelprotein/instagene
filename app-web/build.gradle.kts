plugins {
    id("buildsrc.convention.kotlin-jvm")
    alias(libs.plugins.kotlinPluginSerialization)
}

dependencies {
    implementation(project(":engine"))
    implementation(libs.kotlinxSerialization)
}

// Share the canonical artwork without a GUI runtime dependency or a second source image.
tasks.processResources {
    from(rootProject.layout.projectDirectory.file("app-gui/src/native-package/icons/logo.png")) {
        into("web")
    }
}

tasks.register<JavaExec>("runWeb") {
    group = "application"
    description = "Runs the web front-end directly."
    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("org.instagene.app.web.WebMainKt")
}
