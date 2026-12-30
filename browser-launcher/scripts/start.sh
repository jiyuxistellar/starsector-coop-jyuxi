#!/bin/sh
set -eu
COOP_BROWSER_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
COOP_MOD_DIR=$(CDPATH= cd -- "$COOP_BROWSER_DIR/.." && pwd)
case "$(uname -s)" in
  Linux) COOP_PLATFORM=linux ;;
  Darwin) COOP_PLATFORM=macos ;;
  *) printf '%s\n' '请在 Windows 使用 Windows模块启动.cmd。'; exit 1 ;;
esac

COOP_DATA_DIR=
COOP_GAME_PREFS_DIR=
if [ "$COOP_PLATFORM" = linux ] && [ "$#" -gt 0 ]; then
  case "$1" in
    --help)
      [ "$#" -eq 1 ] || { echo '帮助选项不能与其他参数同用' >&2; exit 2; }
      echo '用法：sh Linux_Start.sh 或 sh Linux模块启动.sh [--data-dir "/workspace/coop-browser-data-<席位>" [--game-prefs-dir "<本席已核定的绝对偏好根>"]]'
      exit 0 ;;
    --data-dir)
      if [ "$#" -eq 4 ] && [ "$3" = --game-prefs-dir ] && [ -n "$4" ]; then
        COOP_GAME_PREFS_DIR=$4
      elif [ "$#" -ne 2 ]; then
        echo '仅接受 --data-dir <目录> [--game-prefs-dir <本席专用目录>]' >&2
        exit 2
      fi
      [ -n "$2" ] || { echo '--data-dir 只允许一次且需要一个非空目录' >&2; exit 2; }
      [ -z "${COOP_BROWSER_STATE+x}" ] || { echo '--data-dir 与 COOP_BROWSER_STATE 冲突' >&2; exit 2; }
      case "$2" in
        /workspace/coop-browser-data-*/*) echo '不允许嵌套路径' >&2; exit 2 ;;
        /workspace/coop-browser-data-?*) COOP_DATA_DIR=$2 ;;
        *) echo '需要专用绝对路径 /workspace/coop-browser-data-<席位>' >&2; exit 2 ;;
      esac ;;
    *) echo '未知选项，请使用 --help' >&2; exit 2 ;;
  esac
fi

is_mac_game() {
  [ -d "$1/Contents/Resources/Java" ] && [ -f "$1/Contents/MacOS/starsector_mac.sh" ]
}

# Prefer the game containing the launcher. The macOS fallback below also checks
# for a single adjacent game bundle. Only the selected game's Java may start the bridge.
COOP_GAME_ROOT=
COOP_CANDIDATE="$COOP_BROWSER_DIR"
COOP_DEPTH=0
while [ "$COOP_DEPTH" -lt 10 ]; do
  if [ "$COOP_PLATFORM" = linux ]; then
    if [ -f "$COOP_CANDIDATE/starsector.sh" ] && [ -f "$COOP_CANDIDATE/starfarer.api.jar" ]; then
      COOP_GAME_ROOT="$COOP_CANDIDATE"
      break
    fi
  elif is_mac_game "$COOP_CANDIDATE"; then
    COOP_GAME_ROOT="$COOP_CANDIDATE"
    break
  fi
  COOP_PARENT=$(dirname -- "$COOP_CANDIDATE")
  if [ "$COOP_PARENT" = "$COOP_CANDIDATE" ]; then break; fi
  COOP_CANDIDATE="$COOP_PARENT"
  COOP_DEPTH=$((COOP_DEPTH + 1))
done

# External mods folders may sit beside a renamed application. Prefer a containing
# game above; otherwise require a single real game bundle at the nearest level.
if [ "$COOP_PLATFORM" = macos ] && [ -z "$COOP_GAME_ROOT" ]; then
  COOP_CANDIDATE="$COOP_BROWSER_DIR"
  COOP_DEPTH=0
  while [ "$COOP_DEPTH" -lt 10 ]; do
    for COOP_APP in "$COOP_CANDIDATE"/*.app; do
      if ! is_mac_game "$COOP_APP"; then continue; fi
      COOP_REAL_APP=$(CDPATH= cd -P -- "$COOP_APP" && pwd -P)
      if [ -n "$COOP_GAME_ROOT" ] && [ "$COOP_REAL_APP" != "$COOP_GAME_ROOT" ]; then
        printf '%s\n' '此目录有多套游戏，请从目标应用包的 mods/coop/macOS_Start.command 启动。' >&2
        exit 1
      fi
      COOP_GAME_ROOT="$COOP_REAL_APP"
    done
    if [ -n "$COOP_GAME_ROOT" ]; then break; fi
    COOP_PARENT=$(dirname -- "$COOP_CANDIDATE")
    if [ "$COOP_PARENT" = "$COOP_CANDIDATE" ]; then break; fi
    COOP_CANDIDATE="$COOP_PARENT"
    COOP_DEPTH=$((COOP_DEPTH + 1))
  done
fi
COOP_JAVA=
if [ -n "$COOP_GAME_ROOT" ]; then
  if [ "$COOP_PLATFORM" = linux ]; then COOP_JAVA="$COOP_GAME_ROOT/jre_linux/bin/java"
  else COOP_JAVA="$COOP_GAME_ROOT/Contents/Home/bin/java"; fi
fi

if [ -z "$COOP_JAVA" ] || [ ! -f "$COOP_JAVA" ]; then
  [ -z "$COOP_DATA_DIR" ] || { echo '--data-dir 无法校验，缺少随附运行时' >&2; exit 1; }
  COOP_PREVIEW="$COOP_BROWSER_DIR/web/index.html"
  printf '%s\n' '未找到游戏自带 Java，当前仅为离线界面预览。' '本地桥接服务未启动；安装、连接和游戏启动不可用。' "预览页面：$COOP_PREVIEW"
  if [ ! -f "$COOP_PREVIEW" ]; then
    printf '%s\n' '预览文件缺失，请重新完整解压模组。' >&2
    exit 1
  fi
  if [ "${COOP_BROWSER_NO_OPEN:-0}" != 1 ]; then
    if [ "$COOP_PLATFORM" = macos ] && command -v open >/dev/null 2>&1; then
      open "$COOP_PREVIEW" >/dev/null 2>&1 &
    elif [ "$COOP_PLATFORM" = linux ] && command -v xdg-open >/dev/null 2>&1; then
      xdg-open "$COOP_PREVIEW" >/dev/null 2>&1 &
    else
      printf '%s\n' '未找到浏览器打开工具，请手动打开上面的预览页面。'
    fi
  fi
  exit 0
fi
if [ ! -x "$COOP_JAVA" ]; then
  printf '%s\n' '游戏自带 Java 没有执行权限，请修复游戏安装后重试。启动器不会修改游戏文件权限。' >&2
  exit 1
fi
if ! COOP_JAVA_VERSION=$("$COOP_JAVA" -version 2>&1); then
  if [ "$COOP_PLATFORM" = macos ] && [ "$(uname -m)" = arm64 ]; then
    printf '%s\n' '此 RC8 Mac 包使用 Intel Java 17。请确认 Rosetta 可用，并检查游戏内 Java 是否完整。' >&2
  else
    printf '%s\n' '游戏自带 Java 无法运行，请检查游戏运行时是否完整、执行权限及 CPU 架构。' >&2
  fi
  exit 1
fi
COOP_JAVA_MAJOR=$(printf '%s\n' "$COOP_JAVA_VERSION" | sed -n 's/.*version "\([0-9][0-9]*\)[^"]*".*/\1/p' | head -n 1)
case "$COOP_JAVA_MAJOR" in
  [0-9]|[0-9][0-9]|[0-9][0-9][0-9]) ;;
  *) printf '%s\n' '无法验证游戏自带 Java 版本；游玩需要恢复游戏自带的 x86-64 Java 17。' >&2; exit 1 ;;
esac
if [ "$COOP_JAVA_MAJOR" -lt 17 ]; then
  printf '%s\n' "游戏自带 Java 版本过旧（$COOP_JAVA_MAJOR），游玩需要恢复游戏自带的 x86-64 Java 17。" >&2
  exit 1
fi
if [ -n "$COOP_DATA_DIR" ]; then
  cd -- "$COOP_BROWSER_DIR"
  set -- "$COOP_DATA_DIR"
  if [ -n "$COOP_GAME_PREFS_DIR" ]; then set -- "$@" --game-prefs-dir "$COOP_GAME_PREFS_DIR"; fi
  COOP_LOG=$("$COOP_JAVA" -Dfile.encoding=UTF-8 "-Dcoop.browser.home=$COOP_BROWSER_DIR" \
    -cp 'bridge.jar:lib/*' coop.launcher.BrowserDataDirectory "$@") || exit 1
  if [ "${COOP_BROWSER_FOREGROUND:-0}" != 1 ]; then
    case "${COOP_LOG##*/}" in
      browser-*.log) ;;
      *) echo '启动日志路径校验失败' >&2; exit 1 ;;
    esac
    [ "$COOP_LOG" = "$COOP_DATA_DIR/logs/${COOP_LOG##*/}" ] && [ -f "$COOP_LOG" ] && [ ! -L "$COOP_LOG" ] || { echo '启动日志不是普通文件' >&2; exit 1; }
  fi
else
  COOP_STATE="${COOP_BROWSER_STATE:-$HOME/.starsector-coop-browser}"
  case "$COOP_STATE" in
    /*) ;;
    *) COOP_STATE="$(pwd)/$COOP_STATE" ;;
  esac
  COOP_LOG_DIR="$COOP_STATE/logs"
  mkdir -p "$COOP_LOG_DIR"
  COOP_LOG="$COOP_LOG_DIR/browser-$(date +%Y%m%d-%H%M%S)-$$.log"
fi
cd -- "$COOP_BROWSER_DIR"
set -- -Dfile.encoding=UTF-8 "-Dcoop.browser.home=$COOP_BROWSER_DIR" -cp 'bridge.jar:lib/*:payload/jars/*' coop.launcher.BrowserBridge
if [ -n "$COOP_DATA_DIR" ]; then set -- "$@" --data-dir "$COOP_DATA_DIR"; fi
if [ -n "$COOP_GAME_PREFS_DIR" ]; then set -- "$@" --game-prefs-dir "$COOP_GAME_PREFS_DIR"; fi
if [ -n "${COOP_BROWSER_STATE:-}" ]; then set -- "-Dcoop.browser.state=$COOP_STATE" "$@"; fi
if [ "${COOP_BROWSER_NO_OPEN:-0}" = 1 ]; then set -- -Dcoop.browser.open=false "$@"; fi
if [ "${COOP_BROWSER_FOREGROUND:-0}" = 1 ]; then exec "$COOP_JAVA" "$@"; fi
nohup "$COOP_JAVA" "$@" >"$COOP_LOG" 2>&1 </dev/null &
COOP_BRIDGE_PID=$!
# Surface immediate JVM/runtime failures without tying service lifetime to Terminal.
sleep 1
if ! kill -0 "$COOP_BRIDGE_PID" 2>/dev/null; then
  if wait "$COOP_BRIDGE_PID"; then exit 0; fi
  printf '%s\n' "本地服务启动失败，请查看日志：$COOP_LOG" >&2
  exit 1
fi
printf '%s\n' '已启动星际共航，正在自动打开浏览器。' "启动日志：$COOP_LOG"
