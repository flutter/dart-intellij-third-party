#!/bin/bash
# Copyright 2024 The Chromium Authors. All rights reserved.
# Use of this source code is governed by a BSD-style license that can be
# found in the LICENSE file.

# Fail on any error.
set -e

# Provision the pinned Dart SDK if not present
if [ ! -d "../dart-sdk" ]; then
  OS_NAME=$(uname -s | tr '[:upper:]' '[:lower:]')
  ARCH_NAME=$(uname -m)
  
  if [ "$ARCH_NAME" = "aarch64" ] || [ "$ARCH_NAME" = "arm64" ]; then
    ARCH="arm64"
  else
    ARCH="x64"
  fi

  # Pinned Dart SDK version. This constant is automatically checked and updated weekly
  # by the .github/workflows/update_dart.yaml GitHub Actions workflow.
  DART_VERSION="3.14.1"
  
  echo "Provisioning Dart SDK version ${DART_VERSION} for ${OS_NAME}-${ARCH}..."
  
  if [ "$OS_NAME" = "darwin" ]; then
    OS="macos"
  elif [ "$OS_NAME" = "linux" ]; then
    OS="linux"
  elif [[ "$OS_NAME" == mingw* ]] || [[ "$OS_NAME" == cygwin* ]] || [[ "$OS_NAME" == msys* ]]; then
    OS="windows"
  else
    echo "Unsupported OS: $OS_NAME"
    exit 1
  fi
  
  ARCHIVE="dartsdk-${OS}-${ARCH}-release.zip"
  URL="https://storage.googleapis.com/dart-archive/channels/stable/release/${DART_VERSION}/sdk/${ARCHIVE}"

  curl -fLO "$URL"
  if command -v unzip > /dev/null 2>&1; then
    unzip -q "$ARCHIVE" -d ../
  elif [ "$OS" = "windows" ]; then
    # Git Bash has no unzip on newer GitHub Windows runner images. Windows' own tar (bsdtar) reads zip archives; the
    # tar on Git Bash's PATH (GNU tar) doesn't, so name Windows' one by its full path. (Git Bash may see the variable
    # under either spelling.)
    "$(cygpath -u "${SystemRoot:-${SYSTEMROOT:-C:\\Windows}}")/System32/tar.exe" -xf "$ARCHIVE" -C ../
  else
    echo "unzip is needed to extract the Dart SDK, and wasn't found."
    exit 1
  fi
  rm "$ARCHIVE"
else
  echo "../dart-sdk already exists, skipping download."
fi
