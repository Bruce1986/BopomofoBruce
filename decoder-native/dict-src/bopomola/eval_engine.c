/*
 * Converts whole sentences with libchewing for eval_bopomola.py (host only,
 * never part of the APK).
 *
 * Usage: eval_engine <data directory> <enabled_dicts> <mode>
 *   shared    one context for all lines, chewing_Reset() before each
 *   fresh     a new context for every line
 *   no-reset  like shared but without the reset; only there to prove that the
 *             "order" and "fresh context" controls can fail
 *   app       the first candidate of bpmf_input(), i.e. what the app shows
 *             (always the dictionaries bpmf_init() enables)
 *
 * Reads one reading per line (syllables separated by spaces, first tone
 * unmarked) and prints one line each: "<sentence>\t<end of segment>,...".
 * A reading that has an unmapped character, or a syllable libchewing drops,
 * prints an empty sentence. So does a reading of more than MAX_CHI_SYMBOL_LEN
 * syllables, where `app` shows only the first MAX_CHI_SYMBOL_LEN characters
 * (bpmf_input() stops sending keys once the buffer is full).
 * `app` prints no segments.
 *
 * The wrapper is included rather than linked so that the key table and the
 * space handling are the app's own.
 */
#include "../../cmake/src/bpmf_wrapper.c"

#include <stdio.h>
#include <string.h>

static ChewingContext* open_context(const char* data_dir, const char* dictionaries) {
    /* Same arguments and settings as bpmf_init(), except for the dictionary list. */
    ChewingContext* ctx = chewing_new3(data_dir, NULL, dictionaries, NULL, NULL);
    if (ctx != NULL) {
        chewing_set_ChiEngMode(ctx, CHINESE_MODE);
        chewing_set_ShapeMode(ctx, HALFSHAPE_MODE);
        chewing_set_candPerPage(ctx, MAX_SELKEY);
        chewing_set_maxChiSymbolLen(ctx, MAX_CHI_SYMBOL_LEN);
    }
    return ctx;
}

/* Returns 0 if some part of `reading` never reached the pre-edit buffer. */
static int type_reading(ChewingContext* ctx, const char* reading) {
    for (size_t used = 0;; reading += used) {
        uint32_t codepoint = next_utf8_codepoint(reading, &used);
        if (used == 0) {
            return !bpmf_forward_space_if_pending(ctx);
        }
        if (codepoint == ' ') {
            if (bpmf_forward_space_if_pending(ctx)) {
                return 0;
            }
            continue;
        }
        int key = bopomofo_key_for(codepoint);
        if (key < 0 || bpmf_send_key(ctx, key)) {
            return 0;
        }
    }
}

static void print_result(ChewingContext* ctx, int is_complete) {
    if (is_complete) {
        char* sentence = chewing_buffer_String(ctx);
        fputs(sentence != NULL ? sentence : "", stdout);
        chewing_free(sentence);
    }
    putchar('\t');
    if (is_complete) {
        const char* separator = "";
        chewing_interval_Enumerate(ctx);
        while (chewing_interval_hasNext(ctx)) {
            IntervalType interval;
            chewing_interval_Get(ctx, &interval);
            printf("%s%d", separator, interval.to);
            separator = ",";
        }
    }
    putchar('\n');
}

int main(int argc, char** argv) {
    if (argc != 4) {
        fprintf(stderr, "usage: %s <data directory> <enabled_dicts> <mode>\n", argv[0]);
        return 2;
    }
    const char* mode = argv[3];
    int is_app = strcmp(mode, "app") == 0;
    int is_fresh = strcmp(mode, "fresh") == 0;
    int is_no_reset = strcmp(mode, "no-reset") == 0;
    if (!is_app && !is_fresh && !is_no_reset && strcmp(mode, "shared") != 0) {
        fprintf(stderr, "unknown mode: %s\n", mode);
        return 2;
    }
    void* app = is_app ? bpmf_init(argv[1]) : NULL;
    ChewingContext* ctx = is_app ? NULL : open_context(argv[1], argv[2]);
    if (app == NULL && ctx == NULL) {
        fprintf(stderr, "cannot open the dictionaries\n");
        return 1;
    }
    char line[4096];
    while (fgets(line, sizeof(line), stdin) != NULL) {
        /* The caller ends every line; one without a newline was cut off, so do not guess. */
        size_t length = strcspn(line, "\n");
        if (line[length] != '\n') {
            fprintf(stderr, "line too long or not terminated\n");
            return 1;
        }
        line[length] = '\0';
        if (is_app) {
            char* list = NULL;
            bpmf_input(app, line, &list);
            /* Not expected: bpmf_input() sets it to "" before it can return. An empty line here
               would be counted as "no output", so stop instead. */
            if (list == NULL) {
                fprintf(stderr, "bpmf_input() returned no list\n");
                return 1;
            }
            printf("%.*s\t\n", (int)strcspn(list, "\n"), list);
            continue;
        }
        if (is_fresh) {
            chewing_delete(ctx);
            ctx = open_context(argv[1], argv[2]);
            if (ctx == NULL) {
                fprintf(stderr, "cannot open the dictionaries\n");
                return 1;
            }
        } else if (!is_no_reset) {
            chewing_Reset(ctx);
        }
        print_result(ctx, type_reading(ctx, line));
    }
    /* One of the two is NULL; both functions accept that. */
    bpmf_free(app);
    chewing_delete(ctx);
    return 0;
}
