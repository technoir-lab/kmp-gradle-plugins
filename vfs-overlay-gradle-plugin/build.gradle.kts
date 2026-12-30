plugins {
    id("io.technoirlab.conventions.gradle-plugin")
}

gradlePluginConfig {
    packageName = "io.technoirlab.vfsoverlay"
    minJavaVersion = 25

    buildFeatures {
        serialization = true
    }

    metadata {
        description = "Clang VFS overlay generator for Kotlin/Native."
    }
}

gradlePlugin {
    plugins {
        register("vfsOverlay") {
            id = "io.technoirlab.vfs-overlay"
            implementationClass = "io.technoirlab.vfsoverlay.VfsOverlayPlugin"
        }
    }
}

dependencies {
    implementation(project(":kotlin-native-utils"))

    implementation(libs.gradle.extensions)
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.kotlinx.serialization.json)

    functionalTestImplementation(libs.assertj.core)
    functionalTestImplementation(libs.gradle.test.kit)

    compileOnly(libs.kotlin.gradle.plugin)

    testImplementation(libs.assertj.core)
    testImplementation(libs.gradle.test.kit)
    testImplementation(libs.kotlin.gradle.plugin)
}
