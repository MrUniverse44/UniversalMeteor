import groovy.json.JsonSlurper
import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    java
    id("org.jetbrains.intellij.platform") version "2.20.1"
}
group = "me.blueslime.meteor"
version = "0.4.0"

// Each distribution targets the exact tested SDK. In particular, don't advertise
// compatibility with every 261–263 build merely by widening the descriptor.
val ideaHome = file(providers.gradleProperty("ideaHome").orNull
    ?: error("Pass -PideaHome=<IntelliJ IDEA installation>."))
val productInfo = listOf(
    ideaHome.resolve("product-info.json"),
    ideaHome.resolve("Resources/product-info.json"),
    ideaHome.resolve("Contents/Resources/product-info.json")
).firstOrNull { it.isFile } ?: error("No IntelliJ product-info.json found under ${ideaHome}.")
val product = JsonSlurper().parse(productInfo) as Map<*, *>
val supportedBuilds = mapOf("261.27258.209" to "2026.1.5.3", "263.9005.84" to "2026.3.2")
val ideaBuild = product["buildNumber"] as? String ?: error("No SDK build number.")
require(product["productCode"] == "IU" && supportedBuilds[ideaBuild] == product["version"]) {
    "Unsupported SDK: ${product["productCode"]} ${product["version"]} (${ideaBuild}). " +
        "Use one of ${supportedBuilds}."
}

repositories {
    mavenCentral()
    intellijPlatform { defaultRepositories() }
}
dependencies {
    intellijPlatform {
        // Use the exact installed IDE to avoid guessing a compatible SDK/build artifact.
        local(ideaHome.absolutePath)
        bundledPlugin("com.intellij.java")
        testFramework(TestFrameworkType.Platform)
        testFramework(TestFrameworkType.Plugin.Java)
    }
    testImplementation("junit:junit:4.13.2")
}
java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(25)) }
}
sourceSets.main {
    java.srcDir("../../../data/storage/storage-javac/src/main/java")
    java.srcDir("../../../foundation/container/container-processor/src/main/java")
    java.include("me/blueslime/meteor/ide/intellij/**", "me/blueslime/meteor/storage/javac/model/**",
        "me/blueslime/meteor/container/processor/model/**")
}
tasks.withType<JavaCompile>().configureEach {
    options.release.set(25)
}
intellijPlatform {
    pluginConfiguration {
        ideaVersion {
            sinceBuild.set(ideaBuild)
            untilBuild.set(ideaBuild)
        }
    }
}

// Keep distributions for distinct IDE builds separate in the output directory.
tasks.named<Zip>("buildPlugin") {
    archiveFileName.set("Meteor-IntelliJ-${project.version}-${ideaBuild}.zip")
}
