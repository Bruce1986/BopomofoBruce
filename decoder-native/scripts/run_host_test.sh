#!/usr/bin/env bash
# Builds bpmf-native (libchewing included) and bpmf_wrapper.c for this machine,
# then runs the tests of bpmf-native and cmake/test/bpmf_host_test.c against
# the pinned dictionary.
#
# Needs: the libchewing submodule, a Rust toolchain, a C compiler (`CC`,
# default `cc`), and the dictionary from fetch_chewing_data.sh. The supplement
# dictionary comes from dict-src/bopomola.
# Usage: run_host_test.sh [extra compiler flags, e.g. -fsanitize=address,undefined]
set -euo pipefail

MODULE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CHEWING_DIR="${CHEWING_DIR:-${MODULE_DIR}/cmake/libchewing}"
DATA_DIR="${DATA_DIR:-${MODULE_DIR}/src/main/assets/chewing}"
OUT_DIR="${MODULE_DIR}/build/host-test"

mkdir -p "${OUT_DIR}/home" "${OUT_DIR}/dictionaries"
cp "${DATA_DIR}/word.dat" "${DATA_DIR}/tsi.dat" "${MODULE_DIR}/dict-src/bopomola/bopomola.dat" \
    "${OUT_DIR}/dictionaries/"
# 出貨的 libbpmf.so 連的是 bpmf-native，這裡也用它。
NATIVE_DIR="${MODULE_DIR}/cmake/bpmf-native"
cargo build --locked --release --manifest-path "${NATIVE_DIR}/Cargo.toml" --lib --example typo_guess \
    --target-dir "${OUT_DIR}/cargo"
BPMF_DATA_DIR="${OUT_DIR}/dictionaries" cargo test --locked --manifest-path "${NATIVE_DIR}/Cargo.toml" \
    --target-dir "${OUT_DIR}/cargo"

LIBS=(-lpthread -ldl -lm)
if [[ "$(uname)" == "Darwin" ]]; then
    LIBS=(-framework CoreFoundation -framework Security)
fi
"${CC:-cc}" -std=c11 -D_GNU_SOURCE -Wall -Wextra -Werror -g "$@" \
    -I "${MODULE_DIR}/cmake/include" -I "${CHEWING_DIR}/capi/include" \
    "${MODULE_DIR}/cmake/test/bpmf_host_test.c" "${MODULE_DIR}/cmake/src/bpmf_wrapper.c" \
    "${OUT_DIR}/cargo/release/libbpmf_native.a" "${LIBS[@]}" -o "${OUT_DIR}/bpmf_host_test"

# libchewing opens a user dictionary under the home directory; keep it away from
# the one a desktop libchewing on this machine may be using.
HOME="${OUT_DIR}/home" XDG_DATA_HOME="${OUT_DIR}/home" "${OUT_DIR}/bpmf_host_test" "${OUT_DIR}/dictionaries"
