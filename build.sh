#!/bin/bash
# Compile JossLink.apk sans Gradle ni bibliothèque externe :
# uniquement le SDK Android (aapt2, d8, zipalign, apksigner) et un JDK.
set -euo pipefail
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BT="$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)"
PLATFORM="$SDK/platforms/android-34/android.jar"
if [ -z "${JAVA_HOME:-}" ]; then
  JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
fi
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

VERSION_CODE=24
VERSION_NAME=3.2

rm -rf build
mkdir -p build/gen build/classes build/dex

echo "→ Ressources"
"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -I "$PLATFORM" --manifest AndroidManifest.xml \
  --min-sdk-version 23 --target-sdk-version 34 \
  --version-code $VERSION_CODE --version-name $VERSION_NAME \
  -A assets --java build/gen -o build/base.apk build/res.zip

echo "→ Java"
javac -source 8 -target 8 -bootclasspath "$PLATFORM:$BT/core-lambda-stubs.jar" -encoding UTF-8 \
  -Xlint:-options -Xlint:deprecation -d build/classes \
  $(find src build/gen -name '*.java')

echo "→ DEX"
"$BT/d8" --release --min-api 23 --lib "$PLATFORM" --output build/dex \
  $(find build/classes -name '*.class')

echo "→ APK"
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk

# Signature : le mot de passe du keystore n'est jamais dans le dépôt.
# Il est lu dans keystore/password (dossier ignoré par git) ou dans $JOSSLINK_KS_PASS.
KS=keystore/drumseq.jks
PASSFILE=keystore/password
if [ ! -f "$KS" ]; then
  mkdir -p keystore
  if [ -z "${JOSSLINK_KS_PASS:-}" ] && [ ! -f "$PASSFILE" ]; then
    (LC_ALL=C tr -dc 'A-Za-z0-9' < /dev/urandom | head -c 24) > "$PASSFILE"
  fi
  P="${JOSSLINK_KS_PASS:-$(cat "$PASSFILE")}"
  keytool -genkeypair -keystore "$KS" -storepass "$P" -keypass "$P" \
    -alias drumseq -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=JossLink" >/dev/null
fi
P="${JOSSLINK_KS_PASS:-$(cat "$PASSFILE" 2>/dev/null || true)}"
if [ -z "$P" ]; then
  echo "Mot de passe du keystore introuvable : mets-le dans $PASSFILE ou dans JOSSLINK_KS_PASS" >&2
  exit 1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$P" --key-pass "pass:$P" \
  --out JossLink.apk build/aligned.apk

echo "✓ JossLink.apk prêt"
