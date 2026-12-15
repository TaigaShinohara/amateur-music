#!/bin/bash
# AmateurMusic build helper for the author's VM (see ~/workspace/tools/ANDROID_BUILD_NOTES.md):
# local curl-backed mirror + IPv4 + in-process Gradle from the wrapper
# (Gradle 9.9.4). Serialized through the global build lock.
# Self-wraps: do NOT wrap again from outside.
# The first ./gradlew run downloads the Gradle distribution from
# services.gradle.org. Signing keys stay in .local/ and are not created here.
set -e
cd "$(dirname "$0")"
export AMATEUR_LOCAL_MIRROR=1
export JAVA_HOME=~/workspace/tools/jdk21
export ANDROID_HOME=~/workspace/tools/android-sdk
export GRADLE_USER_HOME=~/workspace/amateur-music/.local/gradle-home
export GRADLE_OPTS="-Xmx1024m -Dfile.encoding=UTF-8 -Djava.net.preferIPv4Stack=true"
export TMPDIR=~/workspace/amateur-music/.local/tmp
mkdir -p "$TMPDIR"
if ! curl -s -o /dev/null --max-time 3 http://127.0.0.1:18080/central/; then
  (cd ~/workspace/tools && nohup python3 mirror.py > /tmp/mirror.log 2>&1 &)
  sleep 1
fi
exec ~/workspace/tools/with-build-lock.sh \
  ./gradlew "$@" \
  -Dorg.gradle.daemon=false -Pkotlin.compiler.execution.strategy=in-process --max-workers=1
