#!/bin/sh
# Run the Vulkan layer without Minecraft.
#
#   ./gradlew headlessDist          # build build/headless
#   build/headless/headless-run.sh  # run it here
#
# Or copy build/headless to another machine and run it there. That is the point:
# it reaches Vulkan Validation Layers, which cannot run on macOS because
# MoltenVK is loaded as an ICD with no loader to host them.
#
# Exit status is 0 only when a device was found, the compute self-test matched
# the CPU reference, and validation reported nothing.

set -eu

here=$(cd "$(dirname "$0")" && pwd)
output=${1:-"$here/results"}

# Java 21. Set JAVA_HOME to choose one when the default on PATH is older; the
# classes are compiled for 21 and an older runtime rejects them outright.
if [ -n "${JAVA_HOME:-}" ]; then
    java="$JAVA_HOME/bin/java"
else
    java=$(command -v java || true)
fi

if [ -z "$java" ] || [ ! -x "$java" ]; then
    echo "No java found. Install a JDK 21 or set JAVA_HOME." >&2
    exit 1
fi

echo "java:   $java"
"$java" -version 2>&1 | head -1
echo "output: $output"
echo

exec "$java" \
  -Dorg.slf4j.simpleLogger.showThreadName=false \
  -Dorg.slf4j.simpleLogger.logFile=System.out \
  -cp "$here/lib/*" \
  com.novacraftshader.headless.HeadlessMain \
  "$output"
