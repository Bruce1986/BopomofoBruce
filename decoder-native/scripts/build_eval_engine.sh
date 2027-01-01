#!/usr/bin/env bash
# Builds dict-src/bopomola/eval_engine.c for this machine and prints its path.
# Same needs as run_host_test.sh; CHEWING_DIR may name another libchewing
# checkout. CI builds it only to run the tool's own tests; Gradle does not use it.
set -euo pipefail

MODULE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CHEWING_DIR="${CHEWING_DIR:-${MODULE_DIR}/cmake/libchewing}"
OUT_DIR="${MODULE_DIR}/build/host-test"

mkdir -p "${OUT_DIR}"
# 明寫 --target：使用者設了別的預設 target 時，輸出路徑才不會變。
HOST="$(rustc -vV | sed -n 's/^host: //p')"
cargo build --locked --release --target "${HOST}" --manifest-path "${CHEWING_DIR}/Cargo.toml" -p chewing_capi \
    --target-dir "${OUT_DIR}/cargo" >&2

LIBS=(-lpthread -ldl -lm)
if [[ "$(uname)" == "Darwin" ]]; then
    LIBS=(-framework CoreFoundation -framework Security)
fi
"${CC:-cc}" -std=c11 -D_GNU_SOURCE -Wall -Wextra -Werror -O1 -g \
    -I "${MODULE_DIR}/cmake/include" -I "${CHEWING_DIR}/capi/include" \
    "${MODULE_DIR}/dict-src/bopomola/eval_engine.c" \
    "${OUT_DIR}/cargo/${HOST}/release/libchewing_capi.a" "${LIBS[@]}" -o "${OUT_DIR}/eval_engine"
echo "${OUT_DIR}/eval_engine"
