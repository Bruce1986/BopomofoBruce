import math
import pathlib
import random
import re
import sys
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent.parent))
import eval_typo as typo  # noqa: E402


class EvalTypoTest(unittest.TestCase):
    def test_the_rust_side_uses_the_real_keyboard_layout(self):
        source = (typo.ROOT / "decoder-native/cmake/bpmf-native/src/typo.rs").read_text("utf-8")
        declaration = re.search(r"pub const ROWS: \[&str; 4\] = \[(.*?)\];", source, re.S)
        rows = tuple(re.findall(r'"(.*?)"', declaration.group(1)))
        self.assertEqual(len(rows), 4)
        for layout in typo.LAYOUTS:
            self.assertEqual(typo.zhuyin_rows(layout), rows, layout.name)

    def test_neighbours_are_the_four_adjacent_keys(self):
        self.assertEqual(set(typo.neighbours("ㄐ")), set("ˋㄑㄍㄔ"))
        self.assertEqual(set(typo.neighbours("ㄥ")), set("ㄤㄡ"))
        self.assertEqual(typo.neighbours(" "), [])
        self.assertEqual(typo.neighbours("ㄦ"), [])

    def test_first_tone_is_typed_as_a_space(self):
        self.assertEqual(typo.keys_of("ㄐㄧㄣ ㄌㄠˇ ㄕ"), "ㄐㄧㄣ ㄌㄠˇㄕ ")

    def test_mistype_replaces_one_key_with_a_neighbour(self):
        rng = random.Random(1)
        for _ in range(200):
            wrong = typo.mistype("ㄐㄧㄣ ㄦˊ", rng)
            changed = [(a, b) for a, b in zip("ㄐㄧㄣ ㄦˊ", wrong) if a != b]
            self.assertEqual(len(changed), 1)
            self.assertIn(changed[0][1], typo.neighbours(changed[0][0]))

    def test_retypings_repeat_the_key_or_the_whole_syllable(self):
        found = typo.retypings("ㄕ ㄐㄧㄣ ")
        self.assertIn("ㄕ ㄑㄐㄧㄣ ", found)
        self.assertIn("ㄕ ㄑㄧㄣㄐㄧㄣ ", found)
        self.assertIn("ㄕ ㄐㄨㄣㄐㄧㄣ ", found)  # ㄧ 按成 ㄨ
        self.assertIn("ㄧㄢㄨ ", typo.retypings("ㄨㄢ "))
        self.assertNotIn("ㄕ ㄐㄨㄣㄧ ", found)  # ㄧ 旁邊有 ˙
        self.assertFalse([keys for keys in found if "ˋ" in keys])  # ㄐ 旁邊的 ˋ 不同類

    def test_parses_guesses_and_notices_missing_lines(self):
        self.assertEqual(typo.parse_guesses("ㄕ\t1.5\n\nㄐ\tinf\n", 3),
                         [("ㄕ", 1.5), (None, -math.inf), ("ㄐ", math.inf)])
        with self.assertRaises(typo.base.EvaluationError):
            typo.parse_guesses("ㄕ\t1.5\n", 2)

    def test_counts_changed_and_recovered(self):
        readings = ["甲", "乙", "丙"]
        clean = [("丁", 13.0), (None, -math.inf), ("丁", 3.0)]
        wrong = [("甲", math.inf), ("乙", 13.0), ("丁", math.inf)]
        rows, second = typo.summarize(readings, clean, wrong)
        self.assertEqual(rows[12], (1, 2))
        self.assertEqual(rows[14], (0, 1))
        self.assertEqual(rows[math.inf], (0, 1))
        self.assertEqual(second, 2)


if __name__ == "__main__":
    unittest.main()
