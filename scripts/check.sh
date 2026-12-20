#!/usr/bin/env bash
# Runs the backend tests and prints a short summary: compile errors, or each failing test with its message.
# Usage: scripts/check.sh [--update-api]   (from anywhere). --update-api rewrites docs/openapi.json from the running code.
cd "$(dirname "$0")/../backend" || exit 1
tasks="test"
[ "$1" = "--update-api" ] && { export UPDATE_OPENAPI=1; tasks="cleanTest test"; }   # cleanTest: the env var is not a Gradle input
./gradlew $tasks --console=plain > /tmp/tracker-test.log 2>&1
code=$?
if [ $code -eq 0 ]; then echo "ALL TESTS PASS"; exit 0; fi
echo "FAILED (exit $code)"
grep -E "error:|warning: \[|symbol:|location:|Execution failed" -A2 /tmp/tracker-test.log | head -60
python3 - <<'PY'
import glob, xml.etree.ElementTree as ET
for f in glob.glob('build/test-results/test/*.xml'):
    for tc in ET.parse(f).getroot().iter('testcase'):
        for fl in list(tc.findall('failure')) + list(tc.findall('error')):
            print('==', tc.get('classname').split('.')[-1], tc.get('name'))
            print((fl.get('message') or '')[:500])
PY
