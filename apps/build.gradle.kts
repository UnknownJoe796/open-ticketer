import com.lightningkite.kiteui.KiteUiPluginExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.cocoapods.CocoapodsExtension
import java.nio.file.Files
import java.util.*
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnLockMismatchReport
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootExtension

// KMP currently doesn't disable iOS target and dependency resolution correctly when not on a mac.
// So we work around it on non mac machines with this check
val iosEnabled: Boolean by rootProject.extra

plugins {
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kfc)
    alias(lk.plugins.kiteui)
    alias(libs.plugins.kotlin.js.plain.objects)
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)

    if (System.getProperty("os.name").contains("Mac", ignoreCase = true)) {
        alias(libs.plugins.kotlin.cocoapods)
    }
}

group = "com.lightningkite.lskiteuistarter"
version = "1.0-SNAPSHOT"

repositories {
    maven("https://jitpack.io")
}

kotlin {
    applyDefaultHierarchyTemplate()
    jvm("jvmSsr")
    android {
        // Must match the KiteUI packageName below: the generated Resources.android.kt uses an unqualified R.
        namespace = "com.lightningkite.lskiteuistarter"
        compileSdk = 37
        minSdk = 26
        enableCoreLibraryDesugaring = true
        androidResources { enable = true }
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }
    if (iosEnabled) {
        iosArm64()
        iosSimulatorArm64()
    }
    js {
        binaries.executable()
        browser {
            commonWebpackConfig {
                cssSupport {
                    enabled.set(true)
                }
            }
        }
    }

    sourceSets {
        val commonMain = getByName("commonMain") {
            dependencies {
                api(lk.kiteui.library.asProvider())
                api(lk.kiteui.library.camera)
                api(libs.csv.durable)
                api(lk.lightningserver.core.shared)
                api(lk.lightningserver.typed.shared)
                api(lk.lightningserver.sessions.shared)
                api(lk.lightningserver.client)
                api(project(":shared"))
            }
        }
        val androidMain = getByName("androidMain") {
            dependencies {
                api(libs.firebase.messaging.ktx)
            }
        }
        if (iosEnabled) {
            val iosMain = getByName("iosMain") {
                dependencies {
                }
            }
        }
        val jsMain = getByName("jsMain") {
            dependencies {
                implementation(npm("firebase", "10.7.1"))
            }
        }


        val commonTest = getByName("commonTest") {
            dependencies {
                implementation(kotlin("test"))
            }
        }
    }

    if (iosEnabled) {
        // We have to manually call this because the shortcut isn't available when plugin is not applied and gradle will
        // fail even behind the if check
        (this as ExtensionAware).extensions.configure<CocoapodsExtension>("cocoapods", {
            // Required properties
            // Specify the required Pod version here. Otherwise, the Gradle project version is used.
            version = "1.0"
            summary = "Open Ticketer"
            homepage = "https://ticketer.ivieleague.com"
            ios.deploymentTarget = "15.0"

            // Optional properties
            // Configure the Pod name here instead of changing the Gradle project name
            name = "apps"

            framework {
                baseName = "apps"
                export(project(":shared"))
                export(lk.kiteui.library.asProvider())
                export(lk.lightningserver.client)
            }
        })
    }

    compilerOptions {
        optIn.add("kotlin.time.ExperimentalTime")
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
        optIn.add("com.lightningkite.kiteui.ExperimentalKiteUi")
        freeCompilerArgs.add("-Xcontext-parameters")
    }
}

dependencies {
    coreLibraryDesugaring(libs.desugarJdkLibs)
}

rootProject.plugins.withType<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnPlugin> {
    rootProject.the<YarnRootExtension>().yarnLockMismatchReportProperty =
        YarnLockMismatchReport.WARNING
    rootProject.the<YarnRootExtension>().reportNewYarnLockProperty = true
    rootProject.the<YarnRootExtension>().yarnLockAutoReplaceProperty = true
}

configure<KiteUiPluginExtension> {
    this.packageName = "com.lightningkite.lskiteuistarter"
    this.iosProjectRoot = project.file("../apps-ios/app")
}

// Create symlink for Kotlin/JS source maps to resolve correctly
// Source maps reference paths like ../../../../../../src/jsMain/kotlin/... which resolve to build/js/packages/src/...
// This symlink redirects those requests to the actual source location
tasks.register("setupSourceMapSymlink") {
    val packagesDir = rootProject.file("build/js/packages")
    val symlinkPath = packagesDir.resolve("src")
    val targetPath = rootProject.file("apps/src")

    doLast {
        if (!packagesDir.exists()) {
            packagesDir.mkdirs()
        }
        if (symlinkPath.exists()) {
            if (Files.isSymbolicLink(symlinkPath.toPath())) {
                return@doLast // Already set up
            }
            symlinkPath.delete()
        }
        Files.createSymbolicLink(
            symlinkPath.toPath(),
            symlinkPath.parentFile.toPath().relativize(targetPath.toPath())
        )
        println("Created source map symlink: $symlinkPath -> $targetPath")
    }
}

tasks.matching { it.name == "jsViteDev" || it.name == "jsBrowserDevelopmentRun" }.configureEach {
    dependsOn("setupSourceMapSymlink")
}

fun env(name: String, profile: String) {
    tasks.register("deployWeb${name}Init", Exec::class.java) {
        group = "deploy"
        description = "Run 'terraform init' in the $name directory"
        this.dependsOn("jsBundleProduction")
        this.environment("AWS_PROFILE", profile)
        val props = Properties()
        props.entries.forEach { environment(it.key.toString().trim('"', ' '), it.value.toString().trim('"', ' ')) }
        this.executable = "terraform"
        this.args("init")
        this.workingDir = file("terraform/$name")
    }
    tasks.register("deployWeb${name}", Exec::class.java) {
        group = "deploy"
        description = "Run 'terraform apply' in the $name directory"
        this.dependsOn("deployWeb${name}Init")
        this.environment("AWS_PROFILE", profile)
        val props = Properties()
        props.entries.forEach { environment(it.key.toString().trim('"', ' '), it.value.toString().trim('"', ' ')) }
        this.executable = "terraform"
        this.args("apply", "-auto-approve")
        this.workingDir = file("terraform/$name")
    }
}

env("ivieleague", "personal2")
