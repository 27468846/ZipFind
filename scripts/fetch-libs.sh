#!/bin/bash
# 下载构建所需的第三方 jar 到 libs/（仓库里不存二进制）
set -e
cd "$(dirname "$0")/.."

M=https://repo1.maven.org/maven2
JARS=(
  "$M/org/apache/commons/commons-compress/1.26.2/commons-compress-1.26.2.jar"
  "$M/org/tukaani/xz/1.9/xz-1.9.jar"
  "$M/com/github/junrar/junrar/7.5.5/junrar-7.5.5.jar"
  "$M/org/slf4j/slf4j-api/1.7.36/slf4j-api-1.7.36.jar"
  "$M/commons-io/commons-io/2.16.1/commons-io-2.16.1.jar"
)

for dir in ZipFindLite; do
  mkdir -p "$dir/libs"
  for u in "${JARS[@]}"; do
    f="$dir/libs/$(basename "$u")"
    if [ ! -s "$f" ]; then
      echo "-> $f"
      curl -fsSL "$u" -o "$f"
    fi
  done
done
echo "libs ready"
