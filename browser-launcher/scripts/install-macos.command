#!/bin/sh
set -eu
BASE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
DEST="$HOME/Applications/Starsector-Coop-Browser"
if [ -e "$DEST" ]; then
  printf '%s\n' '目标目录已存在，请先重命名备份。'
  exit 1
fi
mkdir -p "$DEST"
cp -R "$BASE/." "$DEST/"
chmod u+x "$DEST/start.sh"
cp "$DEST/start.sh" "$DEST/启动星际共航.command"
printf '%s\n' '已复制到 ~/Applications/Starsector-Coop-Browser。运行其中“启动星际共航.command”。需要 Java 17 或更高版本。'
