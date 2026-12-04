#!/bin/zsh
# Builds and pushes the shell-run speaker helper (see ShellSpeak.java).
#
# The helper runs as the `shell` user through `app_process`, because connecting
# the HFP profile of the watch needs BLUETOOTH_PRIVILEGED, which only shell has.
set -euo pipefail

cd "$(dirname "$0")"

SDK="$HOME/Library/Android/sdk"
BT="$SDK/build-tools/36.1.0"
AJ="$SDK/platforms/android-36/android.jar"
SERIAL="${PHONE_SERIAL:-56241FDCH00DDD}"

rm -rf build && mkdir -p build/classes build/dex
javac -source 8 -target 8 -nowarn -classpath "$AJ" -d build/classes ShellSpeak.java
"$BT/d8" --lib "$AJ" --min-api 26 --output build/dex build/classes/*.class

adb -s "$SERIAL" shell mkdir -p /data/local/tmp/wristai
adb -s "$SERIAL" push build/dex/classes.dex /data/local/tmp/wristai/shellspeak.dex
adb -s "$SERIAL" shell chmod 644 /data/local/tmp/wristai/shellspeak.dex

if [[ "${1:-}" == "--run" ]]; then
    shift
    adb -s "$SERIAL" shell \
        "CLASSPATH=/data/local/tmp/wristai/shellspeak.dex app_process /system/bin ShellSpeak $*"
fi
