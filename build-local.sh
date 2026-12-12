#!/usr/bin/env bash
# Android command-line build, independent of Gradle and Maven.
set -euo pipefail
cd "$(dirname "$0")"
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
bt="${BUILD_TOOLS:-${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/35.0.0}"
platform="${ANDROID_JAR:-${ANDROID_HOME:-$HOME/Android/Sdk}/platforms/android-35/android.jar}"
src=app/src/main
out=out
rm -rf out/classes out/gen out/dex
mkdir -p out/{classes,gen,dex}
"$bt/aapt2" compile --dir "$src/res" -o "$out/res.zip"
sed 's/<manifest /<manifest package="uk.smartdev.wave" /' "$src/AndroidManifest.xml" > "$out/AndroidManifest.xml"
"$bt/aapt2" link -o "$out/resources.apk" -I "$platform" --min-sdk-version 29 --target-sdk-version 35 \
  --version-code 14 --version-name 3.0.0 --manifest "$out/AndroidManifest.xml" \
  --java "$out/gen" -A "$src/assets" "$out/res.zip"
javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -bootclasspath "$platform:$bt/core-lambda-stubs.jar" -classpath "app/libs/*" \
  -d "$out/classes" $(find "$src/java" "$out/gen" -name '*.java')
if [[ "${1:-}" == "classes" ]]; then exit 0; fi
jar cf "$out/classes.jar" -C "$out/classes" .
"$bt/d8" --release --min-api 29 --lib "$platform" --output "$out/dex" "$out/classes.jar" app/libs/*.jar
cp "$out/resources.apk" "$out/base.apk"
(cd "$out/dex" && zip -q -0 ../base.apk classes*.dex)
"$bt/zipalign" -f 4 "$out/base.apk" "$out/aligned.apk"
key="${WAVE_KEY:-$HOME/.android/wave-test.p12}"
if [[ "${1:-}" == "unsigned" ]]; then
  "$bt/zipalign" -c 4 "$out/aligned.apk"
  exit 0
fi
if [[ -n "${WAVE_KEY:-}" && ( "$key" != /* || ! -f "$key" ) ]]; then
  echo 'Set WAVE_KEY to the absolute path of an existing keystore.' >&2
  exit 1
fi
if [[ ! -f "$key" ]]; then
  mkdir -p "$(dirname "$key")"
  (umask 077; keytool -genkeypair -keystore "$key" -storetype PKCS12 -alias wave -keyalg RSA -keysize 3072 \
    -storepass android -keypass android -validity 10000 -dname 'CN=SoYes Personal Build')
fi
export SOYES_STORE_PASS="${SOYES_STORE_PASS:-android}"
"$bt/apksigner" sign --ks "$key" --ks-pass env:SOYES_STORE_PASS --out "$out/SoYes.apk" "$out/aligned.apk"
unset SOYES_STORE_PASS
"$bt/apksigner" verify --verbose --print-certs "$out/SoYes.apk"
"$bt/zipalign" -c 4 "$out/SoYes.apk"
