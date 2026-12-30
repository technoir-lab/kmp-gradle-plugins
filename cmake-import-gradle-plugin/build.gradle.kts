plugins {
    id("io.technoirlab.conventions.gradle-plugin")
}

gradlePluginConfig {
    packageName = "io.technoirlab.cmake.import"
    minJavaVersion = 25

    buildFeatures {
        serialization = true
    }

    metadata {
        description = "CMake import for Kotlin/Native."
    }
}

dependencies {
    implementation(project(":kotlin-native-utils"))
    implementation(libs.core.utils)
    implementation(libs.gradle.extensions)
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.kotlinx.serialization.json)

    functionalTestImplementation(testFixtures(project(":cmake-import-gradle-plugin")))
    functionalTestImplementation(libs.assertj.core)
    functionalTestImplementation(libs.core.utils)
    functionalTestImplementation(libs.gradle.test.kit)

    compileOnly(libs.kotlin.gradle.plugin)

    testImplementation(libs.assertj.core)
    testImplementation(libs.gradle.test.kit)
    testImplementation(libs.kotlin.gradle.plugin)
}

gradlePlugin {
    plugins {
        register("cmakeImport") {
            id = "io.technoirlab.cmake-import"
            implementationClass = "io.technoirlab.cmake.import.CMakeImportPlugin"
        }
    }
}
