# Sourced, after jdk.sh, by the checks that run a dev.apksim *Check class: `java_check ARGS...` is `$JDK/bin/java ARGS...`
# with a temporary folder of this script's own, $T, which goes when the script ends: passed, failed or told to stop. The
# class cannot be left to remove its own files: one that failed ends with System.exit. The JVM is a child, because a
# script that became it (exec) runs no trap, and it is ended with the script: by itself it would outlive a kill of the
# script's PID.
T="$(mktemp -d)"
JAVA_PID=""
trap '[[ -z "$JAVA_PID" ]] || { kill "$JAVA_PID"; wait "$JAVA_PID"; } 2>/dev/null || true; rm -rf "$T"' EXIT
java_check() {
  local rc=0
  "$JDK/bin/java" -Djava.io.tmpdir="$T" "$@" &
  JAVA_PID=$!
  wait "$JAVA_PID" || rc=$?
  JAVA_PID=""
  return "$rc"
}
