package com.bopomofobruce.decoder.nativ

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bopomofobruce.decoder.nativ.testbridge.BpmfTestBridge
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * DEVPLAN W1-A on-device acceptance test: `libbpmf.so` initializes against the real chewing
 * dictionary data and returns non-empty candidates for a real bopomofo input, on a real device —
 * not the JVM unit test host.
 */
@RunWith(AndroidJUnit4::class)
class BpmfNativeSmokeTest {
    @Test
    fun bpmfInit_withExtractedDictionaryData_succeeds() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dataPath = getDataPath(context)

        val handle = BpmfTestBridge.nativeTestInit(dataPath)
        try {
            assertNotEquals("bpmf_init() returned a null handle (0)", 0L, handle)
        } finally {
            BpmfTestBridge.nativeTestFree(handle)
        }
    }

    @Test
    fun bpmfInit_withMissingDictionaryData_returnsNullHandle() {
        // Q1 (Opus tracer round 12): bpmf.h documents that bpmf_init() returns NULL when
        // word.dat/tsi.dat are not both present and readable under data_path, but libchewing's
        // own chewing_new3() never returns NULL for that case — it silently falls back to a
        // built-in "mini" dictionary (verified against the vendored capi/src/io.rs /
        // editor/mod.rs). Without bpmf_init()'s own self-check (added in round 12), a missing
        // data_path dictionary would hand back a "valid"
        // handle that quietly returns near-empty candidates forever — exactly the silent-failure
        // mode W2-A cannot tell apart from "no matching candidates for this input".
        //
        // Points bpmf_init() at a real, empty, readable directory (NOT the extracted dictionary
        // path from getDataPath()) so word.dat/tsi.dat genuinely do not exist there.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val emptyDir = File(context.cacheDir, "bpmf-missing-dict-test")
        emptyDir.deleteRecursively()
        check(emptyDir.mkdirs()) { "could not create empty test dir: $emptyDir" }

        try {
            val handle = BpmfTestBridge.nativeTestInit(emptyDir.absolutePath)
            try {
                assertEquals(
                    "expected bpmf_init() to return NULL (0) when the dictionary files are " +
                        "missing from data_path, got handle=$handle",
                    0L,
                    handle,
                )
            } finally {
                // Safe even if handle is already 0 — bpmf_free() documents NULL as a no-op.
                BpmfTestBridge.nativeTestFree(handle)
            }
        } finally {
            emptyDir.deleteRecursively()
        }
    }

    @Test
    fun bpmfInput_forNiHao_returnsNonEmptyCandidates() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dataPath = getDataPath(context)

        val handle = BpmfTestBridge.nativeTestInit(dataPath)
        assertNotEquals(0L, handle)
        try {
            // Candidate order is pinned by cmake/test/bpmf_host_test.c; here it only has to be the
            // real dictionary talking, through a real device.
            val candidates = BpmfTestBridge.nativeTestInput(handle, "ㄋㄧˇㄏㄠˇ")

            assertTrue(
                "expected at least one candidate for 你好, got ${candidates.toList()}",
                candidates.isNotEmpty(),
            )
            assertTrue(
                "expected every candidate to be non-blank, got ${candidates.toList()}",
                candidates.all { it.isNotBlank() },
            )
            assertEquals("你好", candidates.first())
            assertTrue("expected 你 in ${candidates.toList()}", candidates.contains("你"))

            // Exercise bpmf_commit() too (part of the acceptance criteria's "no leak" spirit:
            // touch every function in the same handle lifecycle the real :decoder will use).
            BpmfTestBridge.nativeTestCommit(handle, 0)
        } finally {
            BpmfTestBridge.nativeTestFree(handle)
        }
    }

    @Test
    fun bpmfInput_forUnmappedCharacters_failsClosedWithNoCandidates() {
        // Negative case for the "fail closed" contract (bpmf.h): a string containing characters
        // outside the bopomofo/tone mapping table must return zero candidates, not silently
        // fall back to whatever was previously composed. Proves the fail-closed path in
        // bpmf_wrapper.c's bopomofo_key_for() < 0 branch actually fires and actually surfaces as
        // "no candidates" through the full JNI round-trip, not just NULL-vs-"" at the C level.
        //
        // Deliberately a *mixed* valid-prefix + unmapped-suffix input ("ㄏㄠˇ" + "x"), not pure
        // garbage: an all-ASCII input like "abc" never presses a single mapped key at all, so the
        // composition stays empty and returns 0 candidates regardless of whether the fail-closed
        // check even runs — that would not actually catch a regression that deleted the
        // fail-closed branch (verified: disabling the `key < 0` early-return locally still left
        // this suite green for "abc"). "ㄏㄠˇx" has already-committed real candidates (hao3) by
        // the time the unmapped 'x' is hit, so fail-closed has to actively discard them.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dataPath = getDataPath(context)

        val handle = BpmfTestBridge.nativeTestInit(dataPath)
        assertNotEquals(0L, handle)
        try {
            val candidates = BpmfTestBridge.nativeTestInput(handle, "ㄏㄠˇx")
            assertEquals(
                "expected fail-closed (zero candidates) once an unmapped character appears, " +
                    "even with an already-valid hao3 prefix; got ${candidates.toList()}",
                0,
                candidates.size,
            )
        } finally {
            BpmfTestBridge.nativeTestFree(handle)
        }
    }

    @Test
    fun bpmfInput_forFirstToneSyllable_commitsPendingSyllableNotPreviousOne() {
        // E2 regression test: DaChen KEY_SPACE == Bopomofo::TONE1 (see vendored
        // cmake/libchewing/src/editor/zhuyin_layout/standard.rs). "ㄍㄨㄥ" (gong, first tone/陰平)
        // carries no diacritic mark at all, so it must be committed by bpmf_input()'s own
        // end-of-buffer flush rather than an explicit tone keystroke. Preceding it with an
        // already tone-marked syllable ("ㄋㄧˇ" = nǐ, third tone) that would auto-commit on its
        // own tone key reproduces the exact failure mode from the finding: before the fix, the
        // trailing "ㄍㄨㄥ" stayed an uncommitted pending buffer and the candidate window opened
        // on nǐ instead, returning nǐ's candidates (你/妳/...) with no error signal at all — every
        // candidate still non-blank, so a naive "non-empty + non-blank" assertion would not have
        // caught it.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dataPath = getDataPath(context)

        val handle = BpmfTestBridge.nativeTestInit(dataPath)
        assertNotEquals(0L, handle)
        try {
            val candidates = BpmfTestBridge.nativeTestInput(handle, "ㄋㄧˇㄍㄨㄥ")

            assertTrue(
                "expected at least one candidate for gong1, got ${candidates.toList()}",
                candidates.isNotEmpty(),
            )
            // The sentence must have both syllables: losing gong1 would leave only 你.
            assertEquals(
                "expected a two-character sentence, got ${candidates.toList()}",
                2,
                candidates.first().length,
            )
        } finally {
            BpmfTestBridge.nativeTestFree(handle)
        }
    }

    @Test
    fun bpmfInput_calledRepeatedlyOnSameHandle_recyclesBufferAcrossOwnershipBranches() {
        // Q3 (Opus tracer round 12): no existing test ever called bpmf_input() more than once on
        // the SAME handle, so the `free(handle->last_candidates)` recycle path at the top of
        // bpmf_input() (bpmf_wrapper.c) had never actually executed — that is exactly the
        // invariant bpmf.h spends ~40 lines documenting (heap-owned string valid "until the NEXT
        // bpmf_input() call... or bpmf_free(), whichever comes first"). A future change that
        // stashes the static-buffer branch into handle->last_candidates too, or gets the
        // free-then-replace order wrong, produces a double-free / use-after-free — and every
        // existing test would still stay green, because none of them re-enter bpmf_input() on a
        // live handle.
        //
        // This drives three calls on one handle, deliberately alternating ownership branches:
        //   1. "ㄋㄧˇㄏㄠˇ" -> real candidates (heap-owned last_candidates gets allocated)
        //   2. "ㄏㄠˇx"     -> fail-closed, 0 candidates (static kEmptyCandidates branch; the
        //                      heap buffer from call 1 must be freed on entry, not leaked)
        //   3. "ㄋㄧˇㄍㄨㄥ" -> real candidates again (must allocate fresh heap memory, not reuse
        //                      or double-free anything from call 1)
        // Also exercises chewing_Reset(): call 3's candidates must be for its own two syllables
        // only, proving call
        // 2 (and call 1's leftover composition state) was actually cleared, not just the buffer.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dataPath = getDataPath(context)

        val handle = BpmfTestBridge.nativeTestInit(dataPath)
        assertNotEquals(0L, handle)
        try {
            val first = BpmfTestBridge.nativeTestInput(handle, "ㄋㄧˇㄏㄠˇ")
            assertEquals("你好", first.first())

            val second = BpmfTestBridge.nativeTestInput(handle, "ㄏㄠˇx")
            assertEquals(
                "expected fail-closed (zero candidates) for call 2 (ㄏㄠˇx) on the SAME handle " +
                    "that just held real candidates, got ${second.toList()}",
                0,
                second.size,
            )

            val third = BpmfTestBridge.nativeTestInput(handle, "ㄋㄧˇㄍㄨㄥ")
            assertTrue(
                "expected at least one candidate for call 3 (gong1), got ${third.toList()}",
                third.isNotEmpty(),
            )
            assertEquals(
                "call 3 must be ㄋㄧˇㄍㄨㄥ alone, without the 好 of call 1; got ${third.toList()}",
                2,
                third.first().length,
            )
            assertFalse(
                "call-1/call-2 leftover in ${third.toList()}",
                third.any { it.contains('好') || it.contains('郝') },
            )
        } finally {
            BpmfTestBridge.nativeTestFree(handle)
        }
    }

    @Test
    fun bpmfInput_withIncompleteOrUnknownSyllable_returnsZeroCandidates() {
        // bpmf.h promises zero candidates when any syllable is unfinished or unknown. The full
        // table
        // of such inputs is in cmake/test/bpmf_host_test.c; these are the two kinds libchewing
        // itself
        // does not report: a discarded syllable ("ㄖㄨ", "ㄅㄧㄤˋ") and a kept literal symbol ("ㄏ").
        // "ㄑ" looks like the latter but is a real first-tone syllable (ㄑ, 胠) and must not be
        // zeroed.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dataPath = getDataPath(context)

        val handle = BpmfTestBridge.nativeTestInit(dataPath)
        assertNotEquals(0L, handle)
        try {
            val zeroInputs = listOf("ㄋㄧˇㄏ", "ㄏ", "ˇ", "ㄋㄧˇˇ", "ㄋㄧˇㄖㄨ", "ㄅㄧㄤˋㄋㄧˇ", "ㄋㄧˇㄖㄨ ㄏㄠˇ")
            for (input in zeroInputs) {
                val candidates = BpmfTestBridge.nativeTestInput(handle, input)
                assertEquals(
                    "expected zero candidates for \"$input\", got ${candidates.toList()}",
                    0,
                    candidates.size,
                )
            }

            val ru = BpmfTestBridge.nativeTestInput(handle, "ㄋㄧˇㄖㄨˊ")
            assertEquals("got ${ru.toList()}", 2, ru.first().length)

            // Past the 39-syllable limit the sentence covers the first 39 (see bpmf.h).
            val long = BpmfTestBridge.nativeTestInput(handle, "ㄋㄧˇ".repeat(45))
            assertEquals("got ${long.toList()}", 39, long.first().length)

            val qi = BpmfTestBridge.nativeTestInput(handle, "ㄑ")
            assertTrue(
                "expected 胠 among the candidates for ㄑ, got ${qi.toList()}",
                qi.contains("胠"),
            )

            val afterwards = BpmfTestBridge.nativeTestInput(handle, "ㄋㄧˇㄏㄠˇ")
            assertEquals("你好", afterwards.first())
        } finally {
            BpmfTestBridge.nativeTestFree(handle)
        }
    }
}
