/*
 * Thin C wrapper around libchewing's C API (capi/include/chewing.h).
 *
 * Converts a zhuyin (bopomofo) unicode string into the DaChen ("standard")
 * keyboard keystroke sequence libchewing expects, feeds it through
 * chewing_handle_Default(), and reads back the candidate list via the
 * "keyboardless" candidate window API (chewing_cand_open / _Enumerate /
 * _hasNext / _String).
 *
 * The DaChen mapping table below is copied 1:1 from libchewing's own
 * canonical implementation (vendored at decoder-native/cmake/libchewing,
 * pinned to v0.12.0) —
 * src/editor/zhuyin_layout/standard.rs `SyllableEditor::key_press` — so it
 * is guaranteed to match what chewing_handle_Default() decodes, rather than
 * being reconstructed from memory.
 */

#include "bpmf.h"

#include <chewing.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

/* --- DaChen (standard) bopomofo -> ASCII keystroke table --------------- */
/* clang-format off */
typedef struct {
    uint32_t codepoint;
    int key;
} BopomofoKey;

static const BopomofoKey kBopomofoKeys[] = {
    /* Initials */
    {0x3105, '1'}, /* ㄅ B  */ {0x3106, 'q'}, /* ㄆ P  */
    {0x3107, 'a'}, /* ㄇ M  */ {0x3108, 'z'}, /* ㄈ F  */
    {0x3109, '2'}, /* ㄉ D  */ {0x310A, 'w'}, /* ㄊ T  */
    {0x310B, 's'}, /* ㄋ N  */ {0x310C, 'x'}, /* ㄌ L  */
    {0x310D, 'e'}, /* ㄍ G  */ {0x310E, 'd'}, /* ㄎ K  */
    {0x310F, 'c'}, /* ㄏ H  */ {0x3110, 'r'}, /* ㄐ J  */
    {0x3111, 'f'}, /* ㄑ Q  */ {0x3112, 'v'}, /* ㄒ X  */
    {0x3113, '5'}, /* ㄓ ZH */ {0x3114, 't'}, /* ㄔ CH */
    {0x3115, 'g'}, /* ㄕ SH */ {0x3116, 'b'}, /* ㄖ R  */
    {0x3117, 'y'}, /* ㄗ Z  */ {0x3118, 'h'}, /* ㄘ C  */
    {0x3119, 'n'}, /* ㄙ S  */
    /* Medials */
    {0x3127, 'u'}, /* ㄧ I  */ {0x3128, 'j'}, /* ㄨ U  */
    {0x3129, 'm'}, /* ㄩ IU */
    /* Finals */
    {0x311A, '8'}, /* ㄚ A  */ {0x311B, 'i'}, /* ㄛ O  */
    {0x311C, 'k'}, /* ㄜ E  */ {0x311D, ','}, /* ㄝ EH */
    {0x311E, '9'}, /* ㄞ AI */ {0x311F, 'o'}, /* ㄟ EI */
    {0x3120, 'l'}, /* ㄠ AU */ {0x3121, '.'}, /* ㄡ OU */
    {0x3122, '0'}, /* ㄢ AN */ {0x3123, 'p'}, /* ㄣ EN */
    {0x3124, ';'}, /* ㄤ ANG */ {0x3125, '/'}, /* ㄥ ENG */
    {0x3126, '-'}, /* ㄦ ER */
    /* Tones. Tone 1 (陰平) has no mark and therefore no entry in this table:
     * in the DaChen layout it is KEY_SPACE, committed via the
     * chewing_zuin_Check()-gated space forwarding in
     * bpmf_forward_space_if_pending() below (see also bpmf.h). */
    {0x02CA, '6'}, /* ˊ tone 2 */
    {0x02C7, '3'}, /* ˇ tone 3 */
    {0x02CB, '4'}, /* ˋ tone 4 */
    {0x02D9, '7'}, /* ˙ tone 5 (neutral) */
};
/* clang-format on */

static const size_t kBopomofoKeyCount = sizeof(kBopomofoKeys) / sizeof(kBopomofoKeys[0]);

/*
 * bpmf.h promises *candidates_out == "" (not NULL) whenever bpmf_input()
 * returns 0. What is NOT promised is which "" this is — this static buffer,
 * or a heap-allocated strdup("")/realloc() chain owned by the handle. Do not
 * try to enumerate here which code paths produce which (this comment has
 * already drifted out of sync with the code four times); read bpmf_input()
 * itself for that. The one fact that matters, and that stays true no matter
 * how the branches inside bpmf_input() change, is this:
 *
 *   *candidates_out points at this static buffer if and only if it was NOT
 *   also stored into handle->last_candidates. Check that assignment, not
 *   the return value or any inferred "reason", to know which one you have.
 *
 * Ownership consequence, same for both: the caller must never write to or
 * free() what it receives (see bpmf.h). Only the difference is who is
 * responsible for eventually free()ing it — bpmf_free()/the next
 * bpmf_input() call free() handle->last_candidates when it is heap-backed,
 * and never touch this static buffer.
 */
static const char kEmptyCandidates[] = "";

/* True for a UTF-8 continuation byte (10xxxxxx). A NUL terminator is not one,
 * so the && chains below never read past the end of the string. */
static int is_utf8_continuation(unsigned char b) {
    return (b & 0xC0) == 0x80;
}

/**
 * Decodes one UTF-8 codepoint starting at `s`; advances `*len` past it.
 * Returns 0 with *len == 0 at end of string, and 0xFFFFFFFF with *len == 1 for
 * any malformed sequence: a bad lead byte, a missing/non-continuation byte, an
 * overlong encoding, a surrogate (U+D800-U+DFFF), or a value above U+10FFFF.
 * The strictness matters because bpmf_input() looks the result up in the
 * bopomofo table: a lenient decoder turned e.g. E3 'D' 'E' into U+3105 (ㄅ)
 * and C0 A0 into a space, so malformed input produced candidates instead of
 * failing closed as bpmf.h promises.
 */
static uint32_t next_utf8_codepoint(const char* s, size_t* len) {
    const unsigned char* p = (const unsigned char*)s;
    if (p[0] == 0) {
        *len = 0;
        return 0;
    }
    if ((p[0] & 0x80) == 0) {
        *len = 1;
        return p[0];
    }
    if ((p[0] & 0xE0) == 0xC0 && is_utf8_continuation(p[1])) {
        uint32_t cp = ((uint32_t)(p[0] & 0x1F) << 6) | (p[1] & 0x3F);
        if (cp >= 0x80) {
            *len = 2;
            return cp;
        }
    } else if ((p[0] & 0xF0) == 0xE0 && is_utf8_continuation(p[1]) && is_utf8_continuation(p[2])) {
        uint32_t cp = ((uint32_t)(p[0] & 0x0F) << 12) | ((uint32_t)(p[1] & 0x3F) << 6) | (p[2] & 0x3F);
        if (cp >= 0x800 && (cp < 0xD800 || cp > 0xDFFF)) {
            *len = 3;
            return cp;
        }
    } else if ((p[0] & 0xF8) == 0xF0 && is_utf8_continuation(p[1]) && is_utf8_continuation(p[2]) &&
               is_utf8_continuation(p[3])) {
        uint32_t cp = ((uint32_t)(p[0] & 0x07) << 18) | ((uint32_t)(p[1] & 0x3F) << 12) |
                      ((uint32_t)(p[2] & 0x3F) << 6) | (p[3] & 0x3F);
        if (cp >= 0x10000 && cp <= 0x10FFFF) {
            *len = 4;
            return cp;
        }
    }
    /* Malformed: skip one byte so the caller makes forward progress. */
    *len = 1;
    return 0xFFFFFFFFu;
}

/** Looks up the DaChen keystroke for a bopomofo/tone codepoint. Returns -1 if unmapped. */
static int bopomofo_key_for(uint32_t codepoint) {
    for (size_t i = 0; i < kBopomofoKeyCount; i++) {
        if (kBopomofoKeys[i].codepoint == codepoint) {
            return kBopomofoKeys[i].key;
        }
    }
    return -1;
}

/*
 * ChewingContext is an opaque Rust struct (defined in libchewing, not under
 * our control), so there is nowhere inside it to stash the "last candidates
 * buffer" required by bpmf.h's ownership contract. Wrap it in our own
 * handle struct instead.
 */
typedef struct {
    ChewingContext* ctx;
    char* last_candidates;
    /* How many candidates the last bpmf_input() on this handle returned.
     * bpmf_commit() uses it as the upper bound for `index`; without it the
     * only thing standing between a caller-supplied index and libchewing is
     * libchewing's own internal bounds check, and a caller could not tell a
     * rejected index apart from an accepted one. */
    size_t last_candidate_count;
} BpmfHandle;

/* --- public API ---------------------------------------------------------- */

/*
 * Checks that `dir`/`filename` exists and is readable, without assuming any
 * bound on `dir`'s length (the caller-supplied data_path is not under this
 * file's control). Returns 0 (not readable, or OOM building the path — fails
 * closed) or 1.
 */
static int file_is_readable(const char* dir, const char* filename, size_t name_len) {
    size_t dir_len = strlen(dir);
    /* dir + '/' + filename + '\0' */
    char* path = (char*)malloc(dir_len + 1 + name_len + 1);
    if (path == NULL) {
        return 0;
    }
    memcpy(path, dir, dir_len);
    path[dir_len] = '/';
    memcpy(path + dir_len + 1, filename, name_len);
    path[dir_len + 1 + name_len] = '\0';
    struct stat info;
    int ok = stat(path, &info) == 0 && S_ISREG(info.st_mode) && access(path, R_OK) == 0;
    free(path);
    return ok;
}

/*
 * Every name in the comma-separated `list` is a readable file directly under
 * `dir`. A name with a '/' is refused: libchewing looks files up by bare name,
 * would not find it, and would quietly go on without that dictionary.
 */
static int all_readable(const char* dir, const char* list) {
    for (;;) {
        size_t name_len = strcspn(list, ",");
        if (name_len == 0 || memchr(list, '/', name_len) != NULL ||
            !file_is_readable(dir, list, name_len)) {
            return 0;
        }
        if (list[name_len] == '\0') {
            return 1;
        }
        list += name_len + 1;
    }
}

void* bpmf_init(const char* data_path, const char* dictionaries) {
    if (data_path == NULL || dictionaries == NULL) {
        return NULL;
    }
    /*
     * Self-check (see bpmf.h "Returns NULL on failure: ... a listed file not
     * present and readable"): chewing_new3() itself NEVER returns NULL for that
     * case — verified against the vendored capi/src/io.rs, whose only return
     * statement is Box::into_raw(context), and against editor/mod.rs's
     * Editor::chewing(), which returns a plain Editor (not a Result) and, if
     * AssetLoader::load() can't find/parse any system dictionary, silently
     * falls back to a built-in "mini" dictionary rather than failing. Left
     * unchecked, a missing/corrupt data_path would hand the caller a "valid"
     * handle whose candidates come from that tiny fallback dictionary instead
     * of the real word.dat/tsi.dat — exactly the W2-A failure mode this
     * finding flagged (no way to tell "no candidates for this input" apart
     * from "the dictionary never loaded").
     *
     * IMPORTANT / do not "simplify" this back to a candidate-count probe: an
     * earlier version of this fix tried exactly that (feed a well-known
     * syllable through chewing_cand_open()/_Enumerate() and require >=1
     * candidate). It was WRONG and caught by this file's own on-device test
     * (bpmfInit_withMissingDictionaryData_returnsNullHandle): libchewing's
     * built-in "mini" fallback dictionary is not empty — verified on-device
     * it returns real candidates for common syllables (e.g. 2 candidates
     * [好, 郝] for hao3, 14 for gong1, vs. the real dictionary's 4 and more),
     * so a "does hasNext() return true" check cannot tell "real dictionary
     * loaded" apart from "silently fell back to mini". A count-threshold
     * probe was considered and rejected too: the real/mini candidate-count
     * gap is real but data-version-dependent (varies from +2 to +12 across
     * several probe syllables measured on-device), so any fixed threshold
     * would be fragile against future word.dat/tsi.dat updates. A direct,
     * deterministic file-existence check on the files the caller listed has none of
     * these problems. This only detects "missing", not "present but
     * corrupt" — see the known-gap note in the devlog; chewing_new3() falls
     * back to the mini dictionary only if neither file loads (one unparsable
     * file just leaves the other one in use, and a corrupt-but-parsable file
     * loads normally), and this check distinguishes none of those cases.
     */
    if (!all_readable(data_path, dictionaries)) {
        return NULL;
    }
    /*
     * userpath (2nd arg) is intentionally NULL, not data_path: libchewing's
     * userpath is a FILE path (capi/include/chewing.h), not a directory —
     * passing our directory there silently fails to enable a user
     * dictionary at all (loader.rs dispatches on file extension; a
     * directory never matches, and editor/mod.rs swallows the resulting
     * error with `.ok()`; its error!() log goes through libchewing's own
     * logging only, and bpmf_init() passes a NULL logger, so the app never
     * sees it). Verified against
     * the vendored capi/src/io.rs: chewing_new3() treats a NULL userpath as
     * "no custom user dictionary", and editor/mod.rs's Editor::chewing()
     * still runs UserDictionaryManager::init() on libchewing's default
     * userphrase path (which may create a chewing.dat there) but then
     * discards the result instead of attaching it to the dictionary
     * stack. W1-A deliberately does not enable
     * libchewing's built-in user dictionary; personal-phrase learning is
     * W2-A's responsibility (Room-backed, per DEVPLAN). See bpmf.h.
     */
    ChewingContext* ctx = chewing_new3(data_path, NULL, dictionaries, NULL, NULL);
    if (ctx == NULL) {
        return NULL;
    }
    chewing_set_ChiEngMode(ctx, CHINESE_MODE);
    chewing_set_ShapeMode(ctx, HALFSHAPE_MODE);
    chewing_set_candPerPage(ctx, MAX_SELKEY);
    chewing_set_maxChiSymbolLen(ctx, MAX_CHI_SYMBOL_LEN);

    BpmfHandle* handle = (BpmfHandle*)malloc(sizeof(BpmfHandle));
    if (handle == NULL) {
        chewing_delete(ctx);
        return NULL;
    }
    handle->ctx = ctx;
    handle->last_candidates = NULL;
    handle->last_candidate_count = 0;
    return handle;
}

/*
 * Sends one keystroke to libchewing and reports whether it made libchewing
 * throw a syllable away. Returns 1 if a syllable was pending before the key,
 * is no longer pending after it, and the pre-edit buffer did not grow — i.e.
 * the key (a tone mark, or the tone-1 space) ended the syllable, libchewing
 * found no dictionary entry for it and discarded it without a trace (see
 * EnteringSyllable's KeyBehavior::Commit handling in the vendored
 * src/editor/mod.rs: an empty lookup only clears the syllable buffer).
 * Returns 0 otherwise.
 *
 * bpmf_input() must know this because a discarded syllable leaves nothing
 * behind to notice afterwards: the candidate window simply opens on whatever
 * came before it (verified on a host build: "ㄋㄧˇㄖㄨ" returned the 32
 * candidates of ㄋㄧˇ).
 */
static int bpmf_send_key(ChewingContext* ctx, int key) {
    int was_pending = (chewing_zuin_Check(ctx) == 0);
    int len_before = chewing_buffer_Len(ctx);
    chewing_handle_Default(ctx, key);
    return was_pending && chewing_zuin_Check(ctx) != 0 && chewing_buffer_Len(ctx) <= len_before;
}

/*
 * Forwards a space keystroke to libchewing IF AND ONLY IF there is currently
 * a non-empty pending phonetic (bopomofo) syllable buffer — gated on
 * chewing_zuin_Check(), which the header (capi/include/chewing.h) documents
 * as "returns 0 when true [there IS a pending phonetic pre-edit string], 1
 * when false".
 *
 * This gate is required, not optional. ASCII space is our
 * syllable-separator convention AND libchewing's DaChen KEY_SPACE, a real
 * keystroke (Bopomofo::TONE1 — see vendored cmake/libchewing/src/editor/
 * zhuyin_layout/standard.rs's SyllableEditor::key_press). But that mapping
 * is only safe to forward while the low-level SyllableEditor is actively
 * composing (editor state EnteringSyllable): there, a pending syllable gets
 * committed with the implied first tone, and an *empty* pending syllable is
 * a harmless KeyError no-op purely at the SyllableEditor level (see
 * standard.rs's own `space` unit test).
 *
 * Once that per-syllable composition is done and the editor has returned to
 * its `Entering` state, though, Space stops being routed to the
 * SyllableEditor at all — editor/mod.rs's `Entering::next()` handles
 * SYM_SPACE itself via `start_selecting_or_input_space()`, which — whenever
 * the overall composition buffer is non-empty and has a symbol under the
 * cursor to select from — transitions the WHOLE EDITOR into its Selecting
 * (candidate-window) state. That collides with bpmf_input()'s own explicit
 * chewing_cand_open() call further down (verified on-device: forwarding an
 * unconditional trailing space made bpmf_input() return 0 candidates for
 * strings whose last syllable already had an explicit tone mark, e.g.
 * "ㄋㄧˇㄏㄠˇ", by opening — and thereby double-opening — the candidate
 * window before this function's own open call runs). Gating on
 * chewing_zuin_Check() means a space here is a genuine "commit the pending
 * syllable" only when there IS one, and a true no-op (nothing forwarded to
 * the editor at all) once composition has already settled back into
 * `Entering` — exactly the separator behaviour the rest of this file
 * assumes.
 *
 * Returns what bpmf_send_key() returns for the space, or 0 if no space was
 * sent.
 */
static int bpmf_forward_space_if_pending(ChewingContext* ctx) {
    if (chewing_zuin_Check(ctx) == 0) {
        return bpmf_send_key(ctx, ' ');
    }
    return 0;
}

/*
 * True if `text` (UTF-8) is non-empty and made up entirely of characters from
 * the bopomofo/tone mapping table above — i.e. it is a raw phonetic symbol,
 * not a phrase. See the "nothing but raw symbols" check in bpmf_input().
 */
static int is_raw_bopomofo_only(const char* text) {
    const char* cursor = text;
    int seen_any = 0;
    for (;;) {
        size_t consumed = 0;
        uint32_t codepoint = next_utf8_codepoint(cursor, &consumed);
        if (consumed == 0) {
            return seen_any;
        }
        cursor += consumed;
        if (bopomofo_key_for(codepoint) < 0) {
            return 0;
        }
        seen_any = 1;
    }
}

/* A growing '\n'-joined candidate list. `text` is NULL only before the first append. */
typedef struct {
    char* text;
    size_t len; /* excluding the NUL */
    size_t count;
} CandidateList;

/* Appends `candidate`. Returns 0 on out-of-memory; `list` is then unchanged. */
static int append_candidate(CandidateList* list, const char* candidate) {
    size_t cand_len = strlen(candidate);
    size_t sep_len = (list->count > 0) ? 1 : 0;
    char* grown = (char*)realloc(list->text, list->len + sep_len + cand_len + 1);
    if (grown == NULL) {
        return 0;
    }
    if (sep_len) {
        grown[list->len] = '\n';
    }
    memcpy(grown + list->len + sep_len, candidate, cand_len + 1);
    list->text = grown;
    list->len += sep_len + cand_len;
    list->count++;
    return 1;
}

/*
 * True if the symbol at `position` of the pre-edit buffer is something the
 * user can only have as a raw bopomofo symbol: every single-character
 * candidate libchewing offers there is a raw symbol. That is what an
 * unfinished syllable such as the "ㄏ" of "ㄋㄧˇㄏ" turns into. It cannot be
 * told apart by looking at the converted sentence alone, because a few real
 * tone-1 syllables have the symbol as a dictionary entry next to a Han
 * character (host build: "ㄑ" -> ㄑ, 胠).
 *
 * Out of memory counts as "raw", so that bpmf_input() fails closed.
 */
static int is_raw_symbol_at(ChewingContext* ctx, int position) {
    chewing_handle_Home(ctx);
    for (int i = 0; i < position; i++) {
        chewing_handle_Right(ctx);
    }
    int only_raw = 1;
    if (chewing_cand_open(ctx) == 0) {
        chewing_cand_list_last(ctx); /* the shortest span: this symbol by itself */
        chewing_cand_Enumerate(ctx);
        while (only_raw && chewing_cand_hasNext(ctx)) {
            char* candidate = chewing_cand_String(ctx);
            if (candidate == NULL) {
                break;
            }
            only_raw = is_raw_bopomofo_only(candidate);
            chewing_free(candidate);
        }
        chewing_cand_close(ctx);
    }
    return only_raw;
}

/* True if any symbol of the converted `sentence` is a raw bopomofo symbol — see is_raw_symbol_at(). */
static int has_raw_symbol(ChewingContext* ctx, const char* sentence) {
    const char* cursor = sentence;
    for (int position = 0;; position++) {
        size_t consumed = 0;
        uint32_t codepoint = next_utf8_codepoint(cursor, &consumed);
        if (consumed == 0) {
            return 0;
        }
        cursor += consumed;
        if (bopomofo_key_for(codepoint) >= 0 && is_raw_symbol_at(ctx, position)) {
            return 1;
        }
    }
}

/*
 * Appends the phrases that start at the first syllable, longest span first:
 * for ㄊㄞˊㄅㄟˇㄔㄜ that is 台北, 臺北, then 台, 臺, ... `sentence` is skipped
 * because it is already in the list. Returns 0 on out-of-memory.
 */
static int append_leading_phrases(ChewingContext* ctx, CandidateList* list, const char* sentence) {
    chewing_handle_Home(ctx);
    if (chewing_cand_open(ctx) != 0) {
        return 1;
    }
    int ok = 1;
    do {
        chewing_cand_Enumerate(ctx);
        while (ok && chewing_cand_hasNext(ctx)) {
            char* candidate = chewing_cand_String(ctx);
            ok = candidate != NULL &&
                 (strcmp(candidate, sentence) == 0 || append_candidate(list, candidate));
            chewing_free(candidate);
        }
    } while (ok && chewing_cand_list_has_next(ctx) && chewing_cand_list_next(ctx) == 0);
    chewing_cand_close(ctx);
    return ok;
}

size_t bpmf_input(void* opaque_handle, const char* zhuyin, char** candidates_out) {
    BpmfHandle* handle = (BpmfHandle*)opaque_handle;
    /* Forget the previous call's candidates before ANY return, including the
     * NULL-argument early returns just below. bpmf_commit() bounds-checks
     * against last_candidate_count and bpmf.h promises that every index is a
     * no-op after a call that returned 0; leaving the old count in place on
     * these paths let bpmf_commit() pick a stale candidate from an earlier,
     * still-live composition. Freeing last_candidates here is within the
     * ownership contract: the previous string is only valid until the next
     * bpmf_input() call, whatever its arguments. */
    if (handle != NULL) {
        free(handle->last_candidates);
        handle->last_candidates = NULL;
        handle->last_candidate_count = 0;
    }
    if (candidates_out == NULL) {
        return 0;
    }
    /* See bpmf.h: 0 candidates always means *candidates_out == "", never NULL. */
    *candidates_out = (char*)kEmptyCandidates;
    if (handle == NULL || zhuyin == NULL) {
        return 0;
    }
    ChewingContext* ctx = handle->ctx;

    chewing_Reset(ctx);

    const char* cursor = zhuyin;
    for (;;) {
        size_t consumed = 0;
        uint32_t codepoint = next_utf8_codepoint(cursor, &consumed);
        if (consumed == 0) {
            break; /* end of string */
        }
        cursor += consumed;
        /*
         * At the pre-edit limit libchewing would auto-commit the head of the
         * sentence to make room, and the "sentence" would silently lose it.
         * Stop feeding instead: the result then covers the first
         * MAX_CHI_SYMBOL_LEN syllables, like any other candidate that does
         * not reach the end of the buffer. The rest is still checked for
         * unmapped characters.
         */
        int is_full = chewing_buffer_Len(ctx) >= MAX_CHI_SYMBOL_LEN;
        if (codepoint == ' ') {
            if (!is_full && bpmf_forward_space_if_pending(ctx)) {
                return 0; /* discarded syllable — see bpmf_send_key() */
            }
            continue;
        }
        int key = bopomofo_key_for(codepoint);
        if (key < 0) {
            /* Unmapped character (not bopomofo/tone) — spec says fail closed.
             * Point at the static empty string rather than strdup(""): a
             * strdup here could itself fail under OOM and hand the caller a
             * NULL, violating the "returns 0 => *candidates_out is \"\", never
             * NULL" contract this very branch is meant to honour.
             * handle->last_candidates stays NULL (freed above), so there is
             * nothing for bpmf_free/the next call to release. */
            *candidates_out = (char*)kEmptyCandidates;
            return 0;
        }
        if (!is_full && bpmf_send_key(ctx, key)) {
            /* A syllable libchewing has no entry for (e.g. the "ㄅㄧㄤˋ" of
             * "ㄋㄧˇㄅㄧㄤˋ") was just discarded. Fail closed for the whole
             * buffer, same as an unmapped character: *candidates_out is
             * already the static empty string. */
            return 0;
        }
    }

    /*
     * Flush a still-pending syllable at the very end of the buffer: a
     * trailing syllable with an implied first tone and no following
     * separator (e.g. "ㄍㄨㄥ" with no diacritic and no trailing space) would
     * otherwise never receive its TONE1 commit keystroke. See
     * bpmf_forward_space_if_pending() for why this must stay gated the same
     * way as the mid-string case.
     */
    if (bpmf_forward_space_if_pending(ctx)) {
        return 0; /* discarded syllable — see bpmf_send_key() */
    }

    /* Nothing but spaces was typed. */
    if (chewing_buffer_Len(ctx) == 0) {
        return 0;
    }

    char* sentence = chewing_buffer_String(ctx);
    if (sentence == NULL) {
        return 0; /* out of memory */
    }
    /*
     * An unfinished or meaningless symbol anywhere in the buffer (the "ㄏ" of
     * "ㄋㄧˇㄏ", a doubled tone mark) is kept by libchewing as a literal symbol
     * and would end up inside the sentence. Report 0 for the whole buffer.
     */
    CandidateList list = {NULL, 0, 0};
    int ok = !has_raw_symbol(ctx, sentence) && append_candidate(&list, sentence) &&
             append_leading_phrases(ctx, &list, sentence);
    chewing_free(sentence);
    /* A list cut short by out-of-memory must not pass for the whole list. */
    if (!ok) {
        free(list.text);
        return 0;
    }

    handle->last_candidates = list.text;
    handle->last_candidate_count = list.count;
    *candidates_out = list.text;
    return list.count;
}

void bpmf_commit(void* opaque_handle, size_t index) {
    BpmfHandle* handle = (BpmfHandle*)opaque_handle;
    if (handle == NULL || index >= handle->last_candidate_count) {
        return;
    }
    /* One commit per bpmf_input() result; see bpmf.h for why nothing is told to libchewing. */
    handle->last_candidate_count = 0;
    chewing_Reset(handle->ctx);
}

void bpmf_free(void* opaque_handle) {
    if (opaque_handle == NULL) {
        return;
    }
    BpmfHandle* handle = (BpmfHandle*)opaque_handle;
    chewing_delete(handle->ctx);
    free(handle->last_candidates);
    free(handle);
}
