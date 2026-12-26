/*
 * BopomofoBruce native decoder wrapper — thin C API on top of libchewing.
 *
 * This is the ONLY public surface `decoder-native` exposes (DEVPLAN W1-A).
 * `:decoder` (W2-A) is expected to JNI-bind exactly these four functions;
 * nothing else from libchewing is re-exported — enforced (not just intended)
 * by a `--version-script` linker map (cmake/src/bpmf.map.in, applied in
 * cmake/CMakeLists.txt): `nm -D --defined-only` on the release `.so`
 * verifies exactly `bpmf_commit`/`bpmf_free`/`bpmf_init`/`bpmf_input` and
 * nothing else — no `chewing_*` symbol, no Rust-mangled dependency symbol —
 * on both shipping ABIs. See the 20260811 devlog entry (R1) for the
 * measured before/after symbol counts; before that fix, `corrosion_import_
 * crate`'s staticlib link had no visibility control and this .so re-exported
 * libchewing's entire ~130-function C API plus ~3400 Rust-mangled symbols
 * from its dependency tree.
 *
 * Thread-safety contract:
 *   - This handle is NOT thread-safe. Every call on a given handle (from
 *     bpmf_init() through bpmf_free()) must be serialised onto a single
 *     dispatcher/thread — mirrors the contract ZhuyinDecoder.kt states at
 *     the Kotlin level (common/src/main/kotlin/com/bopomofobruce/common/
 *     ZhuyinDecoder.kt: "實作不保證 thread-safe, ... serialise"). Do NOT add
 *     a mutex inside BpmfHandle to compensate — that would duplicate the
 *     caller-side serialisation instead of replacing it.
 *
 * Ownership / memory contract:
 *   - bpmf_init() returns an opaque handle owned by the caller. Pass it to
 *     every subsequent call; release it exactly once with bpmf_free().
 *   - bpmf_input() writes a NUL-terminated UTF-8 string into *candidates_out
 *     (candidates joined by '\n'; see its own comment for the order). In EVERY case the caller must treat the returned pointer
 *     as READ-ONLY — never write through it, never free() it directly
 *     (unlike libchewing's `chewing_cand_String`, whose result the caller
 *     must chewing_free(); keeping ownership in the handle here
 *     avoids a 5th "free string" function the DEVPLAN spec doesn't ask
 *     for). Its allocation and lifetime differ by how many candidates were
 *     returned, and both matter to a caller planning any in-place
 *     modification (e.g. splitting the '\n'-joined string into substrings
 *     by writing NUL bytes over the separators):
 *       - Count > 0: the pointer is a genuinely heap-allocated string owned
 *         by the handle. It stays valid until the NEXT bpmf_input() call on
 *         the same handle, or until bpmf_free() on that handle — whichever
 *         comes first.
 *       - Count == 0: *candidates_out is set to an empty string (""), but
 *         that pointer is NOT guaranteed to be heap-allocated or
 *         handle-owned — it may instead point at a `static const`,
 *         process-lifetime string shared across ALL handles and ALL calls
 *         (see bpmf_wrapper.c's kEmptyCandidates). Writing to it (even a
 *         single NUL byte, e.g. an in-place '\n'-splitting routine that
 *         doesn't special-case the empty string) is undefined behaviour —
 *         on most platforms it will SIGSEGV because `.rodata` is
 *         non-writable, but must not be relied upon; its "lifetime" is
 *         effectively the whole process, not "until the next bpmf_input()
 *         call", because it may not belong to this handle at all.
 *     The one guarantee that holds identically in both cases: the caller
 *     must never free() the returned pointer, in either case.
 */

#ifndef BOPOMOFOBRUCE_BPMF_H
#define BOPOMOFOBRUCE_BPMF_H

#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * Creates a decoder instance backed by libchewing.
 *
 * `dictionaries` lists the files under `data_path` to load, comma-separated
 * (e.g. "word.dat,tsi.dat"). For words with the same reading, candidates from
 * an earlier file come first. This list is the only place that decides what
 * is loaded: a listed file that is missing makes bpmf_init() fail, because
 * libchewing itself would only log it and carry on without that dictionary.
 *
 * `data_path` must be a readable, absolute filesystem directory containing
 * the extracted chewing dictionary files (word.dat, tsi.dat — see
 * ChewingDataPath.kt's getDataPath()). It is passed to libchewing as
 * syspath only. userpath is passed as NULL: libchewing's userpath is a
 * *file* path (not a directory — see capi/include/chewing.h), and W1-A
 * deliberately does not enable libchewing's built-in user dictionary at
 * all (with a NULL userpath libchewing still runs its user-dictionary
 * init on its default userphrase path, which may create a chewing.dat
 * there, but never attaches the result to the dictionary stack — see
 * capi/src/io.rs's chewing_new3() and editor/mod.rs's
 * Editor::chewing()). Personal-phrase learning/storage is W2-A's
 * responsibility (a Room-backed dictionary per DEVPLAN), not libchewing's.
 * `data_path` therefore only needs to be readable, not writable.
 *
 * Returns NULL on failure: a NULL argument, an empty list, a name in it that
 * is empty or contains '/', a listed name that is not a readable regular file
 * directly under `data_path`, or
 * malloc failure.
 *
 * IMPLEMENTATION NOTE (why this is true, not aspirational): libchewing's own
 * chewing_new3() never returns NULL for missing/corrupt dictionaries — when
 * neither word.dat nor tsi.dat loads it silently falls back to a tiny
 * built-in "mini" dictionary instead (verified
 * against the vendored capi/src/io.rs and editor/mod.rs's Editor::chewing()).
 * That fallback dictionary is NOT empty (verified on-device: it returns real
 * candidates for common syllables), so a "does this syllable produce any
 * candidates" self-check cannot detect it — bpmf_init() instead checks
 * directly, before calling into libchewing at all, that every listed file
 * exists and is readable under `data_path`. This catches the
 * "missing" half of "dictionaries missing/corrupt" deterministically. It does
 * NOT catch "present but corrupt" — a corrupt word.dat/tsi.dat that exists on
 * disk still passes this check (libchewing then falls back to its silent mini
 * dictionary only if neither file loads; one unparsable file just leaves the
 * other in use, and a corrupt-but-parsable file loads as if it were fine);
 * there is no public libchewing C API this wrapper can use
 * to detect that case (no dictionary-metadata/introspection function is
 * exported). This residual gap is recorded in the devlog as a known
 * limitation, not silently left undocumented.
 */
void* bpmf_init(const char* data_path, const char* dictionaries);

/**
 * Converts a zhuyin (bopomofo) buffer, e.g. "ㄋㄧˇㄏㄠˇ", and returns the
 * candidates for it.
 *
 * Order:
 *   1. The whole buffer converted as a sentence ("你好").
 *   2. The phrases that start at the FIRST syllable, longest first ("妳好",
 *      then "你", "妳", ...). The sentence is not repeated here.
 *
 * Every candidate starts at the first syllable and has exactly one character
 * per syllable, so its length in code points says how many leading syllables
 * it stands for. A caller that picks a shorter candidate commits that part
 * and calls bpmf_input() again with the syllables that are left. (One
 * character per syllable holds for all 186,513 entries of the pinned
 * word.dat/tsi.dat, checked 2026-12-25; a dictionary added later must keep it.)
 *
 * `zhuyin` is UTF-8, each syllable made of consonant/vowel bopomofo
 * characters (U+3105-U+3129) optionally followed by an explicit tone mark
 * (U+02CA/U+02C7/U+02CB/U+02D9 for tone 2/3/4/5). First tone (陰平) has no
 * diacritic in standard zhuyin orthography and is committed by an ASCII
 * space (U+0020, ' ') immediately after the syllable's bopomofo characters —
 * mirroring libchewing's own DaChen keyboard layout, where the space bar IS
 * the tone-1 key (see vendored cmake/libchewing/src/editor/zhuyin_layout/
 * standard.rs). The space is optional after the last syllable, and does
 * nothing after a syllable that already carries a tone mark or where nothing
 * has been typed yet.
 *
 * Until a tone mark or a space ends the syllable, a bopomofo character
 * replaces the earlier one of the same kind (initial, medial or final):
 * "ㄏㄋㄧˇ" is read as "ㄋㄧˇ". For the same reason a first-tone syllable
 * without its space merges with what follows: "ㄍㄨㄥㄖㄣˊ" is read as "ㄖㄨㄣˊ",
 * not as ㄍㄨㄥ + ㄖㄣˊ. A tone mark typed where no syllable has been started
 * is absorbed by the next syllable ("ㄋㄧˇˇㄏㄠˇ" is read as "ㄋㄧˇㄏㄠˇ").
 *
 * Returns the candidate count and writes the joined string to
 * *candidates_out (see ownership contract above).
 *
 * Returns 0 with *candidates_out set to "" (never NULL) if
 *   - `handle` or `zhuyin` is NULL, or memory runs out;
 *   - `zhuyin` has no syllable, or contains a character outside the mapping
 *     table;
 *   - any syllable in it is unfinished, or no single character has it as its
 *     reading, e.g. the "ㄏ" of "ㄋㄧˇㄏ" or the "ㄖㄨ" of "ㄋㄧˇㄖㄨ". libchewing
 *     would drop such a syllable or keep it as a literal symbol, and the
 *     sentence would not be what was typed.
 *
 * Two consequences of how libchewing accepts syllables:
 *   - It looks up single characters only, so a word is out of reach if one of
 *     its syllables is not some character's own reading, even though the word
 *     is in tsi.dat: 哆嗦 (ㄙㄨㄛ˙), 大夫 (ㄈㄨ˙), 公公 (ㄍㄨㄥ˙). 16 entries of the
 *     pinned dictionary are affected.
 *   - ㄑ and ㄟ are dictionary entries themselves, ranked before the characters
 *     with that reading (胠, 欸). So "ㄋㄧˇㄟ" is "你ㄟ", and while the user is
 *     still typing ㄑㄧㄥˇ, "ㄋㄧˇㄑ" is "你ㄑ".
 *
 * A caller feeding a live buffer therefore sees 0 for some mid-syllable
 * states, but 0 is NOT a reliable "user is mid-syllable" signal: many single
 * symbols are complete first-tone syllables in their own right (ㄓ, ㄕ, ㄧ).
 *
 * If `candidates_out` itself is NULL, returns 0 without dereferencing it.
 *
 * Length limit: only the first MAX_CHI_SYMBOL_LEN (39, per the vendored
 * chewing.h) syllables are converted, so for a longer buffer even the first
 * candidate stands for just those 39. The rest is checked for unmapped
 * characters only.
 */
size_t bpmf_input(void* handle, const char* zhuyin, char** candidates_out);

/**
 * Tells the decoder that the candidate at `index` (0-based, from the last
 * bpmf_input()) was chosen. It ends that result: a second call before the
 * next bpmf_input() is a no-op, and so is an index at or beyond the returned
 * count (which includes any negative value pushed through size_t).
 *
 * It currently has NO effect a caller can observe, and in particular nothing
 * is learned: later bpmf_input() results stay the same. The caller already
 * has the text and does not need it read back. Teaching libchewing the
 * chosen phrase is part of the personal-dictionary design (ADR-0007
 * 「動工前提之二」), which has to decide first what may be learned.
 */
void bpmf_commit(void* handle, size_t index);

/**
 * Releases a handle created by bpmf_init(). Safe to call with NULL.
 *
 * Does NOT protect against double-free: calling this twice on the same
 * non-NULL handle is undefined behaviour (use-after-free on the second
 * call), same as calling free() twice on the same pointer. The caller must
 * guarantee bpmf_free() is called exactly once per handle returned by a
 * successful bpmf_init().
 */
void bpmf_free(void* handle);

#ifdef __cplusplus
}
#endif

#endif  // BOPOMOFOBRUCE_BPMF_H
