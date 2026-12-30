#!/usr/bin/env bash
# Developer equivalent of the repository and Android core checks.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 tools/check_project.py
cd android-app/UnoOneAgent
./gradlew --no-daemon --no-parallel --max-workers=2 -Dorg.gradle.jvmargs=-Xmx4g "$@" :core:testDebugUnitTest
