package io.technoirlab.cmake.import

import io.technoirlab.core.capitalized
import io.technoirlab.gradle.test.kit.GradleRunnerExtension
import io.technoirlab.gradle.test.kit.appendBuildScript
import io.technoirlab.gradle.test.kit.buildDir
import io.technoirlab.gradle.test.kit.buildScript
import io.technoirlab.gradle.test.kit.replaceText
import org.assertj.core.api.Assertions.assertThat
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.file.Path
import kotlin.io.path.appendText
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.writeText

class CMakeImportPluginFunctionalTest {
    @RegisterExtension
    private val gradleRunner = GradleRunnerExtension("test-project")

    @Test
    fun `default Release application runs without debug output`() {
        val result = gradleRunner.build(":kmp-application:runReleaseExecutable${hostTargetSuffix()}")

        assertThat(result.output)
            .contains("Hello, world!")
            .doesNotContain("Debug build")
    }

    @Test
    fun `Debug application runs with debug output`() {
        gradleRunner.root.project("kmp-application").appendBuildScript(
            """
            cmakeImport {
                buildType = "Debug"
            }
            """.trimIndent(),
        )

        val result = gradleRunner.build(":kmp-application:runDebugExecutable${hostTargetSuffix()}")

        assertThat(result.output)
            .contains("Hello, world!")
            .contains("Debug build")
    }

    @Test
    fun `uses a configured third-party install component`() {
        gradleRunner.root.project("kmp-application").appendBuildScript(
            """
            cmakeImport {
                installComponent = "hello-static"
            }
            """.trimIndent(),
        )

        val result = gradleRunner.build(":kmp-application:runReleaseExecutable${hostTargetSuffix()}")

        assertThat(result.output).contains("Hello, world!")
    }

    @Test
    fun `passes configured definitions to CMake`() {
        gradleRunner.root.project("kmp-application").appendBuildScript(
            """
            cmakeImport {
                defines.put("FOO", "bar")
            }
            """.trimIndent(),
        )

        gradleRunner.build(":kmp-application:cmakeGenerate${hostTargetSuffix()}")

        val cache = gradleRunner.root.project("kmp-application").buildDir /
            "intermediates/cmake/${hostTargetName()}/CMakeCache.txt"
        assertThat(cache).content().contains("FOO:UNINITIALIZED=bar")
    }

    @Test
    fun `configures the same install prefix on every host`() {
        gradleRunner.build(":kmp-application:cmakeGenerate${hostTargetSuffix()}")

        val cache = gradleRunner.root.project("kmp-application").buildDir /
            "intermediates/cmake/${hostTargetName()}/CMakeCache.txt"
        assertThat(cache).content().contains("CMAKE_INSTALL_PREFIX:PATH=/usr/local")
    }

    @Test
    fun `configured definitions override the install prefix`() {
        val installPrefix = (gradleRunner.root.dir / "custom-prefix").cmakePath()
        gradleRunner.root.project("kmp-application").appendBuildScript(
            """
            cmakeImport {
                defines.put("CMAKE_INSTALL_PREFIX", "$installPrefix")
            }
            """.trimIndent(),
        )

        gradleRunner.build(":kmp-application:cmakeGenerate${hostTargetSuffix()}")

        val cache = gradleRunner.root.project("kmp-application").buildDir /
            "intermediates/cmake/${hostTargetName()}/CMakeCache.txt"
        assertThat(cache).content().contains("CMAKE_INSTALL_PREFIX:PATH=$installPrefix")
    }

    @Test
    fun `changing the generated toolchain recreates CMake state`() {
        val suffix = hostTargetSuffix()
        val generateTask = ":kmp-application:cmakeGenerate$suffix"
        val toolchainTask = ":kmp-application:cmakeGenerateToolchain$suffix"
        val project = gradleRunner.root.project("kmp-application")

        gradleRunner.build(generateTask)

        val configureDirectory = project.buildDir / "intermediates/cmake/${hostTargetName()}"
        val staleState = configureDirectory / "stale-state"
        staleState.writeText("must be removed")
        val toolchain = project.buildDir / "generated/cmake/${hostTargetName()}/toolchain.cmake"
        toolchain.appendText("\n# Simulate a changed toolchain from a plugin or Kotlin upgrade.\n")

        val result = gradleRunner.build(generateTask, "-x", toolchainTask)

        assertThat(result.task(generateTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(staleState).doesNotExist()
    }

    @Test
    fun `konan data Gradle property takes precedence over the environment`() {
        val suffix = hostTargetSuffix()
        val propertyDirectory = gradleRunner.root.dir / "property-konan-data"
        val environmentDirectory = gradleRunner.root.dir / "environment-konan-data"
        gradleRunner.root.project("kmp-application").appendBuildScript(
            """
            tasks.register("printCmakeNativeDependenciesDirectory") {
                doLast {
                    val toolchainTask = tasks.named("cmakeGenerateToolchain$suffix").get()
                    println("nativeDependencies=" + toolchainTask.inputs.properties["kotlinNativeDependenciesDirectoryPath"])
                }
            }
            """.trimIndent(),
        )

        val result = gradleRunner.build(
            ":kmp-application:printCmakeNativeDependenciesDirectory",
            configuration = {
                configurationCache = false
                isolatedProjects = false
                gradleProperties["konan.data.dir"] = propertyDirectory
                environmentVariables.putAll(System.getenv())
                environmentVariables["KONAN_DATA_DIR"] = environmentDirectory
            },
        )

        assertThat(result.output).contains("nativeDependencies=${propertyDirectory / "dependencies"}")
    }

    @Test
    fun `published library carries the CMake archive to a consumer`() {
        gradleRunner.build(
            ":kmp-library:publishKotlinMultiplatformPublicationToTestRepository",
            ":kmp-library:publish${hostTargetSuffix()}PublicationToTestRepository",
        )

        val result = gradleRunner.build(":kmp-consumer:runReleaseExecutable${hostTargetSuffix()}")

        assertThat(result.output)
            .contains("Hello, world!")
            .doesNotContain("Debug build")
    }

    @Test
    fun `clean build`() {
        val runTask = ":kmp-application:runReleaseExecutable${hostTargetSuffix()}"
        gradleRunner.build(runTask)
        val cleanResult = gradleRunner.build(":kmp-application:clean")
        val runResult = gradleRunner.build(runTask)

        assertThat(cleanResult.task(":kmp-application:clean")?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(runResult.output).contains("Hello, world!")
    }

    @Test
    fun `repeated CMake lifecycle tasks are up to date`() {
        val suffix = hostTargetSuffix()
        val downloadTask = ":kmp-application:downloadKotlinNativeDistribution"
        val toolchainTask = ":kmp-application:cmakeGenerateToolchain$suffix"
        val generateTask = ":kmp-application:cmakeGenerate$suffix"
        val buildTask = ":kmp-application:cmakeBuild$suffix"
        val installTask = ":kmp-application:cmakeInstall$suffix"
        val definitionTask = ":kmp-application:cmakeGenerateCInteropDefinition$suffix"
        val marker = gradleRunner.root.project("kmp-application").buildDir / "konan.txt"
        assertThat(marker).doesNotExist()

        val firstResult = gradleRunner.build(definitionTask)
        val repeatResult = gradleRunner.build(definitionTask)

        assertThat(firstResult.task(downloadTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(firstResult.tasks).extracting<String> { it.path }.containsSubsequence(downloadTask, toolchainTask)
        assertThat(marker).exists()
        assertThat(repeatResult.output).contains("Reusing configuration cache.")
        assertThat(repeatResult.task(toolchainTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
        assertThat(repeatResult.task(generateTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
        assertThat(repeatResult.task(buildTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
        assertThat(repeatResult.task(installTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
        assertThat(repeatResult.task(definitionTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
    }

    @Test
    fun `changing package name regenerates definition without reinstalling`() {
        val project = gradleRunner.root.project("kmp-application")
        val suffix = hostTargetSuffix()
        val installTask = ":kmp-application:cmakeInstall$suffix"
        val definitionTask = ":kmp-application:cmakeGenerateCInteropDefinition$suffix"
        gradleRunner.build(definitionTask)
        project.appendBuildScript(
            """
            cmakeImport {
                packageName = "changed.cmake.package"
            }
            """.trimIndent(),
        )

        val result = gradleRunner.build(definitionTask)

        assertThat(result.task(installTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
        assertThat(result.task(definitionTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(project.buildDir / "generated/cmake/${hostTargetName()}/cmake.def")
            .content()
            .startsWith("package = changed.cmake.package")
    }

    @Test
    fun `changing CMake definitions invalidates Generate and propagates through installation`() {
        val project = gradleRunner.root.project("kmp-application")
        val suffix = hostTargetSuffix()
        val toolchainTask = ":kmp-application:cmakeGenerateToolchain$suffix"
        val generateTask = ":kmp-application:cmakeGenerate$suffix"
        val buildTask = ":kmp-application:cmakeBuild$suffix"
        val installTask = ":kmp-application:cmakeInstall$suffix"
        val definitionTask = ":kmp-application:cmakeGenerateCInteropDefinition$suffix"
        gradleRunner.build(definitionTask)
        project.appendBuildScript(
            """
            cmakeImport {
                defines.put("UNUSED_DEFINITION", "changed")
            }
            """.trimIndent(),
        )

        val result = gradleRunner.build(definitionTask)

        assertThat(result.task(toolchainTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
        assertThat(result.task(generateTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(buildTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(installTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(definitionTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
    }

    @Test
    fun `consumer build input selected through Konan target propagates only downstream`() {
        val project = gradleRunner.root.project("kmp-application")
        val targetName = hostTargetName()
        val suffix = hostTargetSuffix()
        val generateTask = ":kmp-application:cmakeGenerate$suffix"
        val buildTask = ":kmp-application:cmakeBuild$suffix"
        val installTask = ":kmp-application:cmakeInstall$suffix"
        val definitionTask = ":kmp-application:cmakeGenerateCInteropDefinition$suffix"
        project.appendBuildScript(
            """
            tasks.named<io.technoirlab.cmake.import.tasks.CMakeBuildTask>("cmakeBuild$suffix") {
                inputs.property("consumerTarget", konanTarget.map { it.name })
                inputs.property(
                    "consumerBuildInput",
                    providers.gradleProperty("consumerBuildInput").orElse("default")
                )
            }
            """.trimIndent(),
        )
        gradleRunner.build(
            definitionTask,
            configuration = { gradleProperties["consumerBuildInput"] = "first-$targetName" },
        )

        val result = gradleRunner.build(
            definitionTask,
            configuration = { gradleProperties["consumerBuildInput"] = "second-$targetName" },
        )

        assertThat(result.task(generateTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
        assertThat(result.task(buildTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(installTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(definitionTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
    }

    @Test
    fun `installed header content invalidates CInterop without regenerating definition`() {
        val project = gradleRunner.root.project("kmp-application")
        val suffix = hostTargetSuffix()
        val definitionTask = ":kmp-application:cmakeGenerateCInteropDefinition$suffix"
        val cinteropTask = ":kmp-application:cinteropCmake$suffix"
        gradleRunner.build(cinteropTask)
        val installedHeader = project.buildDir.resolve("outputs/cmake/${hostTargetName()}/include/hello.h")
        installedHeader.appendText("\n/* Changed after installation. */\n")

        val result = gradleRunner.build(cinteropTask, "-x", ":kmp-application:cmakeInstall$suffix")

        assertThat(result.task(definitionTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
        assertThat(result.task(cinteropTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    }

    @Test
    fun `unrelated staged metadata does not invalidate definition or CInterop`() {
        val project = gradleRunner.root.project("kmp-application")
        val suffix = hostTargetSuffix()
        val installTask = ":kmp-application:cmakeInstall$suffix"
        val definitionTask = ":kmp-application:cmakeGenerateCInteropDefinition$suffix"
        val cinteropTask = ":kmp-application:cinteropCmake$suffix"
        gradleRunner.build(cinteropTask)
        project.buildDir.resolve("outputs/cmake/${hostTargetName()}/share/readme.txt")
            .apply { parent.createDirectories() }
            .writeText("unrelated metadata")

        val result = gradleRunner.build(cinteropTask, "-x", installTask)

        assertThat(result.task(definitionTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
        assertThat(result.task(cinteropTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
    }

    @Test
    fun `builds and links an enabled non-host target with its generated toolchain`() {
        val target = nonHostTarget()
        val project = gradleRunner.root.project("kmp-application")

        val result = gradleRunner.build(":kmp-application:linkReleaseExecutable${target.name.capitalized()}")

        assertThat(result.task(":kmp-application:cmakeGenerateToolchain${target.name.capitalized()}")?.outcome)
            .isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":kmp-application:cmakeInstall${target.name.capitalized()}")?.outcome)
            .isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":kmp-application:cmakeGenerateCInteropDefinition${target.name.capitalized()}")?.outcome)
            .isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":kmp-application:cinteropCmake${target.name.capitalized()}")?.outcome)
            .isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":kmp-application:linkReleaseExecutable${target.name.capitalized()}")?.outcome)
            .isEqualTo(TaskOutcome.SUCCESS)

        val archives = (project.buildDir / "outputs/cmake/${target.name}/lib").staticArchives()
        assertThat(archives).hasSize(1)

        val toolchain = project.buildDir / "generated/cmake/${target.name}/toolchain.cmake"
        val cache = project.buildDir / "intermediates/cmake/${target.name}/CMakeCache.txt"
        assertThat(toolchain)
            .isRegularFile()
            .content()
            .contains("set(CMAKE_LINKER_TYPE [=[kotlin_native]=])")
            .contains("set(CMAKE_C_USING_LINKER_kotlin_native [=[--ld-path=")
            .contains("set(CMAKE_CXX_USING_LINKER_kotlin_native [=[--ld-path=")
            .doesNotContain("CMAKE_TRY_COMPILE_TARGET_TYPE")
        assertThat(cache)
            .content()
            .contains("CMAKE_TOOLCHAIN_FILE:FILEPATH=${toolchain.toAbsolutePath().cmakePath()}")
    }

    @Test
    fun `builds and links Apple device and simulator frameworks with generated toolchains`() {
        assumeTrue(host.isMac, "Apple targets require a macOS host")

        val project = gradleRunner.root.project("kmp-application")
        val targets = appleTargets()
        val linkTasks = targets.map { ":kmp-application:linkDebugFramework${it.name.capitalized()}" }

        val result = gradleRunner.build(*linkTasks.toTypedArray())

        targets.forEach { target ->
            val toolchainTask = ":kmp-application:cmakeGenerateToolchain${target.name.capitalized()}"
            val installTask = ":kmp-application:cmakeInstall${target.name.capitalized()}"
            val definitionTask = ":kmp-application:cmakeGenerateCInteropDefinition${target.name.capitalized()}"
            val cinteropTask = ":kmp-application:cinteropCmake${target.name.capitalized()}"
            val linkTask = ":kmp-application:linkDebugFramework${target.name.capitalized()}"
            assertThat(result.task(toolchainTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
            assertThat(result.task(installTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
            assertThat(result.task(definitionTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
            assertThat(result.task(cinteropTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
            assertThat(result.task(linkTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)

            val archives = (project.buildDir / "outputs/cmake/${target.name}/lib").staticArchives()
            assertThat(archives).hasSize(1)

            val toolchain = project.buildDir / "generated/cmake/${target.name}/toolchain.cmake"
            val toolchainText = toolchain.toFile().readText()
            assertThat(toolchainText)
                .contains("set(CMAKE_SYSTEM_NAME [=[${target.cmakeSystemName}]=])")
                .contains("set(CMAKE_OSX_ARCHITECTURES [=[${target.architecture}]=])")
                .contains("set(CMAKE_OSX_DEPLOYMENT_TARGET")
                .contains("set(CMAKE_SYSTEM_VERSION")
                .containsIgnoringCase(target.sdkName)
                .doesNotContain("CMAKE_TRY_COMPILE_TARGET_TYPE")
        }
    }

    @Test
    fun `uses executable Android probes for every Android target`() {
        val project = gradleRunner.root.project("kmp-application")
        project.appendBuildScript(
            """
            kotlin {
                androidNativeX86()
                androidNativeX64()
                androidNativeArm32()
                androidNativeArm64()
            }
            
            cmakeImport {
                defines.put("CMAKE_IMPORT_VERIFY_COMPILER_FLAGS_AT_LINK", "ON")
            }
            """.trimIndent(),
        )
        val targets = listOf(
            HostTarget("androidNativeX86"),
            HostTarget("androidNativeX64"),
            HostTarget("androidNativeArm32"),
            HostTarget("androidNativeArm64"),
        )
        val arm64LinkTask = ":kmp-application:linkReleaseExecutableAndroidNativeArm64"
        val result = gradleRunner.build(
            *targets.map { ":kmp-application:cmakeGenerate${it.name.capitalized()}" }.toTypedArray(),
            arm64LinkTask,
        )

        targets.forEach { target ->
            assertThat(result.task(":kmp-application:cmakeGenerate${target.name.capitalized()}")?.outcome)
                .isEqualTo(TaskOutcome.SUCCESS)
            val toolchain = project.buildDir / "generated/cmake/${target.name}/toolchain.cmake"
            val cache = project.buildDir / "intermediates/cmake/${target.name}/CMakeCache.txt"
            assertThat(toolchain)
                .isRegularFile()
                .content()
                .contains("set(CMAKE_C_LINK_EXECUTABLE")
                .contains("set(CMAKE_CXX_LINK_EXECUTABLE")
                .doesNotContain("CMAKE_TRY_COMPILE_TARGET_TYPE")
            assertThat(cache)
                .content()
                .contains("HELLO_ANDROID_LINKER_ACCEPTS_INVALID_OPTION:INTERNAL=")
                .contains("HELLO_ANDROID_COMPILER_FLAGS_REACH_LINKER:INTERNAL=1")
        }
        assertThat(result.output)
            .contains("Detecting C compiler ABI info - done")
            .contains("Detecting CXX compiler ABI info - done")
        assertThat(result.task(":kmp-application:cmakeInstallAndroidNativeArm64")?.outcome)
            .isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":kmp-application:cmakeGenerateCInteropDefinitionAndroidNativeArm64")?.outcome)
            .isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(":kmp-application:cinteropCmakeAndroidNativeArm64")?.outcome)
            .isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(arm64LinkTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    }

    @Test
    fun `editing C++ source reruns CMake task and updates application output`() {
        val suffix = hostTargetSuffix()
        val buildTask = ":kmp-application:cmakeBuild$suffix"
        val definitionTask = ":kmp-application:cmakeGenerateCInteropDefinition$suffix"
        val cinteropTask = ":kmp-application:cinteropCmake$suffix"
        val runTask = ":kmp-application:runReleaseExecutable$suffix"

        gradleRunner.build(runTask)
        val source = gradleRunner.root.dir / "cmake/src/hello.cpp"
        source.replaceText("Hello, world!", "Changed, world!")

        val rebuildResult = gradleRunner.build(buildTask)
        val runResult = gradleRunner.build(runTask)

        assertThat(rebuildResult.task(buildTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(runResult.task(definitionTask)?.outcome).isEqualTo(TaskOutcome.UP_TO_DATE)
        assertThat(runResult.task(cinteropTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(runResult.output).contains("Changed, world!")
    }

    @Test
    fun `uppercase LIB is a CInterop content input`() {
        val project = gradleRunner.root.project("kmp-application")
        val suffix = hostTargetSuffix()
        val installTask = ":kmp-application:cmakeInstall$suffix"
        val definitionTask = ":kmp-application:cmakeGenerateCInteropDefinition$suffix"
        val cinteropTask = ":kmp-application:cinteropCmake$suffix"
        gradleRunner.build(cinteropTask)
        val uppercaseArchive = project.buildDir.resolve("outputs/cmake/${hostTargetName()}/lib/unreferenced.LIB")
        uppercaseArchive.writeText("first")

        val addedResult = gradleRunner.build(cinteropTask, "-x", installTask, "-x", definitionTask)
        uppercaseArchive.writeText("second")
        val changedResult = gradleRunner.build(cinteropTask, "-x", installTask, "-x", definitionTask)

        assertThat(addedResult.task(cinteropTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(changedResult.task(cinteropTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    }

    @Test
    fun `generated definition contains header files only`() {
        val project = gradleRunner.root.project("kmp-application")
        gradleRunner.build(":kmp-application:cmakeGenerateCInteropDefinition${hostTargetSuffix()}")

        val installDirectory = project.buildDir / "outputs/cmake/${hostTargetName()}"
        val definition = project.buildDir / "generated/cmake/${hostTargetName()}/cmake.def"
        assertThat(installDirectory / "include/hello.h").exists()
        assertThat(installDirectory / "include/nested/world.h").exists()
        assertThat(installDirectory / "include/hello.cpp").exists()
        assertThat(installDirectory / "include/hello_impl.h").doesNotExist()
        val archives = (installDirectory / "lib").staticArchives()
        assertThat(archives).hasSize(1)
        val archiveName = archives.single().name
        assertThat(archiveName.endsWith(".a") || archiveName.endsWith(".lib", ignoreCase = true)).isTrue()
        val headerEntries = definition.toFile().readLines()
            .single { it.startsWith("headers = ") }
            .removePrefix("headers = ")
            .split(' ')
        assertThat(headerEntries).containsExactly("hello.h", "nested/world.h")
        assertThat(definition)
            .content()
            .contains("\nheaderFilter = hello.h nested/world.h\n")
            .contains("linkerOpts = -lm")
            .doesNotContain("hello.cpp")
            .doesNotContain("hello_impl.h")
    }

    @Test
    fun `generated Linux definition keeps direct linker options in order`() {
        val project = gradleRunner.root.project("kmp-application")
        val pkgConfigFile = gradleRunner.root.dir / "cmake/hello.pc"
        pkgConfigFile.replaceText(
            "-lm",
            "-Wl,--whole-archive -lextra -Wl,--no-whole-archive -pthread -lm",
        )

        gradleRunner.build(":kmp-application:cmakeGenerateCInteropDefinitionLinuxX64")

        val definition = project.buildDir / "generated/cmake/linuxX64/cmake.def"
        assertThat(definition)
            .content()
            .contains("linkerOpts = --whole-archive -lextra --no-whole-archive -lpthread -lm")
    }

    @Test
    fun `Android and MinGW executables link with compiler-driver options from pkg-config`() {
        val project = gradleRunner.root.project("kmp-application")
        project.appendBuildScript(
            """
            kotlin {
                androidNativeArm64()
            }
            """.trimIndent(),
        )
        val pkgConfigFile = gradleRunner.root.dir / "cmake/hello.pc"
        pkgConfigFile.replaceText("-lm", "-pthread -Wl,--gc-sections -lm")
        val linkTasks = listOf(
            ":kmp-application:linkDebugExecutableAndroidNativeArm64",
            ":kmp-application:linkDebugExecutableMingwX64",
        )

        val result = gradleRunner.build(*linkTasks.toTypedArray())

        linkTasks.forEach { linkTask ->
            assertThat(result.task(linkTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        }
        val androidDefinition = project.buildDir / "generated/cmake/androidNativeArm64/cmake.def"
        assertThat(androidDefinition)
            .content()
            .contains("linkerOpts = -pthread -Wl,--gc-sections -lm -lc++_static -lc++abi\n")
        val mingwDefinition = project.buildDir / "generated/cmake/mingwX64/cmake.def"
        assertThat(mingwDefinition)
            .content()
            .contains("linkerOpts = -pthread -Wl,--gc-sections -lm\n")
    }

    @Test
    fun `thread-local storage is shared between Kotlin C and C++ code`() {
        val cmakeDirectory = gradleRunner.root.dir / "cmake"
        (cmakeDirectory / "include/hello.h").replaceText(
            "void hello(void);",
            """
            void hello(void);
            
            extern __thread int hello_count;
            """.trimIndent(),
        )
        (cmakeDirectory / "src/hello_debug.c").appendText(
            """
            
            __thread int hello_count = 0;
            
            """.trimIndent(),
        )
        val source = cmakeDirectory / "src/hello.cpp"
        source.replaceText(
            "#include <iostream>",
            """
            #include <iostream>
            #include <mutex>
            """.trimIndent(),
        )
        source.replaceText(
            "void hello(void) {",
            """
            void hello(void) {
                static std::once_flag once;
                std::call_once(once, [] { hello_count += 42; });
            """.trimIndent(),
        )
        val main = gradleRunner.root.dir / "kmp-application/src/nativeMain/kotlin/kmp/application/Main.kt"
        main.replaceText(
            "import kmp.application.cmake.hello as nativeHello",
            """
            import kmp.application.cmake.hello_count
            import kmp.application.cmake.hello as nativeHello
            """.trimIndent(),
        )
        main.replaceText(
            "fun main() {",
            $$"""
            fun main() {
                nativeHello()
                println("Count: $hello_count")
            """.trimIndent(),
        )
        val mingwLinkTask = ":kmp-application:linkDebugExecutableMingwX64"

        val result = gradleRunner.build(":kmp-application:runDebugExecutable${hostTargetSuffix()}", mingwLinkTask)

        assertThat(result.output).contains("Count: 42")
        assertThat(result.task(mingwLinkTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    }

    @Test
    fun `MinGW feature checks link thread-local storage and the C++ runtime`() {
        val project = gradleRunner.root.project("kmp-application")
        val cmakeLists = gradleRunner.root.dir / "cmake/CMakeLists.txt"
        cmakeLists.appendText(
            """
            
            include(CheckCSourceCompiles)
            include(CheckCXXSourceCompiles)
            check_c_source_compiles("__thread int value; int main(void) { return value; }" HELLO_C_THREAD_LOCAL)
            check_cxx_source_compiles(
                "#include <mutex>
                int main() { std::once_flag once; std::call_once(once, [] {}); }"
                HELLO_CXX_CALL_ONCE
            )
            """.trimIndent(),
        )

        gradleRunner.build(":kmp-application:cmakeGenerateMingwX64")

        val cache = project.buildDir / "intermediates/cmake/mingwX64/CMakeCache.txt"
        assertThat(cache)
            .content()
            .contains("HELLO_C_THREAD_LOCAL:INTERNAL=1")
            .contains("HELLO_CXX_CALL_ONCE:INTERNAL=1")
    }

    @Test
    fun `MinGW executable links the static archive of a project that also installs a shared library`() {
        val project = gradleRunner.root.project("kmp-application")
        val cmakeLists = gradleRunner.root.dir / "cmake/CMakeLists.txt"
        cmakeLists.appendText(
            """
            
            add_library(hello_shared SHARED src/hello_debug.c src/hello.cpp)
            target_include_directories(hello_shared PRIVATE include src)
            set_target_properties(hello_shared PROPERTIES OUTPUT_NAME hello)
            add_dependencies(hello hello_shared)
            install(TARGETS hello_shared)
            """.trimIndent(),
        )
        val linkTask = ":kmp-application:linkDebugExecutableMingwX64"

        val result = gradleRunner.build(linkTask)

        assertThat(result.task(linkTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(project.buildDir / "outputs/cmake/mingwX64/lib/libhello.dll.a").exists()
        val definition = project.buildDir / "generated/cmake/mingwX64/cmake.def"
        assertThat(definition)
            .content()
            .contains("staticLibraries = libhello.a\n")
    }

    @Test
    fun `definition generation rejects a MinGW project that installs only a shared library`() {
        val project = gradleRunner.root.project("kmp-application")
        val cmakeLists = gradleRunner.root.dir / "cmake/CMakeLists.txt"
        cmakeLists.replaceText("add_library(hello STATIC", "add_library(hello SHARED")

        val result = gradleRunner.build(":kmp-application:cmakeGenerateCInteropDefinitionMingwX64", expectFailure = true)

        assertThat(project.buildDir / "outputs/cmake/mingwX64/lib/libhello.dll.a").exists()
        assertThat(result.output).contains("CMake project must install exactly one static archive to")
    }

    @Test
    fun `Linux executable links with compiler-driver options converted for the linker`() {
        val project = gradleRunner.root.project("kmp-application")
        val pkgConfigFile = gradleRunner.root.dir / "cmake/hello.pc"
        pkgConfigFile.replaceText(
            "-lm",
            "-pthread -rdynamic -static-libgcc -static-libstdc++ -Xlinker -rpath -Xlinker /opt/hello/lib -lm",
        )
        val linkTask = ":kmp-application:linkDebugExecutableLinuxX64"

        val result = gradleRunner.build(linkTask)

        assertThat(result.task(linkTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        val definition = project.buildDir / "generated/cmake/linuxX64/cmake.def"
        assertThat(definition)
            .content()
            .contains("linkerOpts = -lpthread --export-dynamic -rpath /opt/hello/lib -lm -lstdc++\n")
    }

    @Test
    fun `macOS executable links with compiler-driver options converted for the linker`() {
        assumeTrue(host.isMac, "Apple targets require a macOS host")

        val project = gradleRunner.root.project("kmp-application")
        val pkgConfigFile = gradleRunner.root.dir / "cmake/hello.pc"
        pkgConfigFile.replaceText(
            "-lm",
            "-pthread -rdynamic -static-libgcc -static-libstdc++ -Xlinker -rpath -Xlinker /opt/hello/lib -lm",
        )
        val linkTask = ":kmp-application:linkDebugExecutable${hostTargetSuffix()}"

        val result = gradleRunner.build(linkTask)

        assertThat(result.task(linkTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        val definition = project.buildDir / "generated/cmake/${hostTargetName()}/cmake.def"
        assertThat(definition)
            .content()
            .contains("linkerOpts = -lpthread -lm -lc++ -export_dynamic -rpath /opt/hello/lib\n")
    }

    @Test
    fun `application links when pkg-config options wrap references to the archive`() {
        val project = gradleRunner.root.project("kmp-application")
        val pkgConfigFile = gradleRunner.root.dir / "cmake/hello.pc"
        pkgConfigFile.replaceText("-lhello", "-Wl,-lhello -Xlinker -lhello")

        val result = gradleRunner.build(":kmp-application:runReleaseExecutable${hostTargetSuffix()}")

        assertThat(result.output).contains("Hello, world!")
        val definition = project.buildDir / "generated/cmake/${hostTargetName()}/cmake.def"
        assertThat(definition)
            .content()
            .doesNotContain("-lhello")
    }

    @Test
    fun `generated Apple definition lists autolinkable direct linker options first`() {
        assumeTrue(host.isMac, "Apple targets require a macOS host")

        val project = gradleRunner.root.project("kmp-application")
        val pkgConfigFile = gradleRunner.root.dir / "cmake/hello.pc"
        pkgConfigFile.replaceText(
            "-lm",
            "-Wl,-framework,CoreMedia -Wl,-weak_framework,UniformTypeIdentifiers -pthread -lm",
        )

        gradleRunner.build(":kmp-application:cmakeGenerateCInteropDefinition${hostTargetSuffix()}")

        val definition = project.buildDir / "generated/cmake/${hostTargetName()}/cmake.def"
        assertThat(definition)
            .content()
            .contains(
                "linkerOpts = -framework CoreMedia -framework UniformTypeIdentifiers -lpthread -lm -lc++ " +
                    "-weak_framework UniformTypeIdentifiers\n",
            )
    }

    @Test
    fun `static framework consumers link imported Apple frameworks while executables keep weak linkage`() {
        assumeTrue(host.isMac, "Apple targets require a macOS host")

        val targetName = hostTargetName()
        val suffix = targetName.capitalized()
        val project = gradleRunner.root.project("kmp-application")
        project.appendBuildScript(
            """
            cmakeImport {
                defines.put("CMAKE_IMPORT_LINK_APPLE_FRAMEWORKS", "ON")
            }
            
            kotlin {
                $targetName {
                    binaries.framework {
                        baseName = "KmpApplication"
                        isStatic = true
                    }
                }
            }
            """.trimIndent(),
        )
        val consumerDirectory = (gradleRunner.root.dir / "objc-consumer").createDirectories()
        val consumerSource = consumerDirectory / "main.m"
        consumerSource.writeText(
            """
            #import <KmpApplication/KmpApplication.h>
            
            int main(void) {
                [KmpApplicationMainKt main];
                return 0;
            }
            """.trimIndent(),
        )

        gradleRunner.build(":kmp-application:linkDebugFramework$suffix", ":kmp-application:linkDebugExecutable$suffix")
        val consumerLink = execute(
            "xcrun",
            "clang",
            "-F",
            "${project.buildDir / "bin/$targetName/debugFramework"}",
            "$consumerSource",
            "-framework",
            "KmpApplication",
            "-o",
            "${consumerDirectory / "consumer"}",
        )
        val executable = project.buildDir / "bin/$targetName/debugExecutable/kmp-application.kexe"
        val executableLibraries = execute("xcrun", "otool", "-L", "$executable").output

        assertThat(consumerLink.exitCode)
            .describedAs(consumerLink.output)
            .isZero()
        assertThat(executableLibraries).containsPattern("""/CoreHaptics\.framework/.*, weak\)""")
    }

    @Test
    fun `application links when the configured install prefix contains spaces`() {
        val project = gradleRunner.root.project("kmp-application")
        val installPrefix = (gradleRunner.root.dir / "configured prefix/hello").cmakePath()
        project.appendBuildScript(
            """
            cmakeImport {
                defines.put("CMAKE_INSTALL_PREFIX", "$installPrefix")
            }
            """.trimIndent(),
        )

        val result = gradleRunner.build(":kmp-application:runReleaseExecutable${hostTargetSuffix()}")

        val pkgConfigFile = project.buildDir / "outputs/cmake/${hostTargetName()}/lib/pkgconfig/hello.pc"
        assertThat(pkgConfigFile)
            .content()
            .contains("prefix=$installPrefix")
        assertThat(result.output).contains("Hello, world!")
    }

    @Test
    fun `uppercase pkg-config linker change invalidates definition and CInterop`() {
        val suffix = hostTargetSuffix()
        val definitionTask = ":kmp-application:cmakeGenerateCInteropDefinition$suffix"
        val cinteropTask = ":kmp-application:cinteropCmake$suffix"
        val cmakeLists = gradleRunner.root.dir / "cmake/CMakeLists.txt"
        cmakeLists.replaceText(
            "configure_file(hello.pc \"\${CMAKE_CURRENT_BINARY_DIR}/hello.pc\" @ONLY)",
            "configure_file(hello.pc \"\${CMAKE_CURRENT_BINARY_DIR}/hello.PC\" @ONLY)",
        )
        cmakeLists.replaceText(
            "install(FILES \"\${CMAKE_CURRENT_BINARY_DIR}/hello.pc\" DESTINATION lib/pkgconfig COMPONENT hello-static)",
            "install(FILES \"\${CMAKE_CURRENT_BINARY_DIR}/hello.PC\" DESTINATION lib/pkgconfig COMPONENT hello-static)",
        )
        gradleRunner.build(cinteropTask)
        val pkgConfigFile = gradleRunner.root.dir / "cmake/hello.pc"
        pkgConfigFile.replaceText("-lm", "-pthread -lm")

        val result = gradleRunner.build(cinteropTask)

        assertThat(result.task(definitionTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(result.task(cinteropTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
    }

    @Test
    fun `configured nested header excludes other installed headers`() {
        val project = gradleRunner.root.project("kmp-application")
        project.appendBuildScript(
            """
            cmakeImport {
                headers.add("nested/world.h")
            }
            """.trimIndent(),
        )

        gradleRunner.build(":kmp-application:cmakeGenerateCInteropDefinition${hostTargetSuffix()}")

        val definition = project.buildDir / "generated/cmake/${hostTargetName()}/cmake.def"
        assertThat(definition)
            .content()
            .contains("\nheaders = nested/world.h\n")
            .contains("\nheaderFilter = hello.h nested/world.h\n")
    }

    @Test
    fun `reordered configured headers regenerate the definition in the new order without repeats`() {
        val project = gradleRunner.root.project("kmp-application")
        val definitionTask = ":kmp-application:cmakeGenerateCInteropDefinition${hostTargetSuffix()}"
        // Start in alphabetical order, so the reordered definition below can't come from sorting.
        project.appendBuildScript(
            """
            cmakeImport {
                headers.addAll("hello.h", "nested/world.h")
            }
            """.trimIndent(),
        )
        gradleRunner.build(definitionTask)
        project.buildScript.replaceText(
            """headers.addAll("hello.h", "nested/world.h")""",
            """headers.addAll("nested/world.h", "hello.h", "nested/world.h")""",
        )

        val result = gradleRunner.build(definitionTask)

        val definition = project.buildDir / "generated/cmake/${hostTargetName()}/cmake.def"
        assertThat(result.task(definitionTask)?.outcome).isEqualTo(TaskOutcome.SUCCESS)
        assertThat(definition)
            .content()
            .contains("\nheaders = nested/world.h hello.h\n")
    }

    @Test
    fun `definition generation reports configured public headers missing from the selected component`() {
        gradleRunner.root.project("kmp-application").appendBuildScript(
            """
            cmakeImport {
                installComponent = "hello-static"
                headers.add("nested/missing.h")
            }
            """.trimIndent(),
        )

        val result = gradleRunner.build(
            ":kmp-application:cmakeGenerateCInteropDefinition${hostTargetSuffix()}",
            expectFailure = true,
        )

        assertThat(result.output)
            .contains("CMake component 'hello-static' did not install configured public header(s) nested/missing.h")
            .contains("at the expected include-relative path(s)")
            .contains("installation include directory")
    }

    @Test
    fun `definition generation reports every invalid output before failing`() {
        val cmakeLists = gradleRunner.root.dir / "cmake/CMakeLists.txt"
        cmakeLists.replaceText(
            """
            install(TARGETS hello
                ARCHIVE DESTINATION lib COMPONENT hello-static
                FILE_SET HEADERS DESTINATION include COMPONENT hello-static
            )
            """.trimIndent(),
            "install(FILES src/hello_impl.h DESTINATION unexpected)",
        )
        cmakeLists.replaceText(
            "install(FILES \"\${CMAKE_CURRENT_BINARY_DIR}/hello.pc\" " +
                "DESTINATION lib/pkgconfig COMPONENT hello-static)",
            "",
        )

        val result = gradleRunner.build(
            ":kmp-application:cmakeGenerateCInteropDefinition${hostTargetSuffix()}",
            expectFailure = true,
        )

        assertThat(result.output)
            .contains("CMake project installed no public headers to")
            .contains("CMake project did not install a static archive to")
    }

    private fun hostTargetSuffix(): String {
        val host = hostTarget
        assumeTrue(host != null, "No exact-host fixture target is available on this host")
        return host!!.name.capitalized()
    }

    private fun hostTargetName(): String {
        val host = hostTarget
        assumeTrue(host != null, "No exact-host fixture target is available on this host")
        return host!!.name
    }

    private fun nonHostTarget(): HostTarget = when {
        host.isWindows -> HostTarget("linuxX64")
        host.isLinux || host.isMac -> HostTarget("mingwX64")
        else -> error("No enabled non-host fixture target is available")
    }

    private fun appleTargets() = listOf(
        AppleTarget(name = "iosArm64", cmakeSystemName = "iOS", sdkName = "iphoneos"),
        AppleTarget(name = "iosSimulatorArm64", cmakeSystemName = "iOS", sdkName = "iphonesimulator"),
        AppleTarget(name = "tvosArm64", cmakeSystemName = "tvOS", sdkName = "appletvos"),
        AppleTarget(name = "tvosSimulatorArm64", cmakeSystemName = "tvOS", sdkName = "appletvsimulator"),
        AppleTarget(name = "watchosArm64", cmakeSystemName = "watchOS", sdkName = "watchos", architecture = "arm64_32"),
        AppleTarget(name = "watchosDeviceArm64", cmakeSystemName = "watchOS", sdkName = "watchos"),
        AppleTarget(name = "watchosSimulatorArm64", cmakeSystemName = "watchOS", sdkName = "watchsimulator"),
    )

    private fun Path.staticArchives() = toFile()
        .walkTopDown()
        .filter { it.isFile && it.extension in setOf("a", "A", "lib", "LIB") }
        .toList()

    private fun Path.cmakePath(): String = toString().replace('\\', '/')

    private fun execute(vararg command: String): ExecutionResult {
        val process = ProcessBuilder(*command)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        return ExecutionResult(process.waitFor(), output)
    }

    private data class ExecutionResult(
        val exitCode: Int,
        val output: String,
    )

    private data class HostTarget(
        val name: String,
    )

    private data class AppleTarget(
        val name: String,
        val cmakeSystemName: String,
        val sdkName: String,
        val architecture: String = "arm64",
    )

    private companion object {
        val host = HostInfo()

        val hostTarget: HostTarget? = when {
            host.isMac && host.isArm64 -> HostTarget("macosArm64")
            host.isLinux && host.isX64 -> HostTarget("linuxX64")
            host.isWindows && host.isX64 -> HostTarget("mingwX64")
            else -> null
        }
    }
}
