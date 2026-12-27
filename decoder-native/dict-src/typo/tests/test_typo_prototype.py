import math
import pathlib
import random
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent))
import typo_prototype as typo  # noqa: E402

VALID = {"ㄐㄧㄣ", "ㄊㄧㄢ", "ㄐㄧㄤ", "ㄌㄠˇ", "ㄌㄠˋ", "ㄕ", "ㄦˊ"}
Conversion = typo.base.Conversion


class TypoPrototypeTest(unittest.TestCase):
    def test_neighbours_are_the_four_adjacent_keys(self):
        self.assertEqual(set(typo.neighbours("ㄐ")), set("ˋㄑㄍㄔ"))
        self.assertEqual(set(typo.neighbours("ㄅ")), set("ㄆㄉ"))
        self.assertEqual(set(typo.neighbours("ㄥ")), set("ㄤㄡ"))
        self.assertEqual(typo.neighbours(" "), [])
        self.assertEqual(typo.neighbours("ㄦ"), [])

    def test_keys_and_reading_round_trip(self):
        self.assertEqual(typo.keys_of("ㄐㄧㄣ ㄌㄠˇ ㄕ"), "ㄐㄧㄣ ㄌㄠˇㄕ ")
        self.assertEqual(typo.reading_of("ㄐㄧㄣ ㄌㄠˇㄕ ", VALID), "ㄐㄧㄣ ㄌㄠˇ ㄕ")

    def test_keys_that_form_no_syllable_have_no_reading(self):
        self.assertIsNone(typo.reading_of("ㄍㄧㄣ ", VALID))  # 沒有這個音
        self.assertIsNone(typo.reading_of("ㄐㄧㄣ", VALID))  # 還沒打完
        self.assertIsNone(typo.reading_of("ㄐㄧㄣ ˇ", VALID))  # 多一個聲調

    def test_corrections_change_one_key(self):
        self.assertEqual(typo.corrections("ㄍㄧㄣ ", VALID), ["ㄐㄧㄣ"])
        self.assertEqual(typo.corrections("ㄌㄠˋ", VALID), ["ㄌㄠˇ"])
        self.assertNotIn("ㄐㄧㄣ", typo.corrections("ㄐㄧㄣ ", VALID))

    def test_score_multiplies_the_segments(self):
        scorer = typo.Scorer({("老師", "ㄌㄠˇ ㄕ"): 60, ("老", "ㄌㄠˇ"): 40})
        self.assertAlmostEqual(
            scorer.score("ㄌㄠˇ ㄕ", Conversion("老師", (2,))), math.log(0.6))
        self.assertAlmostEqual(
            scorer.score("ㄌㄠˇ ㄕ", Conversion("老失", (1, 2))), math.log(0.4 * 0.005))
        self.assertEqual(scorer.score("ㄌㄠˇ ㄕ", Conversion("", ())), -math.inf)

    def test_ranking_needs_a_gain_above_the_threshold(self):
        self.assertEqual(typo.ranked("江天", "今天", 12, 12), ["江天", "今天"])
        self.assertEqual(typo.ranked("江天", "今天", 12.1, 12), ["今天", "江天"])
        self.assertEqual(typo.ranked(None, "今天", math.inf, math.inf), ["今天"])
        self.assertEqual(typo.ranked("江天", None, -math.inf, 0), ["江天"])

    def test_mistype_replaces_one_key_with_a_neighbour(self):
        rng = random.Random(1)
        for _ in range(200):
            wrong = typo.mistype("ㄐㄧㄣ ㄦˊ", rng)
            changed = [(a, b) for a, b in zip("ㄐㄧㄣ ㄦˊ", wrong) if a != b]
            self.assertEqual(len(changed), 1)
            self.assertIn(changed[0][1], typo.neighbours(changed[0][0]))


if __name__ == "__main__":
    unittest.main()
