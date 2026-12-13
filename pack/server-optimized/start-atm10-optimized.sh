#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
NEOFORGE_VERSION="21.1.268"
JAVA_BIN="${ATM10_JAVA:-java}"

if [ ! -f "libraries/net/neoforged/neoforge/${NEOFORGE_VERSION}/unix_args.txt" ]; then
    echo "[INFO] Installing NeoForge ${NEOFORGE_VERSION} server runtime..."
    "${JAVA_BIN}" -jar "neoforge-${NEOFORGE_VERSION}-installer.jar" --installServer
fi

[ -f eula.txt ] || echo "eula=true" > eula.txt

echo "[INFO] Starting Optimized ATM10 v8.7 Path-Traced + Bots Server..."
exec "${JAVA_BIN}" @user_jvm_args.txt "@libraries/net/neoforged/neoforge/${NEOFORGE_VERSION}/unix_args.txt" --nogui "$@"
