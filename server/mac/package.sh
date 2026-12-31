#!/bin/bash
# Builds Milo's brain for Apple silicon and Intel Macs, next to the installer. Works on any system with Go.
set -euo pipefail
cd "$(dirname "$0")/.."
GOOS=darwin GOARCH=arm64 CGO_ENABLED=0 go build -trimpath -ldflags=-s -o mac/milo-apple .
GOOS=darwin GOARCH=amd64 CGO_ENABLED=0 go build -trimpath -ldflags=-s -o mac/milo-intel .
echo "Ready. On the Mac: bash server/mac/install.sh"
