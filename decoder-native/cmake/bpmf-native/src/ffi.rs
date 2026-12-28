//! 附近鍵預測的 C 介面；由 `../../src/bpmf_typo.c` 轉出去，合約寫在 `../../include/bpmf_typo.h`。

use std::ffi::{CStr, c_char, c_int, c_void};

use crate::typo::Guesser;

/// # Safety
/// 兩個參數是 NULL 或以 NUL 結尾的字串。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn bpmf_native_typo_init(
    data_path: *const c_char,
    dictionaries: *const c_char,
) -> *mut c_void {
    let open = || {
        let data_path = unsafe { text(data_path) }?;
        let names: Vec<&str> = unsafe { text(dictionaries) }?.split(',').collect();
        Guesser::open(data_path, &names)
    };
    open().map_or(std::ptr::null_mut(), |guesser| {
        Box::into_raw(Box::new(guesser)).cast()
    })
}

/// # Safety
/// `handle` 來自 [`bpmf_native_typo_init`]、還沒釋放，且沒有別的執行緒在用；`keys` 是 NULL 或以 NUL 結尾；
/// `reading` 指向至少 `size` 個可寫的 byte。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn bpmf_native_typo_guess(
    handle: *mut c_void,
    keys: *const c_char,
    reading: *mut c_char,
    size: usize,
) -> c_int {
    let guess = || {
        let guesser = unsafe { handle.cast::<Guesser>().as_ref() }?;
        let guess = guesser.guess(unsafe { text(keys) }?)?;
        // 要留一個 byte 放 NUL。
        (!reading.is_null() && guess.reading.len() < size).then_some(guess)
    };
    let Some(guess) = guess() else { return 0 };
    let length = guess.reading.len();
    unsafe {
        reading.copy_from_nonoverlapping(guess.reading.as_ptr().cast(), length);
        reading.add(length).write(0);
    }
    if guess.is_first() { 2 } else { 1 }
}

/// # Safety
/// `handle` 是 NULL，或來自 [`bpmf_native_typo_init`] 且只釋放這一次。
#[unsafe(no_mangle)]
pub unsafe extern "C" fn bpmf_native_typo_free(handle: *mut c_void) {
    if !handle.is_null() {
        drop(unsafe { Box::from_raw(handle.cast::<Guesser>()) });
    }
}

unsafe fn text<'a>(pointer: *const c_char) -> Option<&'a str> {
    if pointer.is_null() {
        return None;
    }
    unsafe { CStr::from_ptr(pointer) }.to_str().ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_null_and_missing_dictionaries() {
        unsafe {
            assert!(bpmf_native_typo_init(std::ptr::null(), c"word.dat".as_ptr()).is_null());
            assert!(
                bpmf_native_typo_init(c"/nonexistent".as_ptr(), c"word.dat".as_ptr()).is_null()
            );
            let mut out = [1 as c_char; 8];
            let none = std::ptr::null_mut();
            assert_eq!(
                0,
                bpmf_native_typo_guess(none, c"ㄐ ".as_ptr(), out.as_mut_ptr(), 8)
            );
            bpmf_native_typo_free(none);
        }
    }
}
