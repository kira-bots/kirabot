#!/usr/bin/env bash
# Prepares a ui-test-actions session on this runner (T-R1-PLAT-02, T-R1-CI-02):
#   ui-session.sh prepare            -> private one-time bearer, prints sha256 to $GITHUB_OUTPUT
#   ui-session.sh observe [--prepare=<stem>=<cmd>…] <workflows…> -> starts ui-observer.py in the background
#   ui-session.sh verify             -> waits for the observer, prints its log, fails if it failed
#   ui-session.sh cleanup            -> removes the bearer
set -euo pipefail
work="${RUNNER_TEMP:?}/kira-ui"
py="$(command -v python3 || command -v python)"
case "${1:-}" in
  prepare)
    mkdir -p "$work"
    # Git Bash on Windows cannot set POSIX modes; RUNNER_TEMP is private to the job there anyway.
    chmod 700 "$work" 2>/dev/null || true
    "$py" - "$work/token" <<'PY'
import hashlib, os, secrets, sys
token = secrets.token_hex(32)
print(f"::add-mask::{token}", flush=True)
fd = os.open(sys.argv[1], os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
with os.fdopen(fd, "w") as handle:
    handle.write(token)
with open(os.environ["GITHUB_OUTPUT"], "a") as out:
    print(f"digest={hashlib.sha256(token.encode()).hexdigest()}", file=out)
PY
    ;;
  observe)
    shift
    args=()
    # --prepare=<workflow stem>=<shell command> runs the command on the runner just before that workflow.
    for wf in "$@"; do
      if [[ "$wf" == --prepare=* ]]; then args+=(--prepare "${wf#--prepare=}"); else args+=(--workflow "$wf"); fi
    done
    (
      set +e
      "$py" testing/ci/ui-observer.py --harness "${UI_HARNESS:-$PWD/.ui-harness}" --token-file "$work/token" \
        --evidence "$work/evidence" "${args[@]}"
      echo "$?" > "$work/observer.exit"
    ) > "$work/observer.log" 2>&1 &
    ;;
  verify)
    for _ in $(seq 1 120); do [[ -f "$work/observer.exit" ]] && break; sleep 1; done
    cat "$work/observer.log" || true
    test "$(cat "$work/observer.exit" 2>/dev/null)" = 0
    ;;
  cleanup)
    rm -f "$work/token"
    ;;
  *)
    echo "usage: $0 prepare|observe|verify|cleanup" >&2
    exit 2
    ;;
esac
