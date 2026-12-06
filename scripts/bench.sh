#!/usr/bin/env bash
# Measure the first on-disk SQLite write and block-inspection baseline.
set -euo pipefail
cd "$(dirname "$0")/.."

rows=${1:-100000}
if [[ $# -gt 1 || ! $rows =~ ^[1-9][0-9]{0,6}$ ]]; then
  echo "Usage: $0 [1-9999999 rows]" >&2
  exit 2
fi

JL_BENCH_ROWS=$rows ./gradlew test --tests '*WriterBenchmark' --rerun --console=plain --info
