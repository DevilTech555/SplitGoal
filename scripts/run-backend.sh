#!/usr/bin/env bash
# Runs the SplitGoal backend from source, from the directory the .env lives in.
#
#   ./scripts/run-backend.sh              # foreground, Ctrl-C to stop
#   nohup ./scripts/run-backend.sh &      # leave it running
#
# Must be run from `backend/` (or anywhere) — it cds itself there. dotenvy loads
# `backend/.env` relative to the *working directory*, not the crate, so the cd is
# not cosmetic.
set -euo pipefail

_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=toolchain.sh
. "$_ROOT/scripts/toolchain.sh"

cd "$_ROOT/backend"
exec cargo run -q -p server --bin splitgoal-server