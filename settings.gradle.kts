pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
        mavenLocal()
    }
    plugins {
        val conventionPluginsVersion = "v65"
        id("io.technoirlab.conventions.gradle-plugin") version conventionPluginsVersion
        id("io.technoirlab.conventions.jvm-library") version conventionPluginsVersion
        id("io.technoirlab.conventions.root") version conventionPluginsVersion
        id("io.technoirlab.conventions.settings") version conventionPluginsVersion
    }
}

plugins {
    id("io.technoirlab.conventions.gradle-plugin") apply false
    id("io.technoirlab.conventions.jvm-library") apply false
    id("io.technoirlab.conventions.root") apply false
    id("io.technoirlab.conventions.settings")
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        google()
        gradlePluginPortal()
        mavenLocal()
    }
}

globalSettings {
    projectId = "kmp-gradle-plugins"

    metadata {
        developer(name = "technoir", email = "technoir.dev@gmail.com")
        license(name = "The Apache Software License, Version 2.0", url = "https://www.apache.org/licenses/LICENSE-2.0.txt")
    }
}

include(":cmake-import-gradle-plugin")
include(":device-run-core")
include(":device-run-gradle-plugin")
include(":kotlin-native-utils")
include(":openapi-kotlin-generator-gradle-plugin")
include(":vfs-overlay-gradle-plugin")
