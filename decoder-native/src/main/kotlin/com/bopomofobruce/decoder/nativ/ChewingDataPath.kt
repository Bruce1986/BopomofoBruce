package com.bopomofobruce.decoder.nativ

import android.content.Context
import android.content.res.AssetManager
import java.io.File
import java.io.IOException

/*
 * File overview (a plain comment, not KDoc, so it does not attach to the constant below).
 *
 * `libbpmf.so` needs a readable filesystem directory containing the chewing dictionary files
 * (`word.dat`, `tsi.dat`) — it cannot read them straight out of the APK's compressed assets. This
 * extracts them once into a versioned subdirectory of [Context.getCacheDir] and returns that
 * subdirectory's path.
 *
 * `bpmf_init()` (see `cmake/include/bpmf.h`) only needs this directory to be *readable* — `bpmf.h`
 * documents `data_path` as syspath-only, and W1-A deliberately passes NULL as libchewing's userpath
 * (no built-in user dictionary), so nothing libchewing-side ever writes into this directory.
 * [Context.getCacheDir] being writable is a requirement of *this function's own* extraction
 * (copying assets in, atomically renaming `.tmp` files into place — see [extractChewingData]'s
 * KDoc), not a requirement `bpmf_init()` imposes.
 *
 * The path [getDataPath] returns is meant only to be passed to `bpmf_init()` (see
 * `cmake/include/bpmf.h`); `:decoder` (W2-A) is expected to call [getDataPath] once per process and
 * pass the result straight through.
 */
private const val CHEWING_ASSET_SUBDIR = "chewing"
private const val CHEWING_CACHE_DIR_PREFIX = "chewing-"

/**
 * Must be bumped in lockstep with `VERSION` in `decoder-native/scripts/fetch_chewing_data.sh` every
 * time that script's `VERSION` changes (i.e. every time the packaged `word.dat`/`tsi.dat` content
 * changes). The two live in different languages (Kotlin vs. bash) and are consumed at different
 * times (this one at app-compile time, the script's at CI/dev-machine asset-fetch time), so nothing
 * ties them together at the language level; instead the `verifyChewingDataVersionSync` task in
 * `decoder-native/build.gradle.kts` regex-compares the two literals and fails the build on drift
 * (wired onto `testDebugUnitTest`/`testReleaseUnitTest`, every task whose name contains `Assets`,
 * `assembleDebug`/`assembleRelease`, and the `connected*`/`install*` tasks — see that file).
 *
 * Why this exists at all (K5): [extractChewingData] only checks "does the file already exist at its
 * final cache path" — it has no way to tell "cached word.dat" apart from "this app version's
 * word.dat". Folding the data version into the cache directory name means an app upgrade that ships
 * new dictionary data gets a brand-new, never-before-seen directory name, so the "already
 * extracted" fast path can never accidentally match stale content from a previous app version's
 * cacheDir (which Android preserves across app upgrades).
 */
private const val CHEWING_DATA_VERSION = "2026.3.22"

/** 目錄名也帶補充字典的雜湊：它的檔名固定，重新校準後若目錄名不變，已安裝的裝置會一直用舊檔（同上面 K5）。沒有內附時是空字串。 */
private val CHEWING_CACHE_DIR_NAME =
    "$CHEWING_CACHE_DIR_PREFIX$CHEWING_DATA_VERSION${BuildConfig.SUPPLEMENT_CACHE_SUFFIX}"

/**
 * 要載入哪些字典，順序就是同讀音時候選的先後。整個 App 只有這一份清單（由 `build.gradle.kts` 依 build type 決定）：[getDataPath] 用它檢查檔案，
 * `bpmf_init()` 用它載入。要停用一份字典，改 `build.gradle.kts` 那一處就好。
 *
 * [getDataPath] checks for them after extraction so a build that forgot to package them fails here
 * with the missing file named, not later when `bpmf_init()` returns NULL without saying which file
 * was absent.
 */
val CHEWING_DICTIONARIES: List<String> = BuildConfig.CHEWING_DICTIONARIES.split(",")

/** Serializes [extractChewingData] calls — see its KDoc for why. */
private val extractionLock = Any()

/**
 * Convenience wrapper for production callers: extracts into `context.cacheDir/chewing-$VERSION`
 * (see [CHEWING_DATA_VERSION]) and deletes any sibling `chewing-*` directories left behind by a
 * previous app version's data — see [deleteStaleChewingCacheDirs].
 *
 * @throws IOException if the app has no cache directory, if copying an asset fails, or if any of
 *   [CHEWING_DICTIONARIES] is not a regular file in the data directory afterwards (normally because
 *   it was not packaged under the APK's `chewing/` assets).
 * @throws IOException if the data directory cannot be created, which a full disk can also cause
 *   (see [extractChewingData]).
 */
fun getDataPath(context: Context): String {
    // getCacheDir() is a platform type here; check it explicitly so a null surfaces as a named
    // IOException instead of an unexplained NullPointerException in deleteStaleChewingCacheDirs.
    val cacheDir: File =
        context.cacheDir ?: throw IOException("Android cache directory is not available")
    deleteStaleChewingCacheDirs(cacheDir)
    val dataDir = extractChewingData(context.assets, File(cacheDir, CHEWING_CACHE_DIR_NAME))
    val missing = CHEWING_DICTIONARIES.filterNot { File(dataDir, it).isFile }
    if (missing.isNotEmpty()) {
        throw IOException(
            "Required chewing dictionary files missing or not regular files in $dataDir " +
                "(not packaged under the APK's chewing/ assets?): " +
                missing.joinToString()
        )
    }
    return dataDir.absolutePath
}

/**
 * Deletes every `chewing-*` directory directly under [cacheDir] other than the current
 * [CHEWING_CACHE_DIR_NAME] — leftovers from a previous app version's dictionary data (see K5 note
 * on [CHEWING_DATA_VERSION]). [Context.getCacheDir] is preserved across app upgrades by the
 * platform, so without this, an upgrade that bumps the dictionary version would leave the old
 * version's directory on disk forever (unbounded growth), never read again once
 * [CHEWING_CACHE_DIR_NAME] changes name.
 *
 * Deliberately best-effort: a directory that fails to delete (e.g. a permission or I/O error) is
 * left behind rather than throwing — going stale on disk is a bounded space leak (retried on every
 * call), not a correctness problem, since [getDataPath] never reads from it again once the current
 * version's directory exists.
 */
private fun deleteStaleChewingCacheDirs(cacheDir: File) {
    val staleDirs =
        cacheDir.listFiles { file ->
            file.isDirectory &&
                file.name.startsWith(CHEWING_CACHE_DIR_PREFIX) &&
                file.name != CHEWING_CACHE_DIR_NAME
        } ?: return
    for (staleDir in staleDirs) {
        staleDir.deleteRecursively()
    }
}

/**
 * Copies every file under the `chewing/` assets directory into [targetDir], creating it if needed.
 *
 * Self-healing / idempotent **only against a killed process retrying against the SAME [targetDir]
 * with the SAME asset content** — never against the asset content itself changing (e.g. an app
 * upgrade shipping a new dictionary version) while [targetDir] stays the same. This function has no
 * way to detect "the file at this final name is stale, not just present"; it treats final-name
 * presence as proof of completeness, full stop (see K5 — [getDataPath] is what actually handles the
 * "content changed" case, by giving each dictionary version its own [targetDir] name so this
 * function's "does the final name already exist" check can never fire against stale content).
 *
 * Self-healing / idempotent by construction, not by inspection: each asset is copied into a sibling
 * `<name>.tmp` file first, then atomically moved into place with [File.renameTo]. A file is only
 * ever considered "already extracted" by the FINAL name existing — never by inspecting its length —
 * because the final name can only come into existence via a completed rename. A process kill
 * mid-copy (e.g. low-memory kill) can therefore only ever leave behind an orphaned `.tmp` file,
 * never a truncated file at the final name; the next call harmlessly overwrites that `.tmp` and
 * retries. (No fsync is done before the rename, so a power loss or kernel crash — unlike a process
 * kill — could still leave a short file at the final name; that case is not handled.) If the copy
 * throws (e.g. disk full) or the rename itself fails (reported as an [IOException]), the `.tmp`
 * file is deleted on a best-effort basis and the error propagates — no partial state is left at the
 * final name either way. An orphaned `.tmp` can still be left when no cleanup runs at all (a
 * process kill, power loss or kernel crash) or when that best-effort delete fails; the next call
 * overwrites it in all of these cases.
 *
 * Synchronized on [extractionLock]: without it, two threads racing this call for the first time
 * could both observe the final file missing, then interleave writes into (or one truncate the
 * other's) the same `.tmp` path before either renames.
 *
 * **The guarantees above hold within a single process only.** [extractionLock] is an ordinary JVM
 * monitor, so two processes each get their own instance and neither blocks the other; they can
 * interleave writes into the same `.tmp` path and then both rename, atomically publishing
 * half-written content under the final name. No module currently declares `android:process`
 * (checked across all seven manifests), so this is not reachable today — but if the IME service is
 * ever split into its own process, this must move to a file lock
 * ([java.nio.channels.FileChannel.lock]) or the extraction must be funnelled through a single
 * designated component.
 *
 * Kept independent of [Context] (takes [AssetManager] + [File] directly) so it's testable as a
 * plain JVM unit test with a mocked [AssetManager], without needing Robolectric.
 */
fun extractChewingData(assets: AssetManager, targetDir: File): File =
    synchronized(extractionLock) {
        // 用 isDirectory 而不是 exists()：同一路徑若已經是一個普通檔案，exists() 為 true 會讓
        // 這道檢查整個短路，接著在複製迴圈裡以「Not a directory」的 FileNotFoundException
        // 失敗，而不是這裡明確的訊息。最後一次 isDirectory 容忍鎖外的建立者（另一個行程
        // 或不經此函式的程式）剛好先建好目錄。
        if (!targetDir.isDirectory && !targetDir.mkdirs() && !targetDir.isDirectory) {
            throw IOException("Could not create chewing data dir: $targetDir")
        }

        // Copies whatever is under chewing/, without checking for specific names: the required
        // word.dat/tsi.dat check lives in getDataPath() (CHEWING_DICTIONARIES), which throws
        // IOException naming the missing file, so callers that go through getDataPath() never get a
        // silent success. Assumes chewing/ holds only flat files (what fetch_chewing_data.sh
        // writes); a subdirectory there would make assets.open() throw and abort the whole copy.
        val assetNames = assets.list(CHEWING_ASSET_SUBDIR) ?: emptyArray()
        for (name in assetNames) {
            val target = File(targetDir, name)
            if (target.exists()) {
                continue
            }
            val tmp = File(targetDir, "$name.tmp")
            try {
                assets.open("$CHEWING_ASSET_SUBDIR/$name").use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                if (!tmp.renameTo(target)) {
                    throw IOException("Could not rename $tmp to $target")
                }
            } catch (e: Throwable) {
                // Best-effort cleanup of the half-written .tmp (e.g. a disk-full IOException from
                // copyTo would otherwise leave a partial copy occupying the very space that ran
                // out). The original error always propagates: delete() returning false is
                // ignored (the .tmp is then left for the next call to overwrite), and an exception
                // thrown by delete() itself is attached to the original as suppressed.
                runCatching { tmp.delete() }.exceptionOrNull()?.let(e::addSuppressed)
                throw e
            }
        }
        targetDir
    }
