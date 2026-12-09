import com.android.build.api.dsl.LibraryExtension
import com.diffplug.gradle.spotless.SpotlessExtension
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.tasks.JavaExec
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.ksp) apply false
    alias(libs.plugins.spotless)
}

/** Resolve the pinned test artifact only when a QuickJS test task needs its inputs. */
abstract class ZiplineAarArguments : org.gradle.process.CommandLineArgumentProvider {
    @get:org.gradle.api.tasks.InputFiles
    @get:org.gradle.api.tasks.PathSensitive(org.gradle.api.tasks.PathSensitivity.NONE)
    abstract val artifacts: org.gradle.api.file.ConfigurableFileCollection

    override fun asArguments(): Iterable<String> {
        val aar =
            requireNotNull(artifacts.files.singleOrNull { it.name.endsWith(".aar") }) {
                "Pinned zipline-android AAR is required by the QuickJS native-library test"
            }
        return listOf("-Dhelix.zipline.aar=${aar.absolutePath}")
    }
}

val detektCli by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    detektCli(libs.detekt.cli)
}

dependencyLocking {
    lockAllConfigurations()
}

extensions.configure<SpotlessExtension> {
    kotlin {
        target(
            fileTree(projectDir) {
                include("**/src/**/*.kt")
                exclude("**/build/**", "scripts/local/**")
            },
        )
        ktlint(libs.versions.ktlint.get())
    }
    kotlinGradle {
        // Exclude generated directories during traversal, before parallel compilers
        // replace their outputs; subtracting a second target tree scans them first.
        target(
            fileTree(projectDir) {
                include("*.gradle.kts", "**/*.gradle.kts")
                exclude("**/build/**")
            },
        )
        ktlint(libs.versions.ktlint.get())
    }
    format("misc") {
        target("*.md", "*.properties", ".gitignore", "scripts/*.sh", ".github/workflows/*.yml")
        trimTrailingWhitespace()
        endWithNewline()
    }
}

tasks.register<JavaExec>("detekt") {
    group = "verification"
    description = "Runs the pinned Detekt CLI over Helix Kotlin sources."
    classpath = detektCli
    mainClass.set("io.gitlab.arturbosch.detekt.cli.Main")

    val reportDirectory = layout.buildDirectory.dir("reports/detekt")
    // Only configured Gradle modules own analysis inputs. Local archives and
    // standalone script fixtures are not product sources; optional modules join
    // this scope when enabled through settings.gradle.kts.
    val sourceRoots =
        subprojects.map {
            it.layout.projectDirectory
                .dir("src")
                .asFile
        }
    val kotlinSources =
        files(
            sourceRoots.map { sourceRoot ->
                fileTree(sourceRoot) {
                    include("**/*.kt")
                    exclude("**/build/**", "**/.gradle/**")
                }
            },
        )
    inputs.files(kotlinSources)
    inputs.file(layout.projectDirectory.file("config/detekt/detekt.yml"))
    outputs.dir(reportDirectory)

    doFirst {
        reportDirectory.get().asFile.mkdirs()
        // Detekt filters excluded paths after walking them. Do not traverse build
        // outputs that concurrent lint/packaging tasks may atomically replace.
        args("--input", sourceRoots.filter { it.isDirectory }.joinToString(",") { it.absolutePath })
    }

    args(
        "--config",
        layout.projectDirectory
            .file("config/detekt/detekt.yml")
            .asFile.absolutePath,
        "--build-upon-default-config",
        "--parallel",
        "--excludes",
        "**/build/**,**/.gradle/**,**/*.gradle.kts",
        "--report",
        "html:${reportDirectory.get().file("detekt.html").asFile.absolutePath}",
        "--report",
        "sarif:${reportDirectory.get().file("detekt.sarif").asFile.absolutePath}",
    )
}

val androidLibraries =
    mapOf(
        ":infrastructure:storage" to "com.hilex.core.storage",
        ":feature:browser" to "com.hilex.feature.browser",
        ":feature:conversation" to "com.hilex.feature.conversation",
        ":ui:shared" to "com.hilex.ui.shared",
        ":feature:files" to "com.hilex.feature.files",
        ":runtime:quickjs" to "com.hilex.runtime.quickjs",
        ":runtime:proot-ipc" to "com.hilex.runtime.proot.ipc",
        ":runtime:proot-client" to "com.hilex.runtime.proot.client",
        ":runtime:cli-client" to "com.hilex.runtime.cli.client",
        ":extensions:a2a" to "com.hilex.extensions.a2a",
        ":extensions:mobile-use" to "com.hilex.extensions.mobileuse",
        ":extensions:chat-reply" to "com.hilex.extensions.chatreply",
        ":extensions:browser" to "com.hilex.extensions.browser",
        ":extensions:documents" to "com.hilex.extensions.documents",
        ":spikes:a2a-sdk" to "com.hilex.spikes.a2a.sdk",
        ":spikes:a2a-minimal" to "com.hilex.spikes.a2a.minimal",
        ":spikes:bounded-orchestration" to "com.hilex.spikes.orchestration",
        ":tools:android" to "com.hilex.tools.android",
        ":tools:device-access" to "com.hilex.tools.deviceaccess",
        ":tools:browser" to "com.hilex.tools.browser",
        ":tools:root" to "com.hilex.tools.root",
    )

val jvmTestDependency = libs.junit4
val ziplineDependency = libs.zipline
val kotlinxSerializationJsonDependency = libs.kotlinx.serialization.json
val coroutinesCoreDependency = libs.kotlinx.coroutines.core
val okhttpDependency = libs.okhttp.wire
val jsoupDependency = libs.jsoup
val okhttpSseDependency = libs.okhttp.sse
val okhttpVersion = libs.versions.okhttp.get()
val mcpClientDependency = libs.mcp.client
val ktorClientOkhttpDependency = libs.ktor.client.okhttp
val snakeYamlEngineDependency = libs.snakeyaml.engine
val commonsCompressDependency = libs.commons.compress
val xzDependency = libs.xz
val a2aClientDependency = libs.a2a.client
val a2aClientRestDependency = libs.a2a.client.rest
val a2aHttpAndroidDependency = libs.a2a.http.android
val shizukuApiDependency = libs.shizuku.api
val shizukuProviderDependency = libs.shizuku.provider
val libsuCoreDependency = libs.libsu.core
val libsuServiceDependency = libs.libsu.service
val roomRuntimeDependency = libs.room.runtime
val roomKtxDependency = libs.room.ktx
val roomCompilerDependency = libs.room.compiler
val androidCoreKtxDependency = libs.androidx.core.ktx
val androidTestCoreKtxDependency = libs.androidx.test.core.ktx
val androidTestRunnerDependency = libs.androidx.test.runner
val androidTestJunitDependency = libs.androidx.test.junit
val composeBomDependency = libs.compose.bom
val composeRuntimeDependency = libs.compose.runtime
val composeRuntimeSaveableDependency = libs.compose.runtime.saveable
val composeUiDependency = libs.compose.ui
val composeMaterial3Dependency = libs.compose.material3
val webkitDependency = libs.androidx.webkit
val exifInterfaceDependency = libs.androidx.exifinterface
val activityComposeDependency = libs.activity.compose
val lifecycleComposeDependency = libs.lifecycle.runtime.compose
val composeFoundationDependency = libs.compose.foundation
val composeTestDependency = libs.compose.ui.test.junit4
val composeTestManifestDependency = libs.compose.ui.test.manifest
val espressoCoreDependency = libs.espresso.core

val jvmLibraries =
    setOf(
        ":core:model",
        ":core:agent",
        ":core:policy",
        ":core:workspace",
        ":provider:api",
        ":provider:openai-responses",
        ":provider:openai-chat",
        ":provider:anthropic",
        ":provider:catalog",
        ":extensions:mcp",
        ":extensions:plugin",
        ":extensions:skills",
        ":tools:framework",
        ":tools:files",
        ":runtime:proot-core",
    )

val projectDependencies =
    mapOf(
        ":core:agent" to listOf(":core:model", ":provider:api", ":core:workspace"),
        ":core:policy" to listOf(":core:model"),
        ":infrastructure:storage" to listOf(":core:model", ":core:policy", ":core:workspace"),
        ":core:workspace" to listOf(":core:model"),
        ":provider:api" to listOf(":core:model", ":core:policy"),
        ":provider:openai-responses" to listOf(":provider:api", ":core:model"),
        ":provider:openai-chat" to listOf(":provider:api", ":core:model"),
        ":provider:anthropic" to listOf(":provider:api", ":core:model"),
        ":provider:catalog" to listOf(":provider:api", ":core:model"),
        ":extensions:mcp" to listOf(":core:model", ":core:policy", ":tools:framework"),
        ":extensions:a2a" to listOf(":core:model", ":core:policy", ":tools:framework"),
        ":extensions:plugin" to listOf(":core:model", ":core:policy", ":tools:framework", ":extensions:skills"),
        ":extensions:mobile-use" to
            listOf(
                ":core:workspace",
                ":tools:files",
                ":core:model",
                ":core:policy",
                ":extensions:plugin",
                ":extensions:skills",
                ":tools:device-access",
                ":tools:root",
                ":tools:framework",
            ),
        ":extensions:chat-reply" to
            listOf(":core:model", ":core:policy", ":extensions:plugin", ":extensions:skills", ":tools:framework"),
        ":extensions:browser" to
            listOf(
                ":core:model",
                ":core:policy",
                ":extensions:plugin",
                ":extensions:skills",
                ":tools:framework",
                ":tools:browser",
            ),
        ":extensions:documents" to
            listOf(
                ":core:model",
                ":core:policy",
                ":core:workspace",
                ":extensions:plugin",
                ":extensions:skills",
                ":tools:framework",
            ),
        ":extensions:skills" to listOf(":core:model", ":tools:framework"),
        // HXA-062: :feature:browser implements the browser tools' port (BrowserToolBridge,
        // declared in :tools:browser) and saves browser_screenshot into the shared Workspace
        // (:core:workspace).
        ":feature:browser" to listOf(":core:model", ":core:policy", ":core:workspace", ":tools:browser"),
        ":feature:conversation" to
            listOf(":core:model", ":core:agent", ":core:policy", ":core:workspace", ":provider:api", ":ui:shared"),
        ":ui:shared" to listOf(":core:model"),
        ":feature:files" to listOf(":core:model", ":core:policy", ":core:workspace"),
        // HXA-053: the QuickJS module hosts the `code_javascript_run` tool (descriptor +
        // executor), a tools:framework contract; the app wires it into the pipeline. A JVM
        // tool-framework dependency of an Android library mirrors :runtime:proot-client.
        ":runtime:quickjs" to listOf(":core:model", ":tools:framework"),
        // HXA-080: proot-core is the standalone schema module (no Helix project deps; its
        // kotlinx-serialization-json `api` dependency is added in the jvmLibraries block).
        ":runtime:proot-core" to emptyList(),
        // HXA-083: proot-ipc is the shared cross-APK Binder protocol (hand-rolled onTransact,
        // handshake descriptor codec, bounded PFD manifest channel); proot-client (main app) and
        // proot-app (companion) both bundle it.
        ":runtime:proot-ipc" to listOf(":runtime:proot-core"),
        ":runtime:proot-client" to listOf(":core:model", ":runtime:proot-ipc", ":runtime:proot-core"),
        ":runtime:cli-client" to listOf(":core:model"),
        ":tools:framework" to listOf(":core:model", ":core:policy"),
        // HXA-064: the android. and clipboard. tools sit on the tools:framework contract, same
        // as :tools:browser. The Context-backed port impl lives in this same module (there is no
        // :feature:android), so the device tests drive the real ClipboardManager + intent build.
        ":tools:android" to listOf(":core:model", ":core:policy", ":tools:framework"),
        ":tools:device-access" to listOf(":core:model", ":core:policy", ":tools:framework", ":tools:root"),
        // HXA-062: the browser tools sit on the tools:framework contract (ToolDescriptor /
        // ToolExecutor) and the kotlinx-serialization JsonElement API (transitively via
        // tools:framework's `api` scope, same as :tools:files). The BrowserToolBridge port
        // they execute against is implemented by :feature:browser (which depends on this module).
        ":tools:browser" to listOf(":core:model", ":core:policy", ":tools:framework"),
        ":tools:files" to listOf(":core:model", ":core:policy", ":core:workspace", ":tools:framework"),
        ":tools:root" to listOf(":core:model", ":core:policy", ":tools:framework"),
    )

subprojects {
    plugins.withId("com.android.base") {
        apply(from = rootProject.file("config/quickjs/upstream.gradle.kts"))
    }
    plugins.withId("com.android.library") {
        extensions.configure<LibraryExtension> { lint { ignoreTestSources = true } }
    }
    group = "com.hilex"
    version = "1"

    dependencyLocking {
        lockAllConfigurations()
    }

    when (path) {
        in androidLibraries -> {
            pluginManager.apply("com.android.library")

            // HXA-062: :tools:browser and :feature:browser both default to the coordinate
            // com.hilex:browser:1 (project name "browser", default group
            // "com.hilex"). :app depends on both, so Gradle would conflict-resolve them to a
            // single artifact and silently drop the tool classes — the same collision
            // :tools:files resolved (HXA-042). A distinct group disambiguates the two without
            // touching the artifact name or any external lockfile (project deps are not locked).
            if (path == ":tools:browser") {
                group = "com.hilex.tools"
            }
            if (path in setOf(":extensions:browser", ":extensions:documents")) {
                group = "com.hilex.extensions"
            }

            // Uniform test baseline for every android library: a module adding its first
            // JVM test (or instrumented test) does not re-declare the platform dependency
            // and the version stays centralized here.
            dependencies.add("testImplementation", jvmTestDependency)

            extensions.configure<LibraryExtension> {
                namespace = androidLibraries.getValue(path)
                compileSdk = 37

                defaultConfig {
                    minSdk = 29
                    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                }

                compileOptions {
                    sourceCompatibility = JavaVersion.VERSION_17
                    targetCompatibility = JavaVersion.VERSION_17
                }

                lint {
                    abortOnError = true
                    warningsAsErrors = true
                    lintConfig = rootProject.file("config/lint/lint.xml")
                }
            }

            if (path == ":infrastructure:storage") {
                extensions.configure<LibraryExtension> {
                    ndkVersion = "28.2.13676358"
                    defaultConfig.externalNativeBuild.cmake { abiFilters("arm64-v8a", "x86_64") }
                    externalNativeBuild.cmake {
                        path = file("src/main/cpp/CMakeLists.txt")
                        version = "3.31.6"
                    }
                }
                // HXA-211 exports an explicit JSONL projection; reuse the pinned tree codec.
                dependencies.add("implementation", kotlinxSerializationJsonDependency.get())
                pluginManager.apply("com.google.devtools.ksp")
                // Commit Room schemas beside storage tests so additive upgrades can be verified.
                extensions.configure<com.google.devtools.ksp.gradle.KspExtension> {
                    arg("room.schemaLocation", "$projectDir/src/androidTest/assets")
                    arg("room.incremental", "true")
                }
                // DatabaseContractTest reads the same committed baseline export.
                tasks.withType<Test> {
                    systemProperty(
                        "helix.schema.dir",
                        layout.projectDirectory
                            .dir("src/androidTest/assets")
                            .asFile.absolutePath,
                    )
                }
                dependencies.add("implementation", roomRuntimeDependency.get())
                dependencies.add("implementation", roomKtxDependency.get())
                dependencies.add("ksp", roomCompilerDependency.get())
                // The only android library with instrumented tests; the androidx.test
                // dependencies stay module-local (the shared baseline above is JVM only).
                dependencies.add("androidTestImplementation", androidTestCoreKtxDependency.get())
                dependencies.add("androidTestImplementation", androidTestRunnerDependency.get())
                dependencies.add("androidTestImplementation", androidTestJunitDependency.get())
            }

            // HXA-044: the SAF adapter persists its tree-grant registry with the pinned
            // kotlinx-serialization JsonElement API (no compiler plugin, same as the provider
            // modules) and carries instrumented tests against a lying in-APK ContentProvider.
            // HXA-083: the cross-APK handshake manifest and the main app's verified-anchor
            // store use the same strict, fail-closed kotlinx-serialization codec style as
            // :runtime:proot-core (pinned, no plugin).
            if (path == ":runtime:proot-ipc" || path == ":runtime:proot-client" || path == ":runtime:cli-client") {
                dependencies.add("implementation", kotlinxSerializationJsonDependency.get())
            }

            if (path == ":runtime:cli-client" || path == ":runtime:proot-ipc") {
                dependencies.add("androidTestImplementation", androidTestCoreKtxDependency.get())
                dependencies.add("androidTestImplementation", androidTestRunnerDependency.get())
                dependencies.add("androidTestImplementation", androidTestJunitDependency.get())
            }

            if (path == ":feature:files") {
                dependencies.add("implementation", exifInterfaceDependency.get())
                dependencies.add("implementation", kotlinxSerializationJsonDependency.get())
                dependencies.add("androidTestImplementation", androidTestCoreKtxDependency.get())
                dependencies.add("androidTestImplementation", androidTestRunnerDependency.get())
                dependencies.add("androidTestImplementation", androidTestJunitDependency.get())
            }

            // HXA-064: instrumented tests for the android.*/clipboard.* tools exercise the REAL
            // Context-backed port (ClipboardManager round-trip, intent building, foreground
            // gating) on device (verification-matrix row HXA-064).
            if (path == ":tools:android") {
                dependencies.add("implementation", okhttpDependency.get())
                dependencies.add("implementation", jsoupDependency.get())
                dependencies.add("androidTestImplementation", androidTestCoreKtxDependency.get())
                dependencies.add("androidTestImplementation", androidTestRunnerDependency.get())
                dependencies.add("androidTestImplementation", androidTestJunitDependency.get())
            }

            // HXA-090: the Accessibility service lifecycle, system-enabled state, time-bounded
            // session and notification stop path are verified on a dedicated automation device.
            if (path == ":tools:device-access" || path == ":extensions:mobile-use") {
                dependencies.add("androidTestImplementation", androidTestCoreKtxDependency.get())
                dependencies.add("androidTestImplementation", androidTestRunnerDependency.get())
                dependencies.add("androidTestImplementation", androidTestJunitDependency.get())
            }

            if (path == ":tools:device-access" || path == ":extensions:mobile-use") {
                dependencies.add("implementation", shizukuApiDependency.get())
                dependencies.add("implementation", shizukuProviderDependency.get())
                // Match the existing Android test graph instead of pulling Shizuku's old annotation jar.
                dependencies.add("implementation", "androidx.annotation:annotation:1.7.0")
            }

            // HXA-094: libsu is resolved only by the developer-only Root module. JitPack is
            // separately restricted to the exact upstream group in settings.gradle.kts.
            if (path == ":tools:root") {
                dependencies.add("implementation", libsuCoreDependency.get())
                // HelixRootService is extended by the developer host's typed Mobile Use service.
                dependencies.add("api", libsuServiceDependency.get())
                dependencies.add("androidTestImplementation", androidTestCoreKtxDependency.get())
                dependencies.add("androidTestImplementation", androidTestRunnerDependency.get())
                dependencies.add("androidTestImplementation", androidTestJunitDependency.get())
            }

            // HXA-060: the browser feature owns the System WebView (AGENTS: "WebView is owned
            // by the browser feature"; doc 09 §3.2). The first UI-bearing android library:
            // Compose is enabled module-locally (the app keeps its own wiring) and
            // androidx-webkit provides the API surface above the System WebView. androidTest
            // drives the hardened WebView on device (verification-matrix row HXA-060).
            if (path in setOf(":feature:conversation", ":ui:shared")) {
                // Presentation is compiled independently of app and durable storage.
                pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
                extensions.configure<LibraryExtension> {
                    buildFeatures { compose = true }
                }
                dependencies {
                    add("implementation", platform(composeBomDependency.get()))
                    add("implementation", composeRuntimeDependency)
                    add("implementation", composeRuntimeSaveableDependency.get())
                    add("implementation", composeUiDependency)
                    add("implementation", composeFoundationDependency.get())
                    add("implementation", composeMaterial3Dependency.get())
                    add("implementation", lifecycleComposeDependency.get())
                    add("implementation", activityComposeDependency.get())
                    // Keep standalone presentation graphs on the app's pinned Android baseline.
                    constraints.add("implementation", androidCoreKtxDependency.get())
                    add("implementation", kotlinxSerializationJsonDependency.get())
                    add("implementation", coroutinesCoreDependency.get())
                    add("androidTestImplementation", androidTestCoreKtxDependency.get())
                    add("androidTestImplementation", androidTestRunnerDependency.get())
                    add("androidTestImplementation", androidTestJunitDependency.get())
                    add("androidTestImplementation", platform(composeBomDependency.get()))
                    add("androidTestImplementation", composeTestDependency.get())
                    add("androidTestImplementation", espressoCoreDependency.get())
                    add("debugImplementation", composeTestManifestDependency.get())
                }
            }
            if (path == ":feature:browser") {
                dependencies.add("androidTestImplementation", project(":tools:framework"))
                pluginManager.apply("org.jetbrains.kotlin.plugin.compose")
                extensions.configure<LibraryExtension> {
                    buildFeatures {
                        compose = true
                    }
                }
                // platform() needs the DependencyHandler receiver, hence the block form.
                // libs.compose.ui is a nested accessor (DependencyNotationSupplier, not a
                // Provider) because compose-ui-tooling nests under its path — pass it
                // straight as notation instead of calling .get().
                dependencies {
                    add("implementation", platform(composeBomDependency.get()))
                    add("implementation", composeUiDependency)
                    add("implementation", composeMaterial3Dependency.get())
                    add("implementation", webkitDependency.get())
                    // HXA-061: the snapshot binder parses the fixed script's JSON result with
                    // the pinned kotlinx-serialization JsonElement API (no compiler plugin,
                    // same as :feature:files and the provider modules).
                    add("implementation", kotlinxSerializationJsonDependency.get())
                    // BrowserController exposes its state as StateFlow; the UI's
                    // CreateDocument download launcher comes from activity-compose.
                    add("implementation", coroutinesCoreDependency.get())
                    add("implementation", activityComposeDependency.get())
                    add("androidTestImplementation", androidTestCoreKtxDependency.get())
                    add("androidTestImplementation", androidTestRunnerDependency.get())
                    add("androidTestImplementation", androidTestJunitDependency.get())
                }
            }

            // HXA-050: the QuickJS E1 backend uses the pinned Zipline 1.27.0 artifact
            // (Android variant from the version catalog) as its QuickJS/JNI base. The
            // spike instrumented tests run QuickJS in-process on device; the isolated
            // service process itself is HXA-051.
            if (path == ":runtime:quickjs") {
                // BuildConfig gates the DEBUG-only crash-injection seam in
                // JsExecutionService (release builds compile the seam out).
                extensions.configure<LibraryExtension> {
                    ndkVersion = "28.2.13676358"
                    defaultConfig.externalNativeBuild.cmake {
                        abiFilters("arm64-v8a", "x86_64")
                        arguments += "-DANDROID_STL=c++_static"
                        arguments += "-DHELIX_ZIPLINE_BUILD=${layout.buildDirectory.dir("zipline").get().asFile}"
                    }
                    externalNativeBuild.cmake {
                        path = rootProject.file("config/quickjs/CMakeLists.txt")
                        version = "3.31.6"
                    }
                    buildFeatures {
                        buildConfig = true
                    }
                }
                dependencies.add("implementation", ziplineDependency.get())
                dependencies.add("androidTestImplementation", androidTestCoreKtxDependency.get())
                dependencies.add("androidTestImplementation", androidTestRunnerDependency.get())
                dependencies.add("androidTestImplementation", androidTestJunitDependency.get())
                // Keep artifact identity as a lazy task input, not a configuration-time file lookup.
                afterEvaluate {
                    val artifacts =
                        configurations
                            .getByName("debugRuntimeClasspath")
                            .incoming
                            .artifactView {
                                componentFilter { (it as? ModuleComponentIdentifier)?.module == "zipline-android" }
                            }.files
                    val arguments = objects.newInstance(ZiplineAarArguments::class.java)
                    arguments.artifacts.from(artifacts)
                    tasks.withType<Test>().configureEach {
                        jvmArgumentProviders.add(arguments)
                    }
                }
            }

            // HXA-077 only: isolate the official A2A Java SDK evaluation from production.
            // HXA-078 may create :extensions:a2a only after this spike records a viable choice.
            if (path == ":spikes:a2a-sdk") {
                dependencies.add("implementation", a2aClientDependency)
                dependencies.add("implementation", a2aClientRestDependency.get())
                dependencies.add("implementation", a2aHttpAndroidDependency.get())
            }
            if (path == ":spikes:a2a-minimal") {
                // Match the production JVM artifact verified by :extensions:a2a.
                // The HXA-197 renderer SDK upgrade does not change network transport variants.
                configurations.configureEach {
                    resolutionStrategy.dependencySubstitution {
                        substitute(module("com.squareup.okhttp3:okhttp"))
                            .using(module("com.squareup.okhttp3:okhttp-jvm:$okhttpVersion"))
                    }
                }
                dependencies.add("implementation", okhttpDependency.get())
                dependencies.add("implementation", okhttpSseDependency.get())
                dependencies.add("implementation", kotlinxSerializationJsonDependency.get())
                dependencies.add("androidTestImplementation", androidTestCoreKtxDependency.get())
                dependencies.add("androidTestImplementation", androidTestRunnerDependency.get())
                dependencies.add("androidTestImplementation", androidTestJunitDependency.get())
            }
            if (path == ":spikes:bounded-orchestration") {
                dependencies.add("androidTestImplementation", androidTestCoreKtxDependency.get())
                dependencies.add("androidTestImplementation", androidTestRunnerDependency.get())
                dependencies.add("androidTestImplementation", androidTestJunitDependency.get())
            }
            if (path == ":extensions:a2a") {
                // Retain the production app's established HXA-027 JVM OkHttp variant.
                configurations.configureEach {
                    resolutionStrategy.dependencySubstitution {
                        substitute(module("com.squareup.okhttp3:okhttp"))
                            .using(
                                module(
                                    "com.squareup.okhttp3:okhttp-jvm:$okhttpVersion",
                                ),
                            )
                    }
                }
                dependencies.add("implementation", okhttpDependency.get())
                dependencies.add("implementation", okhttpSseDependency.get())
                dependencies.add("implementation", kotlinxSerializationJsonDependency.get())
                dependencies.add("implementation", coroutinesCoreDependency.get())
            }
        }

        in jvmLibraries -> {
            pluginManager.apply("java-library")
            pluginManager.apply("org.jetbrains.kotlin.jvm")

            extensions.configure<JavaPluginExtension> {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }

            // HXA-042: the JVM `:tools:files` module and the Android `:feature:files` module both
            // default to the coordinate `com.hilex:files:1`. `:app` depends on BOTH
            // (`:feature:files` from before; `:tools:files` joins now), so Gradle conflict-resolves
            // the two SNAPSHOT versions to a single artifact and silently drops the file TOOL
            // classes from the classpath. A distinct group disambiguates the two WITHOUT touching
            // the API, the artifact name, or any external lockfile (project deps are not locked).
            if (path == ":tools:files") {
                group = "com.hilex.tools"
            }

            extensions.configure<KotlinJvmProjectExtension> {
                compilerOptions.jvmTarget.set(JvmTarget.JVM_17)
                jvmToolchain(17)
            }

            dependencies.add("testImplementation", jvmTestDependency)

            // HX2-01: core:agent owns the AgentRuntime contract (suspend / Flow), so — like
            // :provider:api (HXA-025) — coroutines are exposed as `api`: the interface
            // signatures reference kotlinx.coroutines.flow.Flow and every caller needs it on
            // its classpath. Same pinned catalog artifact (1.10.2); no new version.
            if (path == ":core:agent") {
                dependencies.add("api", coroutinesCoreDependency.get())
                pluginManager.apply("java-test-fixtures")
                listOf(":core:model", ":provider:api", ":core:workspace").forEach {
                    dependencies.add("testFixturesApi", project(it))
                }
                dependencies.add("testFixturesApi", coroutinesCoreDependency.get())
                dependencies.add("testFixturesImplementation", kotlinxSerializationJsonDependency.get())
            }

            // The provider adapters (HXA-022 Responses, HXA-023 Chat Completions,
            // HXA-024 Anthropic Messages) encode request bodies and decode vendor
            // SSE payloads with the pinned kotlinx-serialization JsonElement API
            // (no serialization compiler plugin needed). provider:api (HXA-025)
            // uses the same API for the capability snapshot wire form.
            if (
                path == ":provider:openai-responses" ||
                path == ":provider:openai-chat" ||
                path == ":provider:anthropic" ||
                path == ":provider:api" ||
                path == ":core:agent" ||
                path == ":core:model"
            ) {
                dependencies.add("implementation", kotlinxSerializationJsonDependency.get())
            }

            // HXA-030: tools:framework carries the tool input/output schemas as kotlinx
            // JsonElement (the JsonObject of doc 02 section 7). `api` scope: the type is
            // part of the public ToolDescriptor contract, so consumers must see it. Same
            // pinned catalog artifact (1.9.0) as the provider modules — no new version.
            if (path == ":tools:framework") {
                dependencies.add("api", kotlinxSerializationJsonDependency.get())
            }

            // HXA-080: the PRoot runtime-lock / manifest / license schemas (the 唯一版本真相 of
            // architecture doc local-code-execution section 6.3) live in a plain JVM module so
            // the build-time asset gate (HXA-081), the Runtime APK installer (HXA-082), the
            // main-app client handshake (HXA-083) and the license page (HXA-087) all parse the
            // SAME schema code. JsonElement API without the serialization compiler plugin, like
            // :feature:files. `api` scope: both the proot-app installer and the proot-client
            // handshake consume the parsed types.
            if (path == ":runtime:proot-core") {
                val nativeSource = rootProject.file("runtime/proot-app/src/main/cpp/proot_state_files.c")
                val mac = System.getProperty("os.name").startsWith("Mac")
                val hostLibrary =
                    layout.buildDirectory.file("native-test/" + if (mac) "libpty_state.dylib" else "libpty_state.so")
                val jdk = System.getProperty("java.home")
                val buildStateNative =
                    tasks.register<Exec>("buildStateNativeTest") {
                        inputs.file(nativeSource)
                        outputs.file(hostLibrary)
                        doFirst {
                            hostLibrary
                                .get()
                                .asFile.parentFile
                                .mkdirs()
                        }
                        commandLine(
                            "cc",
                            if (mac) "-dynamiclib" else "-shared",
                            "-fPIC",
                            "-Wall",
                            "-Wextra",
                            "-Werror",
                            "-I$jdk/include",
                            "-I$jdk/include/" + if (mac) "darwin" else "linux",
                            nativeSource.absolutePath,
                            "-o",
                            hostLibrary.get().asFile.absolutePath,
                        )
                    }
                tasks.withType<Test>().configureEach {
                    dependsOn(buildStateNative)
                    inputs.file(hostLibrary)
                    systemProperty("helix.pty.state.library", hostLibrary.get().asFile.absolutePath)
                }
                dependencies.add("api", kotlinxSerializationJsonDependency.get())
                dependencies.add("implementation", xzDependency.get())
                val runtimeApp = project(":runtime:proot-app")
                tasks.register<JavaExec>("verifyPackagedRuntimeElf") {
                    group = "verification"
                    description = "Verify ELF architecture and 16 KiB LOAD alignment on packaged runtime inputs."
                    dependsOn(
                        ":runtime:proot-app:prepareRootfsPayload",
                        ":runtime:proot-app:prepareRuntimeAssets",
                        ":runtime:proot-app:prepareFfmpeg",
                    )
                    mainClass.set("com.hilex.runtime.proot.core.tools.AssetGateMainKt")
                    classpath = files(tasks.named("jar"), configurations.named("runtimeClasspath"))
                    val generated =
                        runtimeApp.layout.buildDirectory
                            .dir("generated")
                            .get()
                            .asFile
                    args(
                        "--packaged-runtime",
                        generated.resolve("runtime-assets/runtime/runtime-lock.json"),
                        generated.resolve("rootfs-assets/runtime/rootfs"),
                        generated.resolve("runtime-assets/runtime/proot"),
                        runtimeApp.file("src/main/jniLibs"),
                        generated.resolve("ffmpeg/jniLibs"),
                    )
                }
                tasks.register<JavaExec>("assetGate") {
                    group = "verification"
                    description = "Build-time PRoot runtime asset gate: ELF LOAD alignment, ABI and SHA-256."
                    mainClass.set("com.hilex.runtime.proot.core.tools.AssetGateMainKt")
                    classpath = files(tasks.named("jar"), configurations.named("runtimeClasspath"))
                    val gateArgs = project.findProperty("assetGateArgs")
                    if (gateArgs != null) args(gateArgs.toString().split(" "))
                }
            }

            // HXA-025: provider:api owns the ModelProvider contract (suspend/Flow),
            // the OkHttp transport and the capability probe. Coroutines are exposed
            // as `api` because the interface signatures use Flow/suspend; OkHttp is
            // implementation-scoped behind the WireClient seam (no vendor HTTP types
            // leak into the public API or the adapter modules).
            if (path == ":provider:api") {
                dependencies.add("api", coroutinesCoreDependency.get())
                dependencies.add("implementation", okhttpDependency.get())
            }

            // HXA-070: keep the official MCP Kotlin SDK and Ktor/OkHttp transport entirely
            // behind :extensions:mcp's Helix-owned facade. The module is a JVM library so the
            // local Streamable HTTP fixture can run without an Android device; Android API/R8
            // evidence is a separate, still-required Spike gate.
            if (path == ":extensions:mcp") {
                // kotlin-sdk-core uses only io.ktor.websocket.* here, already supplied by
                // ktor-client-core -> ktor-websockets. Its server-websockets dependency also
                // drags server-core, kotlin-reflect, and Typesafe Config into an Android
                // client; exclude that server-only path and keep this covered by the
                // Streamable HTTP/reconnect tests plus the minApi 29 R8 spike.
                configurations.configureEach {
                    exclude(group = "io.ktor", module = "ktor-server-websockets")
                }
                dependencies.add("implementation", mcpClientDependency.get())
                dependencies.add("implementation", ktorClientOkhttpDependency.get())
                dependencies.add("implementation", coroutinesCoreDependency.get())
                // Ktor 3.5.2 requests OkHttp 5.3.2; Helix already pins/verifies 5.5.1.
                // Resolve the MCP lane to that single project-wide wire version.
                dependencies.add("implementation", okhttpDependency.get())
            }
            if (path == ":extensions:plugin") {
                dependencies.add("implementation", commonsCompressDependency.get())
            }
            if (path == ":extensions:skills") {
                tasks.named<Copy>("processResources") {
                    from(rootProject.file("runtime/proot-app/src/main/assets/runtime/media/USAGE.md")) {
                        into("hilex-docs")
                        rename { "ffmpeg.md" }
                    }
                }
                dependencies.add("implementation", snakeYamlEngineDependency.get())
                dependencies.add("implementation", commonsCompressDependency.get())
            }
        }
    }

    projectDependencies[path].orEmpty().forEach { dependencyPath ->
        dependencies.add("implementation", project(dependencyPath))
    }
}

// Select host unit-test variants explicitly: Gradle's aggregate `test` includes Release too.
val jvmUnitTests =
    tasks.register("jvmUnitTests") {
        group = "verification"
        description = "Run pure JVM tests without Android, speech assets or APK builds."
    }
val debugUnitTests =
    tasks.register("debugUnitTests") {
        group = "verification"
        description = "Run JVM and Android Debug unit tests without Release variants."
    }
subprojects {
    val modulePath = path
    plugins.withId("org.jetbrains.kotlin.jvm") {
        jvmUnitTests.configure { dependsOn("$modulePath:test") }
        debugUnitTests.configure { dependsOn("$modulePath:test") }
    }
    plugins.withId("com.android.library") {
        debugUnitTests.configure { dependsOn("$modulePath:testDebugUnitTest") }
    }
    plugins.withId("com.android.application") {
        debugUnitTests.configure {
            if (modulePath == ":app") {
                dependsOn(":app:testConsumerDebugUnitTest", ":app:testDeveloperDebugUnitTest")
            } else {
                dependsOn("$modulePath:testDebugUnitTest")
            }
        }
    }
}
