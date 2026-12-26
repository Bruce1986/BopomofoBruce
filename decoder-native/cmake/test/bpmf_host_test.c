/*
 * Host-side test of the bpmf_* API against the real, pinned dictionary. Run
 * it with decoder-native/scripts/run_host_test.sh.
 *
 * It exists because what matters here — which candidates come back, in what
 * order — depends on libchewing plus the dictionary, not on Android, and a
 * phone is not always at hand. BpmfNativeSmokeTest still covers loading and
 * calling the .so on a device.
 */
#include "bpmf.h"

#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#define DICTIONARIES "word.dat,tsi.dat"
#define WITH_SUPPLEMENT DICTIONARIES ",bopomola.dat"

static int failures = 0;

#define CHECK(condition, ...)                          \
    do {                                               \
        if (!(condition)) {                            \
            failures++;                                \
            printf("FAIL %s:%d: ", __FILE__, __LINE__); \
            printf(__VA_ARGS__);                       \
            printf("\n");                              \
        }                                              \
    } while (0)

/* Position of `text` in the '\n'-joined `list`, or -1. */
static int index_in(const char* list, const char* text) {
    size_t text_len = strlen(text);
    int index = 0;
    for (const char* line = list; *line != '\0'; index++) {
        size_t line_len = strcspn(line, "\n");
        if (line_len == text_len && memcmp(line, text, text_len) == 0) {
            return index;
        }
        line += line_len;
        line += (*line == '\n');
    }
    return -1;
}

static size_t count_lines(const char* list) {
    size_t count = (*list != '\0');
    for (; *list != '\0'; list++) {
        count += (*list == '\n');
    }
    return count;
}

static size_t count_codepoints(const char* text, size_t bytes) {
    size_t count = 0;
    for (size_t i = 0; i < bytes; i++) {
        count += (((unsigned char)text[i]) & 0xC0) != 0x80;
    }
    return count;
}

/* `leading` lists candidates that must be at the head of the result, in this order. */
static void expect_leading(void* handle, const char* zhuyin, const char* const* leading) {
    char* list = NULL;
    size_t count = bpmf_input(handle, zhuyin, &list);
    CHECK(count == count_lines(list), "\"%s\": returned %zu but listed %zu", zhuyin, count,
          count_lines(list));
    for (int i = 0; leading[i] != NULL; i++) {
        CHECK(index_in(list, leading[i]) == i, "\"%s\": expected %s at %d, list begins %.60s",
              zhuyin, leading[i], i, list);
    }
}

static void expect_none(void* handle, const char* zhuyin) {
    char* list = NULL;
    size_t count = bpmf_input(handle, zhuyin, &list);
    CHECK(count == 0 && list != NULL && *list == '\0', "\"%s\": expected nothing, got %zu: %.60s",
          zhuyin, count, list != NULL ? list : "(null)");
}

static void test_sentence_comes_first_then_leading_phrases(void* handle) {
    expect_leading(handle, "ㄋㄧˇㄏㄠˇ", (const char* const[]){"你好", "妳好", "你", "妳", NULL});
    expect_leading(handle, "ㄊㄞˊㄅㄟˇㄔㄜ ㄓㄢˋ",
                   (const char* const[]){"台北車站", "台北", "臺北", "台", "臺", NULL});
    expect_leading(handle, "ㄇㄟˊㄒㄧㄣ ㄨㄣˊ",
                   (const char* const[]){"沒新聞", "眉心", "沒心", "沒", NULL});
    expect_leading(handle, "ㄐㄧㄣ ㄊㄧㄢ ㄊㄧㄢ ㄑㄧˋㄏㄣˇㄏㄠˇ",
                   (const char* const[]){"今天天氣很好", "今天", "今", NULL});
}

static void test_a_single_syllable_lists_its_characters_once(void* handle) {
    expect_leading(handle, "ㄏㄠˇ", (const char* const[]){"好", "郝", NULL});
    char* list = NULL;
    size_t count = bpmf_input(handle, "ㄏㄠˇ", &list);
    CHECK(count == 4, "expected the 4 characters of ㄏㄠˇ, got %zu: %s", count, list);
}

static void test_spellings_of_first_tone(void* handle) {
    const char* const gong[] = {"工", NULL};
    expect_leading(handle, "ㄍㄨㄥ", gong);
    expect_leading(handle, "ㄍㄨㄥ ", gong);
    expect_leading(handle, "ㄍㄨㄥ ㄖㄣˊ", (const char* const[]){"工人", NULL});
    /* A space after a toned syllable, or at the start, separates nothing. */
    expect_leading(handle, " ㄋㄧˇ  ㄏㄠˇ ", (const char* const[]){"你好", "妳好", NULL});
}

/* A symbol typed before the syllable is finished replaces the earlier one of the same kind. */
static void test_mistyped_symbols_are_replaced(void* handle) {
    expect_leading(handle, "ㄏㄋㄧˇ", (const char* const[]){"你", NULL});
    expect_leading(handle, "ㄋㄧˇˇㄏㄠˇ", (const char* const[]){"你好", NULL});
}

static void test_incomplete_or_unknown_input_returns_nothing(void* handle) {
    const char* const inputs[] = {
        "",         " ",          "ㄏ",         "ˇ",       "ㄋㄧˇㄏ",   "ㄏ ㄋㄧˇ", "ㄋㄧˇㄏ ㄏㄠˇ",
        "ㄋㄧˇˇ",   "ㄋㄧˇㄖㄨ", "ㄅㄧㄤˋㄋㄧˇ", "ㄋㄧˇㄖㄨ ㄏㄠˇ", "ㄏㄠˇx", "abc",
        /* Malformed UTF-8 that a lenient decoder would read as ㄓ and as a space. */
        "\xE3\x44\x53", "ㄋㄧˇ\xC0\xA0",
    };
    for (size_t i = 0; i < sizeof(inputs) / sizeof(inputs[0]); i++) {
        expect_none(handle, inputs[i]);
    }
    /* The handle still works, and nothing of the rejected input is left behind. */
    expect_leading(handle, "ㄋㄧˇㄏㄠˇ", (const char* const[]){"你好", NULL});
    /* A symbol that is also a dictionary entry of a real syllable is not "raw". */
    char* list = NULL;
    bpmf_input(handle, "ㄑ", &list);
    CHECK(index_in(list, "胠") >= 0, "expected 胠 for ㄑ, got %s", list);
    /* Looking at that symbol must not leave the candidate window where the phrases are read from. */
    expect_leading(handle, "ㄋㄧˇㄟ", (const char* const[]){"你ㄟ", "你", "妳", NULL});
}

/* Every symbol and tone mark, so that a wrong entry in the key table shows up. */
static void test_every_symbol(void* handle) {
    const char* const cases[][2] = {
        {"ㄅㄚ", "八"},   {"ㄆㄚˋ", "怕"},  {"ㄇㄚ˙", "嗎"},  {"ㄈㄛˊ", "佛"},  {"ㄉㄜ˙", "的"},
        {"ㄊㄜˋ", "特"},  {"ㄋㄟˋ", "內"},  {"ㄌㄞˊ", "來"},  {"ㄍㄟˇ", "給"},  {"ㄎㄢˋ", "看"},
        {"ㄏㄣˇ", "很"},  {"ㄐㄧㄝˇ", "姐"}, {"ㄑㄩˋ", "去"},  {"ㄒㄧㄤˇ", "想"}, {"ㄓㄜˋ", "這"},
        {"ㄔㄥˊ", "成"},  {"ㄕㄠˇ", "少"},  {"ㄖㄡˋ", "肉"},  {"ㄗㄨㄛˋ", "做"}, {"ㄘㄞˋ", "菜"},
        {"ㄙㄢ", "三"},   {"ㄦˊ", "兒"},    {"ㄨㄛˇ", "我"},  {"ㄩˊ", "魚"},
    };
    for (size_t i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        char* list = NULL;
        bpmf_input(handle, cases[i][0], &list);
        CHECK(index_in(list, cases[i][1]) >= 0, "\"%s\": expected %s in %.60s", cases[i][0],
              cases[i][1], list);
    }
}

/* Copies only `present` from `data_dir` into a fresh directory; bpmf_init() must refuse it. */
static void test_init_needs_every_listed_file(const char* data_dir, const char* present) {
    char dir[] = "/tmp/bpmf-host-test-XXXXXX";
    char from[PATH_MAX];
    char to[PATH_MAX];
    CHECK(mkdtemp(dir) != NULL, "mkdtemp");
    snprintf(from, sizeof(from), "%s/%s", data_dir, present);
    snprintf(to, sizeof(to), "%s/%s", dir, present);
    char* absolute = realpath(from, NULL);
    CHECK(absolute != NULL && symlink(absolute, to) == 0, "cannot link %s", from);
    free(absolute);
    void* handle = bpmf_init(dir, DICTIONARIES);
    CHECK(handle == NULL, "bpmf_init() accepted a directory with only %s", present);
    bpmf_free(handle);
    handle = bpmf_init(dir, present);
    CHECK(handle != NULL, "bpmf_init() refused %s although nothing else was listed", present);
    bpmf_free(handle);
    unlink(to);
    rmdir(dir);
}

static void test_init_rejects_malformed_lists(const char* data_dir) {
    const char* const lists[] = {
        NULL, "", ",", "word.dat,", ",word.dat", "word.dat,,tsi.dat", "word.dat,tsi.dat,none.dat",
        "word.da", "word.datx", ".", "./word.dat,./tsi.dat", "word.dat,/tsi.dat",
    };
    for (size_t i = 0; i < sizeof(lists) / sizeof(lists[0]); i++) {
        void* handle = bpmf_init(data_dir, lists[i]);
        CHECK(handle == NULL, "bpmf_init() accepted the list \"%s\"", lists[i] ? lists[i] : "NULL");
        bpmf_free(handle);
    }
    CHECK(bpmf_init(NULL, DICTIONARIES) == NULL, "NULL data_path");
}

/* `repeats` times ㄋㄧˇ; the sentence must cover min(repeats, 39) syllables. */
static void test_length_limit(void* handle) {
    const char* syllable = "ㄋㄧˇ";
    const size_t syllable_len = strlen(syllable);
    const int repeats[] = {38, 39, 40, 60};
    for (size_t r = 0; r < sizeof(repeats) / sizeof(repeats[0]); r++) {
        const size_t length = (size_t)repeats[r] * syllable_len;
        /* Zeroed, with room for the "x" added below and the terminator. */
        char* zhuyin = calloc(length + 2, 1);
        CHECK(zhuyin != NULL, "out of memory");
        if (zhuyin == NULL) {
            return;
        }
        for (size_t offset = 0; offset < length; offset += syllable_len) {
            memcpy(zhuyin + offset, syllable, syllable_len);
        }
        char* list = NULL;
        size_t count = bpmf_input(handle, zhuyin, &list);
        size_t expected = repeats[r] < 39 ? (size_t)repeats[r] : 39;
        size_t got = count_codepoints(list, strcspn(list, "\n"));
        CHECK(count > 0 && got == expected, "%d syllables: sentence has %zu, expected %zu",
              repeats[r], got, expected);
        zhuyin[length] = 'x';
        expect_none(handle, zhuyin);
        free(zhuyin);
    }
}

static void test_null_arguments(void* handle) {
    char* list = NULL;
    CHECK(bpmf_input(handle, "ㄋㄧˇ", NULL) == 0, "NULL candidates_out");
    CHECK(bpmf_input(handle, NULL, &list) == 0 && *list == '\0', "NULL zhuyin");
    CHECK(bpmf_input(NULL, "ㄋㄧˇ", &list) == 0 && *list == '\0', "NULL handle");
    bpmf_commit(NULL, 0);
    bpmf_free(NULL);
}

static void test_commit_does_not_change_later_results(void* handle) {
    char* list = NULL;
    size_t count = bpmf_input(handle, "ㄋㄧˇㄏㄠˇ", &list);
    char* before = strdup(list);
    CHECK(before != NULL, "out of memory");
    if (before == NULL) {
        return;
    }
    const size_t indices[] = {1, count - 1, count, (size_t)-1};
    for (size_t i = 0; i < sizeof(indices) / sizeof(indices[0]); i++) {
        bpmf_commit(handle, indices[i]);
        bpmf_commit(handle, indices[i]);
        bpmf_input(handle, "ㄋㄧˇㄏㄠˇ", &list);
        CHECK(strcmp(before, list) == 0, "commit(%zu) changed the result to %.60s", indices[i],
              list);
    }
    free(before);
}

/* The wrapper only checks that a listed file is readable; libchewing skips one it cannot parse. */
static void test_the_supplement_is_really_used(const char* directory) {
    const char* zhuyin = "ㄅㄚˊㄌㄧㄣˊㄔㄜ ㄓㄢˋ";
    const char* lists[] = {DICTIONARIES, WITH_SUPPLEMENT};
    for (int with_supplement = 0; with_supplement < 2; with_supplement++) {
        void* handle = bpmf_init(directory, lists[with_supplement]);
        CHECK(handle != NULL, "bpmf_init(\"%s\") failed", lists[with_supplement]);
        if (handle == NULL) {
            continue;
        }
        char* list = NULL;
        bpmf_input(handle, zhuyin, &list);
        CHECK((index_in(list, "拔林車站") == 0) == with_supplement, "with \"%s\": list begins %.60s",
              lists[with_supplement], list);
        bpmf_free(handle);
    }
}

int main(int argc, char** argv) {
    if (argc != 2) {
        fprintf(stderr, "usage: %s <directory with word.dat, tsi.dat and bopomola.dat>\n", argv[0]);
        return 2;
    }
    test_init_needs_every_listed_file(argv[1], "word.dat");
    test_init_needs_every_listed_file(argv[1], "tsi.dat");
    test_init_rejects_malformed_lists(argv[1]);
    test_the_supplement_is_really_used(argv[1]);
    void* handle = bpmf_init(argv[1], DICTIONARIES);
    if (handle == NULL) {
        fprintf(stderr, "bpmf_init(\"%s\") failed\n", argv[1]);
        return 2;
    }
    test_sentence_comes_first_then_leading_phrases(handle);
    test_a_single_syllable_lists_its_characters_once(handle);
    test_spellings_of_first_tone(handle);
    test_mistyped_symbols_are_replaced(handle);
    test_incomplete_or_unknown_input_returns_nothing(handle);
    test_every_symbol(handle);
    test_length_limit(handle);
    test_null_arguments(handle);
    test_commit_does_not_change_later_results(handle);
    bpmf_free(handle);
    printf(failures == 0 ? "bpmf_host_test: all passed\n" : "bpmf_host_test: %d failed\n", failures);
    return failures != 0;
}
