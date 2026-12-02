#!/usr/bin/env bash

#
# © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
# Contributors: denbond7
#

set -euo pipefail

format_test_progress() {
  local non_passed_tests_file="${1:-}"
  local test_summary_file="${2:-}"

  awk -v non_passed_tests_file="$non_passed_tests_file" \
      -v test_summary_file="$test_summary_file" '
    function readable_test_name(raw_name, opening_parenthesis, method_name, qualified_class_name, class_name) {
      opening_parenthesis = index(raw_name, "(")

      if (opening_parenthesis > 1 && substr(raw_name, length(raw_name), 1) == ")") {
        method_name = substr(raw_name, 1, opening_parenthesis - 1)
        qualified_class_name = substr(raw_name, opening_parenthesis + 1, length(raw_name) - opening_parenthesis - 1)
        class_name = qualified_class_name
        sub(/^.*\./, "", class_name)

        return class_name "#" method_name
      }

      return raw_name
    }

    function print_progress(raw_name, status, elapsed_seconds) {
      if (elapsed_seconds >= 0) {
        printf "[TEST] %s %s (%ds)\n", readable_test_name(raw_name), status, elapsed_seconds
      } else {
        printf "[TEST] %s %s\n", readable_test_name(raw_name), status
      }

      fflush()
    }

    /^started: / {
      test_name = substr($0, length("started: ") + 1)
      started_at[test_name] = systime()
      if (run_started_at == 0) {
        run_started_at = started_at[test_name]
      }
      outcome[test_name] = ""
      final_outcome[test_name] = "INCOMPLETE"
      print_progress(test_name, "STARTED", -1)
      next
    }

    /^failed: / {
      test_name = substr($0, length("failed: ") + 1)
      outcome[test_name] = "FAILED"
      final_outcome[test_name] = "FAILED"
      elapsed_seconds = (test_name in started_at) ? systime() - started_at[test_name] : -1
      print_progress(test_name, "FAILED", elapsed_seconds)
      next
    }

    /^assumption failed: / {
      test_name = substr($0, length("assumption failed: ") + 1)
      outcome[test_name] = "SKIPPED"
      final_outcome[test_name] = "SKIPPED"
      elapsed_seconds = (test_name in started_at) ? systime() - started_at[test_name] : -1
      print_progress(test_name, "SKIPPED", elapsed_seconds)
      next
    }

    /^ignored: / {
      test_name = substr($0, length("ignored: ") + 1)
      outcome[test_name] = "SKIPPED"
      final_outcome[test_name] = "SKIPPED"
      print_progress(test_name, "SKIPPED", -1)
      next
    }

    /^finished: / {
      test_name = substr($0, length("finished: ") + 1)

      if (outcome[test_name] == "") {
        elapsed_seconds = (test_name in started_at) ? systime() - started_at[test_name] : -1
        final_outcome[test_name] = "PASSED"
        print_progress(test_name, "PASSED", elapsed_seconds)
      }

      delete started_at[test_name]
      delete outcome[test_name]
    }

    END {
      for (test_name in started_at) {
        if (outcome[test_name] == "") {
          final_outcome[test_name] = "INCOMPLETE"
        }
      }

      for (test_name in final_outcome) {
        if (final_outcome[test_name] == "PASSED") {
          passed_count++
        } else if (final_outcome[test_name] == "FAILED") {
          failed_count++
        } else if (final_outcome[test_name] == "SKIPPED") {
          skipped_count++
        } else if (final_outcome[test_name] == "INCOMPLETE") {
          incomplete_count++
        }

        if (non_passed_tests_file != "" && \
            (final_outcome[test_name] == "FAILED" || final_outcome[test_name] == "INCOMPLETE")) {
          print final_outcome[test_name] "\t" test_name >> non_passed_tests_file
        }
      }

      if (non_passed_tests_file != "") {
        close(non_passed_tests_file)
      }

      if (test_summary_file != "") {
        print "PASSED=" (passed_count + 0) > test_summary_file
        print "FAILED=" (failed_count + 0) >> test_summary_file
        print "SKIPPED=" (skipped_count + 0) >> test_summary_file
        print "INCOMPLETE=" (incomplete_count + 0) >> test_summary_file
        close(test_summary_file)
      }

      total_count = passed_count + failed_count + skipped_count + incomplete_count
      run_elapsed_seconds = (run_started_at > 0) ? systime() - run_started_at : 0

      print ""
      print "[TEST] ------------------------------------------------------------"
      printf "[TEST] SUMMARY: %d total, %d passed, %d failed, %d skipped", \
        total_count, passed_count, failed_count, skipped_count
      if (incomplete_count > 0) {
        printf ", %d incomplete", incomplete_count
      }
      printf " (%ds)\n", run_elapsed_seconds
      print "[TEST] ------------------------------------------------------------"
      fflush()
    }
  '
}

find_test_source_line() {
  local source_file="$1"
  local test_method="$2"
  local match=""

  match="$(grep -n -m 1 -F "fun ${test_method}(" "$source_file" || true)"
  if [[ -z "$match" ]]; then
    match="$(grep -n -m 1 -F "fun \`${test_method}\`" "$source_file" || true)"
  fi

  if [[ -n "$match" ]]; then
    printf '%s' "${match%%:*}"
  fi
}

github_repository_slug() {
  if [[ -n "${SEMAPHORE_GIT_REPO_SLUG:-}" ]]; then
    printf '%s' "$SEMAPHORE_GIT_REPO_SLUG"
    return
  fi

  local remote_url
  remote_url="$(git remote get-url origin 2>/dev/null || true)"
  remote_url="${remote_url%.git}"

  case "$remote_url" in
    git@github.com:*) printf '%s' "${remote_url#git@github.com:}" ;;
    https://github.com/*) printf '%s' "${remote_url#https://github.com/}" ;;
  esac
}

print_non_passed_tests() {
  local non_passed_tests_file="$1"
  [[ -s "$non_passed_tests_file" ]] || return 0

  local repository_slug
  local commit_sha
  repository_slug="$(github_repository_slug)"
  commit_sha="${SEMAPHORE_GIT_SHA:-$(git rev-parse HEAD)}"

  echo ""
  echo "[TEST] FAILED OR INCOMPLETE TESTS"
  echo "[TEST] ------------------------------------------------------------"

  while IFS= read -r non_passed_test; do
    local raw_test_name="${non_passed_test#*$'\t'}"
    if [[ "$raw_test_name" == "$non_passed_test" ]]; then
      raw_test_name="$non_passed_test"
    fi

    local test_method="${raw_test_name%%(*}"
    local qualified_class_name="${raw_test_name#*(}"
    qualified_class_name="${qualified_class_name%)}"
    qualified_class_name="${qualified_class_name%%\$*}"

    local class_name="${qualified_class_name##*.}"
    local display_name="${class_name}#${test_method}"
    local source_path="FlowCrypt/src/androidTest/java/${qualified_class_name//./\/}.kt"

    if [[ ! -f "$source_path" ]]; then
      source_path="FlowCrypt/src/androidTest/java/${qualified_class_name//./\/}.java"
    fi

    if [[ ! -f "$source_path" ]]; then
      source_path="$(find FlowCrypt/src/androidTest -type f \
        | grep -E "/${class_name}\\.(kt|java)$" \
        | head -n 1 || true)"
    fi

    if [[ -z "$source_path" ]]; then
      echo "[TEST] - $display_name"
      continue
    fi

    local source_method="${test_method%%[*}"
    local source_line
    source_line="$(find_test_source_line "$source_path" "$source_method")"

    if [[ -n "$repository_slug" ]]; then
      local source_url="https://github.com/${repository_slug}/blob/${commit_sha}/${source_path}"
      if [[ -n "$source_line" ]]; then
        source_url+="#L${source_line}"
      fi
      echo "[TEST] - ${display_name}: ${source_url}"
    elif [[ -n "$source_line" ]]; then
      echo "[TEST] - ${display_name}: ${source_path}:${source_line}"
    else
      echo "[TEST] - ${display_name}: ${source_path}"
    fi
  done < "$non_passed_tests_file"

  echo "[TEST] ------------------------------------------------------------"
}

if [[ "${1:-}" == "--format-only" ]]; then
  shift
  format_test_progress "$@"
  exit 0
fi

if [[ "$#" -eq 0 ]]; then
  echo "Usage: $0 <instrumentation-test-command> [arguments...]"
  exit 1
fi

logcat_log_file="${LOGCAT_LOG_FILE:-$HOME/logcat_log.txt}"
test_command_log_file="${INSTRUMENTATION_COMMAND_LOG_FILE:-$HOME/instrumentation-command.log}"
stream_dir="$(mktemp -d)"
logcat_fifo="$stream_dir/logcat"
test_summary_file="$stream_dir/test-summary.env"
non_passed_tests_file="${INSTRUMENTATION_NON_PASSED_TESTS_FILE:-$HOME/instrumentation-non-passed-tests.txt}"
logcat_pid=""
formatter_pid=""
test_command_pid=""
watchdog_pid=""
watchdog_failure_file="${EMULATOR_WATCHDOG_FAILURE_FILE:-$HOME/emulator-watchdog.failed}"
# Optional deadline, counted from the job start, for the whole test command.
# A job stopped by Semaphore's execution_time_limit skips its epilogue, so it
# publishes no logcat, screenshots, or host metrics. Stopping the tests earlier
# makes the job fail instead, and on_fail still has time to collect them.
job_started_at="${CI_JOB_STARTED_AT:-}"
job_deadline_minutes="${INSTRUMENTATION_TESTS_JOB_DEADLINE_MINUTES:-}"
job_deadline_at=""
test_command_timeout_exit_code=124
test_command_kill_after_seconds=30
test_command_timed_out=false

terminate_test_command() {
  [[ -n "$test_command_pid" ]] || return 0
  kill -0 -- "-$test_command_pid" 2>/dev/null || return 0

  kill -TERM -- "-$test_command_pid" 2>/dev/null || true
  sleep 2
  kill -KILL -- "-$test_command_pid" 2>/dev/null || true
}

cleanup() {
  local test_command_result="$?"
  trap - EXIT
  set +e

  terminate_test_command

  if [[ -n "$watchdog_pid" ]] && kill -0 "$watchdog_pid" 2>/dev/null; then
    kill "$watchdog_pid" 2>/dev/null || true
  fi

  if [[ -n "$watchdog_pid" ]]; then
    wait "$watchdog_pid" 2>/dev/null || true
  fi

  if [[ -n "$logcat_pid" ]] && kill -0 "$logcat_pid" 2>/dev/null; then
    kill "$logcat_pid" 2>/dev/null || true
  fi

  if [[ -n "$logcat_pid" ]]; then
    wait "$logcat_pid" 2>/dev/null || true
  fi

  if [[ -n "$formatter_pid" ]]; then
    wait "$formatter_pid" 2>/dev/null || true
  fi

  print_non_passed_tests "$non_passed_tests_file"

  # Tests that were never started because of the deadline must not let the
  # job pass, even if every test that did run passed.
  if [[ "$test_command_result" -ne 0 && "$test_command_timed_out" == false && \
        ! -f "$watchdog_failure_file" && -f "$test_summary_file" ]]; then
    local PASSED=0 FAILED=0 INCOMPLETE=0 SKIPPED=0
    # shellcheck disable=SC1090
    source "$test_summary_file"
    if [[ "$PASSED" -gt 0 && "$FAILED" -eq 0 && "$INCOMPLETE" -eq 0 ]]; then
      echo "[TEST] Overriding exit code: all $PASSED executed test(s) ultimately passed (non-final failures were retried successfully)."
      test_command_result=0
    fi
  fi

  rm -rf "$stream_dir"

  exit "$test_command_result"
}

trap cleanup EXIT

if ! command -v setsid >/dev/null 2>&1; then
  echo "setsid is required to stop the full instrumentation test process tree"
  exit 1
fi

test_command=("$@")
if [[ -n "$job_started_at" || -n "$job_deadline_minutes" ]]; then
  if [[ ! "$job_started_at" =~ ^[0-9]+$ || ! "$job_deadline_minutes" =~ ^[0-9]+$ ]]; then
    echo "CI_JOB_STARTED_AT (epoch seconds) and INSTRUMENTATION_TESTS_JOB_DEADLINE_MINUTES" \
      "must both be set to integers to enable the deadline"
    exit 2
  fi

  job_deadline_at=$(( job_started_at + job_deadline_minutes * 60 ))
  test_time_budget_seconds=$(( job_deadline_at - $(date +%s) ))
  if (( test_time_budget_seconds <= 0 )); then
    echo "[TEST] No time left before the ${job_deadline_minutes}-minute job deadline; not starting the tests."
    test_command_timed_out=true
    exit "$test_command_timeout_exit_code"
  fi

  echo "[TEST] Tests will be stopped after ${test_time_budget_seconds}s" \
    "(the ${job_deadline_minutes}-minute job deadline)."
  # timeout signals its whole process group, which setsid below creates, so
  # Gradle and all of its adb children are stopped together.
  test_command=(timeout --signal=TERM --kill-after="${test_command_kill_after_seconds}s" \
    "${test_time_budget_seconds}s" "${test_command[@]}")
fi

# AndroidJUnitRunner publishes per-test events with the TestRunner logcat tag.
# Keep the original events as an artifact and print concise progress to the CI log.
adb logcat -c
mkfifo "$logcat_fifo"
: > "$non_passed_tests_file"

tee "$logcat_log_file" < "$logcat_fifo" | format_test_progress "$non_passed_tests_file" "$test_summary_file" &
formatter_pid=$!

adb logcat -v raw TestRunner:I '*:S' > "$logcat_fifo" &
logcat_pid=$!

rm -f "$watchdog_failure_file"
: > "$test_command_log_file"

# Give the test command its own process group. If the Android guest becomes
# unusable, the watchdog can stop Gradle and all of its adb children together.
setsid "${test_command[@]}" > >(tee -a "$test_command_log_file") 2>&1 &
test_command_pid=$!

./script/ci-emulator-watchdog.sh "$test_command_pid" &
watchdog_pid=$!

test_command_result=0
wait "$test_command_pid" || test_command_result=$?
test_command_pid=""

# timeout exits with 124 after SIGTERM and 137 after SIGKILL, so the clock is
# a more reliable signal than the exit code.
if [[ -n "$job_deadline_at" && "$test_command_result" -ne 0 ]] && (( $(date +%s) >= job_deadline_at )); then
  echo "[TEST] Tests were stopped at the ${job_deadline_minutes}-minute job deadline, so on_fail can publish debug info."
  test_command_timed_out=true
  test_command_result="$test_command_timeout_exit_code"
fi

# A short Gradle run can finish between watchdog probes. Inspect the completed
# command log before stopping the watchdog so device-offline failures cannot be
# reported as BUILD SUCCESSFUL with zero executed tests.
if ./script/ci-emulator-watchdog.sh --check-log; then
  echo "[TEST] Instrumentation command completed after a fatal emulator transport/service error."
  printf 'Fatal emulator error found in completed instrumentation output at %s\n' \
    "$(date -u '+%Y-%m-%d %H:%M:%S UTC')" > "$watchdog_failure_file"
  test_command_result=86
fi

if kill -0 "$watchdog_pid" 2>/dev/null; then
  kill "$watchdog_pid" 2>/dev/null || true
fi
wait "$watchdog_pid" 2>/dev/null || true
watchdog_pid=""

if [[ -f "$watchdog_failure_file" ]]; then
  echo "[TEST] Emulator watchdog stopped the test run; see emulator-watchdog.log artifact."
  test_command_result=86
fi

exit "$test_command_result"
