//! 用真的字典核對。要 `BPMF_DATA_DIR`（放 word.dat 與 tsi.dat 的目錄），沒設就略過。

use std::ffi::{CStr, CString, c_char};

use bpmf_native::{
    ffi::{bpmf_native_typo_free, bpmf_native_typo_guess, bpmf_native_typo_init},
    typo::Guesser,
};
use chewing::{
    conversion::{ChewingEngine, Composition, ConversionEngine, Symbol},
    dictionary::{AssetLoader, Layered},
    zhuyin::Syllable,
};

const NAMES: [&str; 2] = ["word.dat", "tsi.dat"];

fn data_dir() -> Option<String> {
    let directory = std::env::var("BPMF_DATA_DIR").ok();
    if directory.is_none() {
        eprintln!("略過：沒有設 BPMF_DATA_DIR");
    }
    directory
}

/// 兩個讀音的分數差，由 libchewing 自己算。
fn engine_gain(directory: &str, guess: &str, own: &str) -> f64 {
    let dictionary = Layered::new(AssetLoader::new().search_path(directory).load(&NAMES));
    let score = |reading: &str| {
        let mut composition = Composition::new();
        for syllable in reading.split(' ') {
            composition.push(Symbol::from(syllable.parse::<Syllable>().unwrap()));
        }
        // 欄位沒有公開，只有 Debug 看得到。
        let outcome = format!(
            "{:?}",
            ChewingEngine::new().convert(&dictionary, &composition)[0]
        );
        let (_, log_prob) = outcome.rsplit_once("log_prob: ").unwrap();
        log_prob
            .trim_end_matches([' ', '}'])
            .parse::<f64>()
            .unwrap()
    };
    score(guess) - score(own)
}

#[test]
fn scores_match_libchewing() {
    let Some(directory) = data_dir() else { return };
    let guesser = Guesser::open(&directory, &NAMES).unwrap();
    for own in [
        "ㄐㄧㄤ ㄊㄧㄢ",
        "ㄊㄧㄢ ㄐㄧˋ",
        "ㄌㄠˋ ㄕ",
        "ㄨㄛˇ ㄇㄣ˙ ㄐㄧㄣ ㄊㄧㄢ ㄑㄩˋ ㄊㄞˊ ㄅㄟˇ ㄔㄜ ㄓㄢˋ",
        "ㄓㄨㄥ ㄏㄨㄚˊ ㄇㄧㄣˊ ㄍㄨㄛˊ",
    ] {
        let guess = guesser.guess(&format!("{own} ")).unwrap();
        let expected = engine_gain(&directory, &guess.reading, own);
        assert!(
            (guess.gain - expected).abs() < 1e-6,
            "{own} → {}：{} 對 {expected}",
            guess.reading,
            guess.gain
        );
    }
}

#[test]
fn c_interface_returns_the_reading_and_the_rank() {
    let Some(directory) = data_dir() else { return };
    let directory = CString::new(directory).unwrap();
    unsafe {
        let handle = bpmf_native_typo_init(directory.as_ptr(), c"word.dat,tsi.dat".as_ptr());
        assert!(!handle.is_null());
        let mut out = [0 as c_char; 64];
        let mut guess = |keys: &CStr, size| {
            let rank = bpmf_native_typo_guess(handle, keys.as_ptr(), out.as_mut_ptr(), size);
            (
                rank,
                CStr::from_ptr(out.as_ptr()).to_str().unwrap().to_owned(),
            )
        };
        let today = "ㄐㄧㄣ ㄊㄧㄢ";
        assert_eq!((2, today.to_owned()), guess(c"ㄍㄧㄣ ㄊㄧㄢ ", 64));
        assert_eq!((1, today.to_owned()), guess(c"ㄐㄧㄤ ㄊㄧㄢ ", 64));
        // 剛好放得下（含 NUL）與差一個 byte。
        assert_eq!(2, guess(c"ㄍㄧㄣ ㄊㄧㄢ ", today.len() + 1).0);
        assert_eq!(0, guess(c"ㄍㄧㄣ ㄊㄧㄢ ", today.len()).0);
        bpmf_native_typo_free(handle);
    }
}
