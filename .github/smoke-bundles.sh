#!/usr/bin/env bash
set -euo pipefail

for jar in "$1"/*.jar; do
  echo "Testing $jar on $2"
  java --enable-native-access=ALL-UNNAMED -cp "$jar" .github/BundleSmoke.java "$2"
done
