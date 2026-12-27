#!/system/bin/sh
# OmniCam Hydrogen - XPAN 模式开关（模块侧，第 128 轮）
#
# 相机里的 XPAN 入口是两半拼起来的：
#   1) 模块 App 的 LSPosed 钩子把 com.oplus.feature.xpan.mode.support 答成 true、版本答成 3
#      （设置页「开启XPAN模式」，写 module_settings.xml 的 xpan_mode）；
#   2) native 的 camera_unit_config 里注册 xpan_mode（mode_type_list.rear_main/rear_wide）
#      并给出运行模式号（mode_operation_mode.xpan_mode=80AC）与 xpan_case；缺了会冻取景/快门崩。
#      POP 关时用 payload/xpan/camera_unit_config（stock + 这四项）；POP 开时用
#      payload/xpan_pop/camera_unit_config（POP 注册 + 这四项）。
# 第 2 半以前是手工 tools/xpan_mount.sh 挂的（重启即丢），从本轮起由本脚本按开关托管。
#
# 入口那一行存在相机私有的 mode_data.db（mode_info 表），而这个库只在「文件不存在/初始化」
# 时重建（dq.e.h()，见 HANDOFF XPAN 专项第 3 轮）——所以开关切换必须删库让相机重新生成：
#   开 = 24 项（含 xpan），关 = 23 项（不含）。只翻开关不会出现/消失入口。
#
# usage: xpan.sh on|off [--requested] | verify
set -u
MODDIR=$(cd "${0%/*}/.." && pwd)
CAM=/data/user/0/com.oplus.camera
TARGET=/odm/etc/camera/config/camera_unit_config
# 最小 XPAN 变体（POP 关）与 POP+XPAN 变体（POP 开）由 config.sh 统一选择。
PAYLOAD=$MODDIR/payload/xpan/camera_unit_config
BASE=$MODDIR/payload/stock/camera_unit_config
LOG=$MODDIR/config/xpan.log
REQUEST=$MODDIR/config/xpan
APPLIED=$MODDIR/config/xpan_applied

say() { echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOG" 2>/dev/null; }
md5_of() { md5sum "$1" 2>/dev/null | cut -d' ' -f1; }

requested() {
  if [ -f "$REQUEST" ]; then echo on; else echo off; fi
}

stop_camera() {
  am force-stop com.oplus.camera >/dev/null 2>&1 || return 1
  # 模式库要等进程真的退出后再删，否则相机可能拿着旧 inode 继续用。
  sleep 1
}

reset_mode_db() {
  rm -f "$CAM"/databases/mode_data.db* 2>/dev/null || return 1
  say "mode_data.db reset"
}

verify_config() {
  expected=$BASE
  [ "$1" = on ] && expected=$PAYLOAD
  # config.sh is the single last writer for unit/feature; ask it what the current switches
  # should mount so POP / XPAN / stock combinations are verified against the right file.
  if [ -x "$MODDIR/bin/config.sh" ]; then
    e=$(sh "$MODDIR/bin/config.sh" unit-source 2>/dev/null)
    [ -n "$e" ] && expected=$e
  fi
  expected_md5=$(md5_of "$expected")
  mounted_md5=$(md5_of "$TARGET")
  if [ -z "$expected_md5" ] || [ "$expected_md5" != "$mounted_md5" ]; then
    say "xpan $1: MISMATCH expected=$expected_md5 target=$mounted_md5"
    return 1
  fi
  say "xpan $1: unit config verified md5=$mounted_md5"
}

case "${1:-}" in
  verify)
    # 开机只保留仍与挂载一致的回执。未完成的切换还要交给守护进程重建模式库。
    state=$(requested)
    if [ "$(cat "$APPLIED" 2>/dev/null)" = "$state" ] && verify_config "$state"; then
      exit 0
    fi
    rm -f "$APPLIED"
    exit 1
    ;;
  on|off)
    state=$1
    if [ "${2:-}" = --requested ] && [ "$(requested)" != "$state" ]; then
      exit 1
    fi
    : > "$LOG" 2>/dev/null
    say "xpan $state: start"
    rm -f "$APPLIED" || exit 1
    if [ "$state" = on ] && [ ! -f "$PAYLOAD" ]; then
      if [ -f "$MODDIR/payload/xpan_pop/camera_unit_config" ]; then
        PAYLOAD=$MODDIR/payload/xpan_pop/camera_unit_config
      else
        say "xpan on: minimal variant payload missing: $PAYLOAD"
        exit 1
      fi
    fi
    stop_camera || { say "xpan $state: could not stop camera"; exit 1; }

    # 设置页是请求的所有者。守护进程处理已写入的请求，避免覆盖刚切换的开关。
    if [ "${2:-}" != --requested ]; then
      if [ "$state" = on ]; then touch "$REQUEST" || exit 1; else rm -f "$REQUEST" || exit 1; fi
    fi
    [ "$(requested)" = "$state" ] || exit 1
    if [ "$state" = on ]; then
      chmod 644 "$PAYLOAD" 2>/dev/null
      chcon u:object_r:vendor_configs_file:s0 "$PAYLOAD" 2>/dev/null
    fi
    # 唯一最后写者：XPAN 开/关都交给 config.sh 按 POP/XPAN 开关选 unit/feature。
    [ -x "$MODDIR/bin/config.sh" ] || { say "xpan $state: config.sh missing"; exit 1; }
    sh "$MODDIR/bin/config.sh" apply || { say "xpan $state: mount script failed"; exit 1; }
    verify_config "$state" || exit 1
    [ "$(requested)" = "$state" ] || exit 1
    reset_mode_db || { say "xpan $state: mode_data.db reset failed"; exit 1; }
    [ "$(requested)" = "$state" ] || exit 1
    echo "$state" > "$APPLIED" || exit 1
    say "xpan $state: done (open the camera to rebuild the mode list)"
    ;;
  *)
    echo "usage: $0 on|off [--requested] | verify"
    exit 2
    ;;
esac
