#!/bin/sh
set -eu
SOURCE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
DEST="${XDG_DATA_HOME:-$HOME/.local/share}/starsector-coop-browser"
if [ -e "$DEST" ]; then
  printf '%s\n' '安装目录已存在。请先将其重命名备份后再更新。'
  exit 1
fi
mkdir -p "$DEST"
cp -R "$SOURCE/." "$DEST/"
chmod u+x "$DEST/start.sh"
mkdir -p "${XDG_DATA_HOME:-$HOME/.local/share}/applications"
DESKTOP="${XDG_DATA_HOME:-$HOME/.local/share}/applications/starsector-coop-browser.desktop"
# Desktop Exec quoting is not shell quoting. Escape backslash, quote, backtick and dollar.
ESCAPED=$(printf '%s' "$DEST/start.sh" | sed 's/[\\"`$]/\\&/g')
cat > "$DESKTOP" <<EOF
[Desktop Entry]
Type=Application
Name=星际共航浏览器启动器
Exec="$ESCAPED"
Terminal=true
Categories=Game;
EOF
printf '%s\n' '已安装到当前用户目录。应用菜单打开“星际共航浏览器启动器”，按终端提示访问浏览器。'
