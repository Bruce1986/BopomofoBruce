import com.android.build.api.variant.BuildConfigField
import groovy.json.JsonSlurper

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

// 善解補充字典（ADR-0007），由 dict-src/bopomola/build_bopomola_dict.py 產生。
val supplementDictionary = "bopomola.dat"
val supplementDir = layout.projectDirectory.dir("dict-src/bopomola")

/**
 * 哪些 build type 要放補充字典。只有這裡決定：打包、載入清單、快取目錄名都看它，沒列到的就是沒有。
 *
 * owner 2026-12-25 裁決先只放測試版。正式啟用不是在這裡加上 "release" 就好，要先滿足 ADR-0007 Decision 第 6、7 點：
 * - 「動工前提之二」成立，或把「干擾常用詞串」整類移出字典並重跑門檻
 * - App 授權頁有它的署名
 * - owner 裁決要啟用
 */
val supplementBuildTypes = setOf("debug")

// 用 providers 讀，設定快取才會追蹤這個檔：直接讀的話，重新校準後目錄名仍是舊雜湊，裝置會一直用舊字典。
val supplementSha256: String =
    providers.fileContents(supplementDir.file("manifest.json")).asText.get().let {
        (JsonSlurper().parseText(it) as Map<*, *>)["dat_sha256"] as String
    }

/** 輸出到獨立目錄，不和 fetchChewingData 共用 src/main/assets/chewing/，兩個 task 的輸出才不會重疊。 */
abstract class CopySupplementDictionary : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val dictionary: RegularFileProperty

    /** CC BY-SA 要求署名跟著資料走。 */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val notice: RegularFileProperty

    @get:OutputDirectory abstract val assetsDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val dir = assetsDir.get().asFile
        dictionary.get().asFile.copyTo(dir.resolve("chewing/${dictionary.get().asFile.name}"), true)
        notice.get().asFile.copyTo(dir.resolve("licenses/bopomola-NOTICE.md"), true)
    }
}

val copySupplementDictionary by
    tasks.registering(CopySupplementDictionary::class) {
        dictionary = supplementDir.file(supplementDictionary)
        notice = supplementDir.file("NOTICE")
    }

androidComponents {
    onVariants { variant ->
        val hasSupplement = variant.buildType in supplementBuildTypes
        if (hasSupplement) {
            variant.sources.assets?.addGeneratedSourceDirectory(
                copySupplementDictionary,
                CopySupplementDictionary::assetsDir,
            )
        }
        fun field(name: String, value: String) =
            variant.buildConfigFields?.put(name, BuildConfigField("String", "\"$value\"", null))
        val builtIn = "word.dat,tsi.dat"
        field("CHEWING_DICTIONARIES", if (hasSupplement) "$builtIn,$supplementDictionary" else builtIn)
        field("SUPPLEMENT_CACHE_SUFFIX", if (hasSupplement) "-${supplementSha256.take(12)}" else "")
    }
}

android {
    namespace = "com.bopomofobruce.decoder.nativ"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        minSdk = 28
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")

        ndk {
            // libchewing JNI is only shipped on the ABIs we ship in :app.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }

        externalNativeBuild {
            cmake {
                // AGP passes CMAKE_ANDROID_ARCH_ABI / CMAKE_SYSTEM_NAME=Android
                // automatically per abiFilters entry; Corrosion (see
                // cmake/CMakeLists.txt) reads those to pick the matching Rust
                // target triple.
                // ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES：NDK r27 預設不開，arm64 的 libbpmf.so
                // LOAD segment 只有 0x1000 對齊，16 KB page 的裝置無法正常載入。r27 的
                // build/cmake/flags.cmake 在開啟時對 arm64-v8a／x86_64 加上
                // -Wl,-z,max-page-size=16384。CI 的「Verify packaged libbpmf.so ABIs」
                // 一併斷言打包進 APK 的 arm64 libbpmf.so 對齊。
                //
                // ANDROID_STL=none：專案只有 C（CMakeLists.txt 是 LANGUAGES C），Rust staticlib
                // 的原生依賴也只有 dl／log／unwind／m／c。先前的 c++_shared 讓 AGP 把
                // NDK 的 libc++_shared.so 打包進 APK，但沒有任何 .so 的 DT_NEEDED 需要它。
                arguments += listOf("-DANDROID_STL=none", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("cmake/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures { buildConfig = true }

    buildTypes {
        // The TEST-ONLY JNI bridge (cmake/src/bpmf_test_jni.c) is opted into
        // explicitly here, per build type, rather than inferred inside CMake
        // from CMAKE_BUILD_TYPE. AGP derives CMAKE_BUILD_TYPE by matching the
        // variant NAME against debug/release/relwithdebinfo/minsizerel and only
        // falls back to the debuggable flag for names matching none of them
        // (AOSP CreateCxxVariantModel.kt) — so a future debuggable build type
        // named e.g. "staging" would have received CMAKE_BUILD_TYPE=Debug and
        // silently shipped the bridge. Any new build type must make this choice
        // deliberately, and re-verify with
        // `nm -D libbpmf.so | grep nativeTest`. See ADR-0006 / devlog A10.
        debug {
            externalNativeBuild { cmake { arguments += "-DBPMF_BUILD_TEST_BRIDGE=ON" } }
        }
        release {
            externalNativeBuild { cmake { arguments += "-DBPMF_BUILD_TEST_BRIDGE=OFF" } }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":common"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit.jupiter.api)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testImplementation(libs.mockk)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

// Sole owner/producer of the src/main/assets/chewing directory itself
// (mkdir only, no network). Both fetchChewingData and any lint-only
// consumer depend on this, so exactly one task ever declares
// `outputs.dir("src/main/assets/chewing")` — avoiding a Gradle "overlapping
// outputs" validation failure that a second directory-owning task would
// trigger whenever both were scheduled in the same invocation (e.g.
// `./gradlew build`, which runs `lint` and `assembleDebug` together).
// See ADR-0006 / devlog A12.
val ensureChewingDataDir by tasks.registering {
    description = "Creates src/main/assets/chewing (no download) so consumers that only need the directory to exist — e.g. lint's asset model builder — don't require network access."
    val dir = layout.projectDirectory.dir("src/main/assets/chewing")
    outputs.dir(dir)
    doLast { dir.asFile.mkdirs() }
}

// Downloads + sha256-verifies the libchewing dictionary data into
// src/main/assets/chewing/ (see scripts/fetch_chewing_data.sh + ADR-0006).
// Wired ahead of asset merging so `assembleDebug` / instrumented tests are
// reproducible from a clean checkout without a manual step. Declares its
// outputs as the two specific files (not the whole directory, which
// ensureChewingDataDir already owns) so the two tasks don't have
// overlapping declared outputs even though ensureChewingDataDir always
// runs first via the explicit dependsOn below.
val fetchChewingData by tasks.registering(Exec::class) {
    description = "Downloads the prebuilt libchewing dictionary data (word.dat/tsi.dat)."
    dependsOn(ensureChewingDataDir)
    workingDir = projectDir
    // Windows does not honour the script's shebang, so starting it directly is expected to fail
    // there (ADR-0006; not observed on a Windows host); go through `bash` instead. Which `bash`
    // follows Windows' own executable search (which looks in System32 before PATH), so with WSL
    // enabled it is likely WSL's launcher rather than a Git Bash on PATH; whichever it is must
    // provide curl, unzip and sha256sum/shasum. macOS/Linux keep running the script directly. The
    // Windows branch has never been run on a Windows host — see ADR-0006.
    val isWindows = providers.systemProperty("os.name").get().startsWith("Windows")
    if (isWindows) {
        commandLine("bash", "scripts/fetch_chewing_data.sh")
    } else {
        commandLine("scripts/fetch_chewing_data.sh")
    }
    inputs.file("scripts/fetch_chewing_data.sh")
    outputs.file("src/main/assets/chewing/word.dat")
    outputs.file("src/main/assets/chewing/tsi.dat")
}

// K5's CHEWING_DATA_VERSION (Kotlin constant in ChewingDataPath.kt) and this script's own
// VERSION (scripts/fetch_chewing_data.sh) live in two languages with nothing tying them together
// at the language level — see the KDoc on CHEWING_DATA_VERSION. This task is the check that
// ties them together: a pure regex-extract-and-compare over the two source
// files already on disk, no network involved, so bumping one without the other now fails the
// build instead of silently shipping a cache-dir name that never matches its own asset content.
val verifyChewingDataVersionSync by tasks.registering {
    description =
        "Fails the build if CHEWING_DATA_VERSION (ChewingDataPath.kt) and VERSION " +
            "(fetch_chewing_data.sh) have drifted apart."
    val kotlinFile =
        layout.projectDirectory.file(
            "src/main/kotlin/com/bopomofobruce/decoder/nativ/ChewingDataPath.kt"
        )
    val shellFile = layout.projectDirectory.file("scripts/fetch_chewing_data.sh")
    inputs.file(kotlinFile)
    inputs.file(shellFile)

    doLast {
        val kotlinText = kotlinFile.asFile.readText()
        val shellText = shellFile.asFile.readText()

        val kotlinMatch =
            Regex("""private const val CHEWING_DATA_VERSION = "([^"]+)"""").find(kotlinText)
                ?: throw GradleException(
                    "verifyChewingDataVersionSync: could not find CHEWING_DATA_VERSION in " +
                        "${kotlinFile.asFile}"
                )
        val shellMatch =
            Regex("""^VERSION="([^"]+)"""", RegexOption.MULTILINE).find(shellText)
                ?: throw GradleException(
                    "verifyChewingDataVersionSync: could not find VERSION= in ${shellFile.asFile}"
                )

        val kotlinVersion = kotlinMatch.groupValues[1]
        val shellVersion = shellMatch.groupValues[1]

        if (kotlinVersion != shellVersion) {
            throw GradleException(
                "CHEWING_DATA_VERSION (ChewingDataPath.kt) = \"$kotlinVersion\" but VERSION " +
                    "(fetch_chewing_data.sh) = \"$shellVersion\" — these must be bumped " +
                    "together (see the KDoc on CHEWING_DATA_VERSION in ChewingDataPath.kt). " +
                    "Update whichever one is stale."
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Task wiring. Each task-name pattern below is matched exactly once and lists
// everything it needs in a single dependsOn, so the same pattern cannot drift
// between two copies of one matching block.
//
// fetchChewingData is NOT wired to preBuild: preBuild runs for every variant
// task graph, including plain-JVM `testDebugUnitTest`/`testReleaseUnitTest`
// (e.g. ChewingDataPathTest), which touch no assets and must be runnable
// offline from a clean checkout. See ADR-0006 / devlog A4.
//
// verifyChewingDataVersionSync, by contrast, needs no network (a pure regex
// over two files already on disk), so it is wired onto the Assets,
// assemble*/connected*/install* and unit-test patterns below — unit tests
// included — without pulling fetchChewingData's network dependency onto
// testDebugUnitTest's task graph. The lint pattern is the one pattern below
// that gets only fetchChewingData, not this check.
// ---------------------------------------------------------------------------

// package*Assets — NOT :decoder-native's own assembleDebug/assembleRelease
// lifecycle task — is what a downstream consumer (:app, via :decoder)
// actually schedules when it builds against this module as a regular AAR
// dependency. `--dry-run` evidence: both `:app:assembleDebug --dry-run`
// and `:app:assembleRelease --dry-run` schedule
// `:decoder-native:packageDebugAssets` but never
// `:decoder-native:assembleDebug`/`assembleRelease`. A prior round of this
// fix wired fetchChewingData only onto the assemble*/connected*/install*
// lifecycle tasks below and left package*Assets depending on the
// lightweight mkdir-only task — which meant a clean-checkout :app build
// packaged an *empty* assets/chewing/ directory; it only worked locally
// because word.dat/tsi.dat were already on disk from a previous fetch.
// package*Assets must therefore depend on the real fetch, not just the
// mkdir. For the same reason this is the only pattern that guards the
// downstream-AAR path against a CHEWING_DATA_VERSION / VERSION drift, so
// verifyChewingDataVersionSync is wired here too.
//
// package*Assets is ALSO what AGP unconditionally wires
// lintAnalyzeDebugUnitTest/lintAnalyzeDebugAndroidTest to (for the
// compiled test artifacts' resource classpath) — that wiring lives inside
// AGP and this build script cannot sever it. Since it is the same task
// instance either way, making package*Assets depend on the real fetch
// means `:lint` now transitively requires network too. That is an
// accepted, deliberate trade-off, not an oversight: APK correctness
// outranks lint being offline-runnable. See ADR-0006 for the record of
// this decision (downgraded from "solved" to "known trade-off").
tasks.matching { it.name.contains("Assets") }.configureEach {
    dependsOn(ensureChewingDataDir, fetchChewingData, verifyChewingDataVersionSync)
}

// lint's own model-builder tasks (lintAnalyzeDebug, generateDebugLintReportModel — as opposed
// to lintAnalyzeDebugUnitTest/lintAnalyzeDebugAndroidTest, which reach the assets dir
// transitively through package*Assets above) also read src/main/assets/chewing directly and do
// NOT contain "Assets" in their task name, so Gradle's task-validation still flags them as an
// "implicit dependency" without this. Wiring them straight to fetchChewingData (not just
// ensureChewingDataDir) is consistent with the accepted trade-off above: :lint already requires
// network transitively via package*Assets, so there is no remaining "keep lint offline" case
// left to preserve by splitting these two off onto the mkdir-only task.
//
// The "Lint" substring also matches the custom-lint-rule compile/publishing tasks (compileLint,
// compileLintChecks, prepareLintJarForPublish, bundle*LocalLintAar). This module ships no lint
// rules, those tasks never read the assets dir, and wiring them to fetchChewingData would make
// them need network for nothing — so they are excluded explicitly.
val lintPublishingTasks = setOf("compileLint", "compileLintChecks", "prepareLintJarForPublish")
val localLintAarTask = Regex("bundle\\w*LocalLintAar")

tasks
    .matching {
        it.name.contains("Lint", ignoreCase = true) &&
            it.name !in lintPublishingTasks &&
            !localLintAarTask.matches(it.name)
    }
    .configureEach { dependsOn(fetchChewingData) }

// Tasks that actually produce or install a real artifact also get
// fetchChewingData and verifyChewingDataVersionSync wired in directly.
//
// For fetchChewingData this is redundant with the Assets-matching block
// above (assemble*/connected*/install* all pull in package*Assets
// transitively) but is kept as an explicit, self-documenting safety net:
// this line is what keeps fetchChewingData in those task graphs
// independent of how AGP wires package*Assets in a future version. What CI
// checks is the outcome, for assembleDebug only — the "Verify packaged
// libbpmf.so ABIs" step in .github/workflows/ci.yml also fails if the debug
// APK does not contain both dictionary files. The task graph
// itself (`--dry-run` on `:decoder-native:connectedAndroidTest` listing
// fetchChewingData) has only ever been checked by hand.
//
// For verifyChewingDataVersionSync it is the same kind of redundant safety
// net: these tasks already reach the check through package*Assets, and this
// line keeps it on the in-module assemble paths — a manual `./gradlew
// assembleRelease` before signing/upload, or `assembleDebug` alone —
// independent of how AGP wires package*Assets. That matters most for
// release: CI runs testDebugUnitTest right after assembleDebug in the same
// job, but never runs assembleRelease or testReleaseUnitTest, so no CI step
// would notice if the release path lost both routes to the check.
tasks
    .matching {
        it.name == "assembleDebug" ||
            it.name == "assembleRelease" ||
            it.name.startsWith("connected") ||
            it.name.startsWith("install")
    }
    .configureEach { dependsOn(fetchChewingData, verifyChewingDataVersionSync) }

// Unit tests get only the version-sync check, never the fetch: they must stay runnable offline
// from a clean checkout (see the preBuild note at the top of this section).
// `:decoder-native:testDebugUnitTest --dry-run` schedules verifyChewingDataVersionSync but not
// fetchChewingData (actual output: docs/devlog/w1a-decoder-native-20260810-1504.md, section
// "紅綠實測（P2）").
tasks
    .matching { it.name == "testDebugUnitTest" || it.name == "testReleaseUnitTest" }
    .configureEach { dependsOn(verifyChewingDataVersionSync) }
