# Source this to put the user-local toolchains on PATH:
#
#   . scripts/toolchain.sh
#
# Nothing here is installed system-wide: rustup lives in ~/.cargo and the
# Temurin JDK 21 in ~/.jdks, so no sudo is required to build this repo.
# scripts/run-backend.sh sources it automatically.

_SPLITGOAL_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export SPLITGOAL_ROOT="$_SPLITGOAL_ROOT"

export JAVA_HOME="${JAVA_HOME:-$HOME/.jdks/temurin21}"
export PATH="$HOME/.cargo/bin:$JAVA_HOME/bin:$PATH"

# SQLx needs a reachable database. 5433, not the postgres convention 5432: the
# auth_service dev stack publishes its own postgres there. SplitGoal's cluster is
# defined by deploy/docker-compose.dev.yml, which reads the same port from
# deploy/.env. The two must agree.
export DATABASE_URL="${DATABASE_URL:-postgres://splitgoal:splitgoal@localhost:5433/splitgoal}"