//! 給 dict-src/typo/eval_typo.py 用：每行一串按鍵，印「讀音 TAB 分數差」，猜不到印空行。
//! 用法：typo_guess <字典目錄> <字典檔名，逗號分隔>。每次的耗時印在 stderr。

use std::{io::BufRead, time::Instant};

use bpmf_native::typo::Guesser;

fn main() {
    let arguments: Vec<String> = std::env::args().skip(1).collect();
    let [directory, names] = arguments.as_slice() else {
        panic!("用法：typo_guess <字典目錄> <字典檔名，逗號分隔>");
    };
    let names: Vec<&str> = names.split(',').collect();
    let start = Instant::now();
    let guesser = Guesser::open(directory, &names).expect("字典載入失敗");
    eprint!("載入 {:.0} ms；", start.elapsed().as_secs_f64() * 1000.0);
    let mut times = vec![];
    for line in std::io::stdin().lock().lines() {
        let line = line.expect("stdin 不是 UTF-8");
        let start = Instant::now();
        let guess = guesser.guess(&line);
        times.push(start.elapsed().as_secs_f64() * 1000.0);
        match guess {
            Some(guess) => println!("{}\t{}", guess.reading, guess.gain),
            None => println!(),
        }
    }
    times.sort_by(f64::total_cmp);
    if let Some(longest) = times.last() {
        let median = times[times.len() / 2];
        eprintln!(
            "{} 次，中位 {median:.2} ms、最長 {longest:.2} ms",
            times.len()
        );
    }
}
