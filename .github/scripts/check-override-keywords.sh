#!/usr/bin/env bash
set -euo pipefail

# Checks the PR body for [test_*] override keywords.
# Inputs (env vars): EVENT_NAME, PR_BODY
# Outputs: writes override=true/false pairs to $GITHUB_OUTPUT and a summary table to $GITHUB_STEP_SUMMARY

if [[ "$EVENT_NAME" != "pull_request" ]]; then
  echo "Non-PR event, setting all overrides to true (except test_skip)"
  for override in test_all test_native test_integration test_docs test_format; do
    echo "$override=true" >> "$GITHUB_OUTPUT"
  done
  echo "test_skip=false" >> "$GITHUB_OUTPUT"
  # opt-in jobs only run on PRs, never on pushes to main or tags
  # likewise, the Scala 2 jobs only run sanity tests outside of PRs, like the macOS and static ones
  # (and so do the JVM LTS, Windows LTS and Linux ARM64 RC jobs)
  # Pushes to main and v* tags must run exactly the same set of tests, so that a release never
  # runs anything main hasn't already run: keep treating every non-PR event the same here.
  for override in test_legacy_lts test_legacy_lts_rc test_lts_rc test_lts_all_platforms test_rc_arm64 test_all_scala_2_12 test_all_scala_2_13; do
    echo "$override=false" >> "$GITHUB_OUTPUT"
  done
  exit 0
fi

TEST_ALL=false; TEST_NATIVE=false; TEST_INTEGRATION=false; TEST_DOCS=false; TEST_FORMAT=false; TEST_SKIP=false
TEST_LEGACY_LTS=false; TEST_LEGACY_LTS_RC=false; TEST_LTS_RC=false; TEST_LTS_ALL_PLATFORMS=false; TEST_RC_ARM64=false
TEST_ALL_SCALA_2=false; TEST_ALL_SCALA_2_12=false; TEST_ALL_SCALA_2_13=false

check_override() {
  local keyword="$1"
  local var_name="$2"
  if printf '%s' "$PR_BODY" | grep -qF "$keyword"; then
    eval "$var_name=true"
    echo "Override $keyword found"
  fi
}

check_override "[test_all]" "TEST_ALL"
check_override "[test_native]" "TEST_NATIVE"
check_override "[test_integration]" "TEST_INTEGRATION"
check_override "[test_docs]" "TEST_DOCS"
check_override "[test_format]" "TEST_FORMAT"
check_override "[test_skip]" "TEST_SKIP"
check_override "[test_legacy_lts]" "TEST_LEGACY_LTS"
check_override "[test_legacy_lts_rc]" "TEST_LEGACY_LTS_RC"
check_override "[test_lts_rc]" "TEST_LTS_RC"
check_override "[test_lts_all_platforms]" "TEST_LTS_ALL_PLATFORMS"
check_override "[test_rc_arm64]" "TEST_RC_ARM64"
check_override "[test_all_scala_2]" "TEST_ALL_SCALA_2"
check_override "[test_all_scala_2_12]" "TEST_ALL_SCALA_2_12"
check_override "[test_all_scala_2_13]" "TEST_ALL_SCALA_2_13"

# [test_all] also enables the opt-in jobs
if [[ "$TEST_ALL" == "true" ]]; then
  TEST_LEGACY_LTS=true
  TEST_LTS_RC=true
  TEST_LTS_ALL_PLATFORMS=true
  TEST_RC_ARM64=true
fi

# The Scala 3.3 LTS RC suites only ever run when asked for: with [test_legacy_lts_rc] alone,
# or along with the rest of the Scala 3.3 LTS tests
if [[ "$TEST_ALL" == "true" || "$TEST_LEGACY_LTS" == "true" ]]; then
  TEST_LEGACY_LTS_RC=true
fi

# The Scala 2.12 and 2.13 jobs only run sanity tests, unless all of their tests were requested
if [[ "$TEST_ALL" == "true" || "$TEST_ALL_SCALA_2" == "true" ]]; then
  TEST_ALL_SCALA_2_12=true
  TEST_ALL_SCALA_2_13=true
fi

echo "Override keywords:"
echo "  test_all=$TEST_ALL"
echo "  test_native=$TEST_NATIVE"
echo "  test_integration=$TEST_INTEGRATION"
echo "  test_docs=$TEST_DOCS"
echo "  test_format=$TEST_FORMAT"
echo "  test_skip=$TEST_SKIP"
echo "  test_legacy_lts=$TEST_LEGACY_LTS"
echo "  test_legacy_lts_rc=$TEST_LEGACY_LTS_RC"
echo "  test_lts_rc=$TEST_LTS_RC"
echo "  test_lts_all_platforms=$TEST_LTS_ALL_PLATFORMS"
echo "  test_rc_arm64=$TEST_RC_ARM64"
echo "  test_all_scala_2_12=$TEST_ALL_SCALA_2_12"
echo "  test_all_scala_2_13=$TEST_ALL_SCALA_2_13"

echo "test_all=$TEST_ALL" >> "$GITHUB_OUTPUT"
echo "test_native=$TEST_NATIVE" >> "$GITHUB_OUTPUT"
echo "test_integration=$TEST_INTEGRATION" >> "$GITHUB_OUTPUT"
echo "test_docs=$TEST_DOCS" >> "$GITHUB_OUTPUT"
echo "test_format=$TEST_FORMAT" >> "$GITHUB_OUTPUT"
echo "test_skip=$TEST_SKIP" >> "$GITHUB_OUTPUT"
echo "test_legacy_lts=$TEST_LEGACY_LTS" >> "$GITHUB_OUTPUT"
echo "test_legacy_lts_rc=$TEST_LEGACY_LTS_RC" >> "$GITHUB_OUTPUT"
echo "test_lts_rc=$TEST_LTS_RC" >> "$GITHUB_OUTPUT"
echo "test_lts_all_platforms=$TEST_LTS_ALL_PLATFORMS" >> "$GITHUB_OUTPUT"
echo "test_rc_arm64=$TEST_RC_ARM64" >> "$GITHUB_OUTPUT"
echo "test_all_scala_2_12=$TEST_ALL_SCALA_2_12" >> "$GITHUB_OUTPUT"
echo "test_all_scala_2_13=$TEST_ALL_SCALA_2_13" >> "$GITHUB_OUTPUT"

echo "## Override keywords" >> "$GITHUB_STEP_SUMMARY"
echo "| Keyword | Active |" >> "$GITHUB_STEP_SUMMARY"
echo "|---------|--------|" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_all] | $TEST_ALL |" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_native] | $TEST_NATIVE |" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_integration] | $TEST_INTEGRATION |" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_docs] | $TEST_DOCS |" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_format] | $TEST_FORMAT |" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_skip] | $TEST_SKIP |" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_legacy_lts] | $TEST_LEGACY_LTS |" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_legacy_lts_rc] | $TEST_LEGACY_LTS_RC |" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_lts_rc] | $TEST_LTS_RC |" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_lts_all_platforms] | $TEST_LTS_ALL_PLATFORMS |" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_rc_arm64] | $TEST_RC_ARM64 |" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_all_scala_2_12] (or [test_all_scala_2]) | $TEST_ALL_SCALA_2_12 |" >> "$GITHUB_STEP_SUMMARY"
echo "| [test_all_scala_2_13] (or [test_all_scala_2]) | $TEST_ALL_SCALA_2_13 |" >> "$GITHUB_STEP_SUMMARY"
