#!/usr/bin/env bash
set -Eeuo pipefail
cd project
REPORT="engineering-lab-report.txt"
: > "$REPORT"
run() {
  echo -e "\n>>> $*" | tee -a "$REPORT"
  "$@" 2>&1 | tee -a "$REPORT"
}
fail() { echo "FAILED: $*" | tee -a "$REPORT"; exit 1; }
echo "Project: $PROJECT" | tee -a "$REPORT"
echo "Commit: $(git rev-parse HEAD)" | tee -a "$REPORT"
case "$PROJECT" in
  3scan)
    run gradle --no-daemon testDebugUnitTest
    run gradle --no-daemon assembleDebug
    ;;
  Sudio)
    run npm test
    ;;
  inteligen)
    run python -m pip install -r requirements.txt pytest
    run python -m pytest -q
    run python -m compileall -q app scripts
    ;;
  sunp)
    run npm test
    if node -e "process.exit(require('./package.json').scripts?.['test:server'] ? 0 : 1)"; then run npm run test:server; fi
    ;;
  payesh)
    if [[ -f app/src/main/rust/Cargo.toml ]]; then
      run cargo test --manifest-path app/src/main/rust/Cargo.toml
    fi
    run gradle --no-daemon testDebugUnitTest
    run gradle --no-daemon assembleDebug
    ;;
  Payeshgpt)
    if [[ -f Cargo.toml ]]; then run cargo test --workspace; elif [[ -f server/Cargo.toml ]]; then run cargo test --manifest-path server/Cargo.toml; else fail "No Rust manifest found"; fi
    ;;
  for)
    if [[ -f native/package.json ]] && node -e "process.exit(require('./native/package.json').scripts?.test ? 0 : 1)"; then (cd native && run npm test); fi
    run bash native/build.sh
    ;;
  lanbarshey)
    test -s index.html || fail "index.html missing"
    if [[ -f package.json ]] && node -e "process.exit(require('./package.json').scripts?.test ? 0 : 1)"; then run npm test; fi
    node - <<'NODE' 2>&1 | tee -a "$REPORT"
const fs=require('fs');
const html=fs.readFileSync('index.html','utf8');
if (!/<html[\s>]/i.test(html)) throw new Error('HTML document root missing');
for (const m of html.matchAll(/<script\b[^>]*>([\s\S]*?)<\/script>/gi)) {
  if (m[1].trim()) new Function(m[1]);
}
console.log('HTML and inline JavaScript syntax OK');
NODE
    ;;
  Unicode)
    test -s index.html || fail "index.html missing"
    grep -q 'TextEncoder' index.html
    grep -q 'TextDecoder' index.html
    grep -q 'hwBoard' index.html
    node - <<'NODE' 2>&1 | tee -a "$REPORT"
const fs=require('fs');
const html=fs.readFileSync('index.html','utf8');
for (const m of html.matchAll(/<script\b[^>]*>([\s\S]*?)<\/script>/gi)) if(m[1].trim()) new Function(m[1]);
console.log('Unicode static app syntax OK');
NODE
    if [[ -f android/gradlew ]]; then
      chmod +x android/gradlew
      run android/gradlew -p android --no-daemon testDebugUnitTest
      run android/gradlew -p android --no-daemon assembleDebug
    fi
    ;;
  *) fail "Unknown project: $PROJECT" ;;
esac
echo -e "\nRESULT: PASS (project checks completed; no deployment performed)" | tee -a "$REPORT"
