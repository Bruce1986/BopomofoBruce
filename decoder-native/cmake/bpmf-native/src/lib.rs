//! `libbpmf.so` 的 Rust 部分。libchewing 的 C API 原樣帶進來給 `bpmf_wrapper.c` 用；
//! 附近鍵預測（[`typo`]）要查詞頻，C API 沒有，所以寫在這裡。

// 兩個 staticlib 各帶一份 Rust std 會撞符號，所以 libchewing 的 C API 由這個 crate 一起編。
pub use chewing_capi;

pub mod ffi;
pub mod typo;
