#!/usr/bin/env bash
# Rust line-coverage gate for the A11 crates (`roadmap.md` A11, task T-0026).
#
#   ./scripts/coverage.sh                 # measure, enforce 80% line coverage
#   MIN_LINES=90 ./scripts/coverage.sh    # same, with a different threshold
#   ./scripts/coverage.sh --report-only   # print the table, never fail
#
# Gated crates: rcode-buffer (buffer/undo/visual), rcode-fs (codec) and
# rcode-syntax (highlighting). rcode-ffi is printed for information only: it is
# not part of A11 and its logic is covered by the Kotlin instrumented tests.
#
# Test-only code is removed from the denominator, so writing more tests cannot
# inflate or dilute the number: tests/, benches/, examples/, src/**/tests.rs and
# src/test_text.rs.
#
# Reports are written to core/target/coverage/ (git-ignored):
#   coverage.json  cargo-llvm-cov JSON export
#   lcov.info      LCOV report (CI artifact)
#   summary.txt    the table below (CI artifact)
#
# Requirements: cargo-llvm-cov (`cargo install cargo-llvm-cov --locked`), jq,
# and LLVM tools either as the `llvm-tools-preview` rustup component or as
# `llvm-cov`/`llvm-profdata` on PATH.
#
# Known host limitation: the Termux `rust` package writes a raw profile format
# that the packaged LLVM tools cannot read ("raw profile version mismatch"), and
# its instrumentation runtime crashes while flushing at process exit. Measure
# coverage on a desktop host or in CI, not on the Android device.

set -euo pipefail

ROOT_DIR=$(cd "$(dirname "$0")/.." && pwd)
CORE_DIR="$ROOT_DIR/core"
OUT_DIR="$CORE_DIR/target/coverage"
JSON="$OUT_DIR/coverage.json"
LCOV="$OUT_DIR/lcov.info"
SUMMARY="$OUT_DIR/summary.txt"

MIN_LINES=${MIN_LINES:-80}
REPORT_ONLY=0

GATED_CRATES="rcode-buffer rcode-fs rcode-syntax"
REPORT_ONLY_CRATES="rcode-ffi"

# Same path rules as the tests/ directory in the report: only production files
# count towards the gate.
IGNORE_REGEX='/(tests|benches|examples)/|/src/([^/]*/)*tests\.rs$|/src/test_text\.rs$'

usage() {
    printf '%s\n' \
        'usage: ./scripts/coverage.sh [--report-only]' \
        '' \
        '  (no flag)     measure and enforce the line-coverage gate' \
        '  --report-only print the table, never fail' \
        '' \
        'Env: MIN_LINES (default 80), LLVM_COV, LLVM_PROFDATA' \
        'Exit: 0 when every gated crate passes, 1 when one is below MIN_LINES,' \
        '      2 on usage or missing-tool errors.'
}

die() {
    printf 'coverage: %s\n' "$1" >&2
    exit 2
}

for arg in "$@"; do
    case "$arg" in
        --report-only) REPORT_ONLY=1 ;;
        -h | --help)
            usage
            exit 0
            ;;
        *)
            printf 'coverage: unknown argument: %s\n' "$arg" >&2
            usage >&2
            exit 2
            ;;
    esac
done

case "$MIN_LINES" in
    '' | *[!0-9.]* | *.*.*) die "MIN_LINES must be a number, got '$MIN_LINES'" ;;
esac
if ! awk -v m="$MIN_LINES" 'BEGIN { exit !(m + 0 > 0) }'; then
    die "MIN_LINES must be a positive number, got '$MIN_LINES'"
fi

command -v cargo >/dev/null 2>&1 || die "cargo not found"
command -v jq >/dev/null 2>&1 || die "jq not found (needed to aggregate the report)"
cargo llvm-cov --version >/dev/null 2>&1 ||
    die "cargo-llvm-cov not found: cargo install cargo-llvm-cov --locked"

# Non-rustup toolchains (for example a distribution package) have no
# `llvm-tools-preview`; fall back to LLVM tools from PATH when they exist.
if [ -z "${LLVM_COV:-}" ]; then
    host=$(rustc --print host-tuple 2>/dev/null || true)
    if [ -n "$host" ] && [ ! -x "$(rustc --print sysroot)/lib/rustlib/$host/bin/llvm-cov" ] &&
        command -v llvm-cov >/dev/null 2>&1 && command -v llvm-profdata >/dev/null 2>&1; then
        LLVM_COV=$(command -v llvm-cov)
        LLVM_PROFDATA=$(command -v llvm-profdata)
        export LLVM_COV LLVM_PROFDATA
    fi
fi

mkdir -p "$OUT_DIR"

printf '==> cargo llvm-cov: running the workspace test suite with instrumentation\n'
(cd "$CORE_DIR" && cargo llvm-cov --workspace --no-report)

printf '==> export coverage.json and lcov.info\n'
(cd "$CORE_DIR" && cargo llvm-cov report --json --summary-only \
    --ignore-filename-regex "$IGNORE_REGEX" --output-path "$JSON")
(cd "$CORE_DIR" && cargo llvm-cov report --lcov \
    --ignore-filename-regex "$IGNORE_REGEX" --output-path "$LCOV")

# covered/count for lines, regions and functions of one crate, as one line of
# space-separated integers. Prints nothing when the crate has no report entry.
crate_totals() {
    jq -r --arg crate "$1" '
        [ .data[].files[]
          | select(.filename | test("/crates/" + $crate + "/"))
          | .summary ]
        | if length == 0 then empty
          else [ (map(.lines.covered) | add), (map(.lines.count) | add),
                 (map(.regions.covered) | add), (map(.regions.count) | add),
                 (map(.functions.covered) | add), (map(.functions.count) | add) ]
               | map(tostring) | join(" ")
          end
    ' "$JSON"
}

percent() { # covered count -> "97.31"
    if [ "$2" -eq 0 ]; then
        printf '0.00'
    else
        awk -v covered="$1" -v count="$2" 'BEGIN { printf "%.2f", covered * 100 / count }'
    fi
}

below_threshold() { # value threshold -> success when value < threshold
    awk -v value="$1" -v min="$2" 'BEGIN { exit !(value + 0 < min + 0) }'
}

rows=()
failed=0

row() { # crate lines regions functions status
    rows+=("$(printf '%-14s %8s %9s %11s  %s' "$@")")
}

row "crate" "lines" "regions" "functions" "status"

for crate in $GATED_CRATES; do
    totals=$(crate_totals "$crate")
    if [ -z "$totals" ]; then
        row "$crate" "n/a" "n/a" "n/a" "missing from the report"
        failed=1
        continue
    fi
    read -r lc lt rc rt fc ft <<<"$totals"
    lp=$(percent "$lc" "$lt")
    rp=$(percent "$rc" "$rt")
    fp=$(percent "$fc" "$ft")
    if below_threshold "$lp" "$MIN_LINES"; then
        short=$(awk -v value="$lp" -v min="$MIN_LINES" 'BEGIN { printf "%.2f", min - value }')
        row "$crate" "$lp%" "$rp%" "$fp%" "FAIL: below ${MIN_LINES}% by ${short} pp"
        failed=1
    else
        row "$crate" "$lp%" "$rp%" "$fp%" "ok"
    fi
done

for crate in $REPORT_ONLY_CRATES; do
    totals=$(crate_totals "$crate")
    if [ -z "$totals" ]; then
        row "$crate" "n/a" "n/a" "n/a" "report only (not in A11)"
        continue
    fi
    read -r lc lt rc rt fc ft <<<"$totals"
    row "$crate" "$(percent "$lc" "$lt")%" "$(percent "$rc" "$rt")%" \
        "$(percent "$fc" "$ft")%" "report only (not in A11)"
done

printf '\n'
{
    printf '%s\n' "${rows[@]}"
    printf '\nline gate: %s%% (MIN_LINES) for: %s\n' "$MIN_LINES" "$GATED_CRATES"
} | tee "$SUMMARY"
printf 'json: %s\nlcov: %s\nsummary: %s\n' "$JSON" "$LCOV" "$SUMMARY"

if [ "$failed" -eq 1 ] && [ "$REPORT_ONLY" -eq 0 ]; then
    printf '\ncoverage: FAILED, at least one gated crate is below %s%% line coverage\n' "$MIN_LINES" >&2
    exit 1
fi

exit 0
