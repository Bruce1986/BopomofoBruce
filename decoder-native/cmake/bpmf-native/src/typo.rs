//! 附近鍵預測：假設最多按錯一鍵、按到上下左右相鄰的注音鍵，猜原本要打的讀音。
//!
//! 分數就是 libchewing 選整句時用的機率（詞頻與詞長），所以兩個讀音可以直接比。規則與量到的數字見
//! docs/IMPROVEMENT_PLAN-20261228-0330-zhuyin-typo.md。

use std::collections::HashMap;

use chewing::{
    dictionary::{AssetLoader, Dictionary},
    zhuyin::{Bopomofo, BopomofoKind, Syllable},
};

/// 直向與橫向注音鍵盤的前四排。空白、ㄦ 與控制鍵在最下排，不當成鄰鍵。
/// 要和 `:keyboards` 的版面檔一致，由 dict-src/typo/tests 核對。
pub const ROWS: [&str; 4] = [
    "ㄅㄉˇˋㄓˊ˙ㄚㄞㄢ",
    "ㄆㄊㄍㄐㄔㄗㄧㄛㄟㄣ",
    "ㄇㄋㄎㄑㄕㄘㄨㄜㄠㄤ",
    "ㄈㄌㄏㄒㄖㄙㄩㄝㄡㄥ",
];

/// 猜的要比照打的高出這麼多（自然對數）才排第一。
pub const THRESHOLD: f64 = 16.0;

/// libchewing 最長的詞（`MAX_PHRASE_LEN`）。
const MAX_PHRASE_LEN: usize = 11;
/// 最多看這麼多音節（`MAX_CHI_SYMBOL_LEN`）；更長的 libchewing 也只轉前面這些。
const MAX_SYLLABLES: usize = 39;

/// 猜到的讀音，音節之間一個空白。
#[derive(Debug, Clone, PartialEq)]
pub struct Guess {
    pub reading: String,
    /// 比照打的高多少；照打的拼不成字時是無限大。
    pub gain: f64,
}

impl Guess {
    pub fn is_first(&self) -> bool {
        self.gain > THRESHOLD
    }
}

/// 每個讀音當成一個詞的分數。載入時整本讀完就不再需要字典檔：猜一次要查幾萬段讀音，逐段翻字典太慢。
pub struct Guesser {
    scores: HashMap<u64, f64>,
}

impl Guesser {
    pub fn new(dictionaries: &[Box<dyn Dictionary>]) -> Guesser {
        let mut scores = HashMap::new();
        for (syllables, phrase) in dictionaries.iter().flat_map(|d| d.entries()) {
            // 字典裡也有注音符號本身（ㄏ 的「字」是 ㄏ），那不算字。
            let is_symbol = |c| Bopomofo::try_from(c).is_ok();
            if syllables.len() > MAX_PHRASE_LEN || phrase.as_str().chars().all(is_symbol) {
                continue;
            }
            let score = phrase_score(phrase.freq(), syllables.len());
            scores
                .entry(syllables.iter().rev().fold(0, key_with))
                .and_modify(|highest| *highest = score.max(*highest))
                .or_insert(score);
        }
        Guesser { scores }
    }

    /// 少任何一個檔就回 None：libchewing 自己只會記一行 log，然後少一份字典繼續。
    pub fn open(data_path: &str, names: &[&str]) -> Option<Guesser> {
        let dictionaries = AssetLoader::new().search_path(data_path).load(names);
        (!names.is_empty() && dictionaries.len() == names.len())
            .then(|| Guesser::new(&dictionaries))
    }

    /// `keys` 是照順序按的注音鍵，一聲是空白。最後一個音節還沒打完時不猜，除非已經有一鍵被蓋掉
    /// （例如最後的 ˋ 按成 ㄐ）：那一定有問題，不必等。
    pub fn guess(&self, keys: &str) -> Option<Guess> {
        let mut keys: Vec<char> = keys.chars().collect();
        let own = parse(&keys, Order::Any);
        if own.is_some() && !keys.last().is_some_and(|&key| ends_syllable(key)) {
            return None;
        }
        let mut best: Option<(f64, Vec<Syllable>)> = None;
        for i in 0..keys.len() {
            let typed = keys[i];
            for other in neighbours(typed) {
                keys[i] = other;
                let scored = parse(&keys, Order::Strict)
                    .and_then(|syllables| Some((self.score(&syllables)?, syllables)));
                if let Some(scored) = scored
                    && best.as_ref().is_none_or(|best| scored.0 > best.0)
                {
                    best = Some(scored);
                }
            }
            keys[i] = typed;
        }
        let (score, syllables) = best?;
        let own = own.and_then(|syllables| self.score(&syllables));
        Some(Guess {
            reading: join(&syllables),
            gain: own.map_or(f64::INFINITY, |own| score - own),
        })
    }

    /// 最好的斷詞的分數。有音節沒有字時回 None。
    fn score(&self, syllables: &[Syllable]) -> Option<f64> {
        // 先看每個音節有沒有字：沒有字的讀音佔多數，不必算下去。
        if !syllables
            .iter()
            .all(|syllable| self.scores.contains_key(&key_with(0, syllable)))
        {
            return None;
        }
        let mut best = vec![0.0];
        for end in 1..=syllables.len() {
            let mut key = 0;
            let mut highest = f64::NEG_INFINITY;
            for start in (end.saturating_sub(MAX_PHRASE_LEN)..end).rev() {
                key = key_with(key, &syllables[start]);
                if let Some(score) = self.scores.get(&key) {
                    highest = highest.max(best[start] + score);
                }
            }
            best.push(highest);
        }
        best.pop()
    }
}

/// 一段讀音的鍵，從最後一個音節往前加。64 位元的雜湊；十幾萬個詞撞在一起的機會可以忽略。
fn key_with(key: u64, syllable: &Syllable) -> u64 {
    (key.wrapping_add(u64::from(syllable.to_u16()))).wrapping_mul(0x9E37_79B9_7F4A_7C15)
        ^ (key >> 29)
}

fn ends_syllable(key: char) -> bool {
    key == ' ' || Bopomofo::try_from(key).is_ok_and(|key| key.kind() == BopomofoKind::Tone)
}

fn join(syllables: &[Syllable]) -> String {
    let syllables: Vec<String> = syllables.iter().map(Syllable::to_string).collect();
    syllables.join(" ")
}

fn neighbours(key: char) -> Vec<char> {
    let rows: Vec<Vec<char>> = ROWS.iter().map(|row| row.chars().collect()).collect();
    for (y, row) in rows.iter().enumerate() {
        if let Some(x) = row.iter().position(|&other| other == key) {
            return [
                (y.wrapping_sub(1), x),
                (y + 1, x),
                (y, x.wrapping_sub(1)),
                (y, x + 1),
            ]
            .into_iter()
            .filter_map(|(y, x)| rows.get(y)?.get(x).copied())
            .collect();
        }
    }
    vec![]
}

#[derive(Clone, Copy, PartialEq)]
enum Order {
    /// 聲母、介音、韻母、聲調照順序。
    Strict,
    /// libchewing 也收 ㄥㄐㄧ 這種順序。
    Any,
}

/// 拆成音節。有鍵被後面的同類鍵蓋掉（libchewing 會這樣收）就回 None：那一鍵沒有用到，多半是按錯。
fn parse(keys: &[char], order: Order) -> Option<Vec<Syllable>> {
    let mut syllables = vec![];
    let mut pending = Syllable::new();
    let mut last_kind = None;
    for &key in keys {
        if key == ' ' {
            if !pending.is_empty() {
                syllables.push(std::mem::take(&mut pending));
            }
            last_kind = None;
            continue;
        }
        let key = Bopomofo::try_from(key).ok()?;
        let kind = key.kind();
        let is_taken = match kind {
            BopomofoKind::Initial => pending.has_initial(),
            BopomofoKind::Medial => pending.has_medial(),
            BopomofoKind::Rime => pending.has_rime(),
            BopomofoKind::Tone => pending.is_empty(),
        };
        if is_taken || (order == Order::Strict && last_kind > Some(rank(kind))) {
            return None;
        }
        pending.update(key);
        last_kind = Some(rank(kind));
        if kind == BopomofoKind::Tone {
            syllables.push(std::mem::take(&mut pending));
            last_kind = None;
        }
    }
    if !pending.is_empty() {
        syllables.push(pending);
    }
    (1..=MAX_SYLLABLES)
        .contains(&syllables.len())
        .then_some(syllables)
}

fn rank(kind: BopomofoKind) -> u8 {
    match kind {
        BopomofoKind::Initial => 0,
        BopomofoKind::Medial => 1,
        BopomofoKind::Rime => 2,
        BopomofoKind::Tone => 3,
    }
}

/// 一段讀音當成一個詞的機率取對數；與 libchewing 的 `ChewingEngine::find_best_phrases` 相同
/// （它沒有公開），`tests` 拿 `ChewingEngine` 核對。
fn phrase_score(frequency: u32, length: usize) -> f64 {
    let length_score = match length {
        1 => -1.520439227173415,
        2 => -0.4236568120124837,
        3 => -1.455835986003893,
        4 => -1.6178072894679227,
        5 => -4.425765184802149,
        _ => -4.787357595622411,
    };
    (f64::from(frequency.clamp(1, 9_999_999)) / 1_000_000_000.0).ln() + length_score
}

#[cfg(test)]
mod tests {
    use chewing::dictionary::TrieBuf;

    use super::*;

    fn guesser(words: &[(&str, &str, u32)]) -> Guesser {
        let mut dictionary = TrieBuf::new_in_memory();
        for &(word, reading, frequency) in words {
            let syllables: Vec<Syllable> = reading.split(' ').map(|s| s.parse().unwrap()).collect();
            dictionary
                .add_phrase(&syllables, (word, frequency).into())
                .unwrap();
        }
        Guesser::new(&[Box::new(dictionary)])
    }

    fn common() -> Guesser {
        guesser(&[
            ("今", "ㄐㄧㄣ", 100),
            ("天", "ㄊㄧㄢ", 1000),
            ("今天", "ㄐㄧㄣ ㄊㄧㄢ", 9000),
            ("江", "ㄐㄧㄤ", 100),
            ("老", "ㄌㄠˇ", 500),
            ("師", "ㄕ", 500),
            ("老師", "ㄌㄠˇ ㄕ", 5000),
            ("燒", "ㄕㄠ", 100),
            ("ㄏ", "ㄏ", 1),
        ])
    }

    fn reading(guess: &Option<Guess>) -> Option<&str> {
        guess.as_ref().map(|guess| guess.reading.as_str())
    }

    #[test]
    fn wrong_key_that_spells_nothing_comes_first() {
        let guess = common().guess("ㄍㄧㄣ ㄊㄧㄢ ");
        assert_eq!(Some("ㄐㄧㄣ ㄊㄧㄢ"), reading(&guess));
        assert_eq!(f64::INFINITY, guess.unwrap().gain);
    }

    #[test]
    fn wrong_key_that_spells_something_is_compared() {
        let guess = common().guess("ㄐㄧㄤ ㄊㄧㄢ ").unwrap();
        assert_eq!("ㄐㄧㄣ ㄊㄧㄢ", guess.reading);
        // 今天 一個詞；江、天 兩個詞。
        let expected = phrase_score(9000, 2) - phrase_score(100, 1) - phrase_score(1000, 1);
        assert!((guess.gain - expected).abs() < 1e-9);
    }

    #[test]
    fn a_tone_typed_as_a_neighbouring_consonant_changes_the_syllable_count() {
        // ˇ 按成下面的 ㄍ：libchewing 會收成 ㄕㄠ，但 ㄍ 沒有用到。
        let guess = common().guess("ㄌㄠㄍㄕ ");
        assert_eq!(Some("ㄌㄠˇ ㄕ"), reading(&guess));
        assert!(guess.unwrap().is_first());
    }

    #[test]
    fn does_not_guess_before_the_syllable_ends() {
        assert_eq!(None, common().guess("ㄍㄧㄣ ㄊㄧㄢ"));
        assert_eq!(None, common().guess(""));
    }

    #[test]
    fn a_final_tone_typed_as_a_consonant_does_not_wait_for_more_keys() {
        // ˇ 按成 ㄍ，而且後面沒有別的鍵了。
        let guess = common().guess("ㄐㄧㄣ ㄌㄠㄍ");
        assert_eq!(Some("ㄐㄧㄣ ㄌㄠˇ"), reading(&guess));
        assert!(guess.unwrap().is_first());
    }

    #[test]
    fn a_neighbour_must_spell_real_words() {
        // ㄌ 的鄰鍵 ㄏ 在字典裡只有符號本身。
        assert_eq!(None, common().guess("ㄌ "));
    }

    #[test]
    fn keys_out_of_order_are_what_was_typed_not_a_mistake() {
        let guess = guesser(&[
            ("精", "ㄐㄧㄥ", 100),
            ("加", "ㄐㄧㄚ", 100),
            ("家", "ㄍㄚ", 1),
        ])
        .guess("ㄥㄐㄧ ");
        assert_eq!(None, guess);
        assert!(parse(&['ㄥ', 'ㄐ', 'ㄧ', ' '], Order::Any).is_some());
        assert!(parse(&['ㄥ', 'ㄐ', 'ㄧ', ' '], Order::Strict).is_none());
    }

    #[test]
    fn threshold_decides_who_is_first() {
        let guess = |gain| Guess {
            reading: String::new(),
            gain,
        };
        assert!(!guess(THRESHOLD).is_first());
        assert!(guess(THRESHOLD + 0.1).is_first());
    }

    #[test]
    fn neighbours_stop_at_the_edges() {
        assert_eq!(vec!['ㄆ', 'ㄉ'], neighbours('ㄅ'));
        assert_eq!(vec!['ㄤ', 'ㄡ'], neighbours('ㄥ'));
        assert_eq!(vec!['ˋ', 'ㄑ', 'ㄍ', 'ㄔ'], neighbours('ㄐ'));
        assert!(neighbours('ㄦ').is_empty() && neighbours(' ').is_empty());
    }
}
