#!/usr/bin/env bash
set -euo pipefail
exec nice -n 10 python3 "$(cd -- "$(dirname -- "$0")" && pwd)/hqgram_linux.py" "$@"
