#!/system/bin/sh
# OmniCam Hydrogen - GT8 Pro Master Mode controller (KSU side).
# config.sh owns camera configuration. This script only reads the selected tables
# and writes Master state and optional private LMT files under /data. It never
# changes mode registrations, other switches, the mode database or shared LUTs.
M1_COHORT=2
#
# usage:
#   master_m1.sh enable [--lmt on|off] [--locked]
#   master_m1.sh disable [--locked]
#   master_m1.sh lmt on|off [--locked]
#   master_m1.sh rollback [--locked]
#   master_m1.sh reconcile [--locked]
#   master_m1.sh status
set -u

MODDIR=${OMNICAM_MODDIR:-}
[ -n "$MODDIR" ] || MODDIR=$(cd "${0%/*}/.." 2>/dev/null && pwd)
[ -d "${MODDIR:-}/bin" ] || MODDIR=/data/adb/modules/lafa_look

cur_ns=$(readlink /proc/self/ns/mnt 2>/dev/null || echo self)
init_ns=$(readlink /proc/1/ns/mnt 2>/dev/null || echo self)
if [ "${OMNICAM_M1_NS_OK:-0}" != 1 ] && [ "$cur_ns" != "$init_ns" ] && [ -z "${OMNICAM_TEST_ROOT:-}" ]; then
  OMNICAM_M1_NS_OK=1
  export OMNICAM_M1_NS_OK
  exec nsenter -t 1 -m -- /system/bin/sh "$0" "$@"
fi

ROOT_PREFIX=${OMNICAM_TEST_ROOT:-}
CAM=${OMNICAM_CAMERA_DATA:-${ROOT_PREFIX}/data/user/0/com.oplus.camera}
JIEGE=$CAM/files/jiege
POP_DIR=${OMNICAM_POP_DIR:-${ROOT_PREFIX}/data/adb/pop}
POP_ENABLE=${OMNICAM_POP_ENABLE:-$POP_DIR/enable}
ODM_CFG=${OMNICAM_ODM_CONFIG_DIR:-${ROOT_PREFIX}/odm/etc/camera/config}
ODM_LMT=${OMNICAM_ODM_LMT_DIR:-${ROOT_PREFIX}/odm/etc/camera/basictone/lmt}

UNIT_T=$ODM_CFG/camera_unit_config
FEAT_T=$ODM_CFG/camera_unit_feature_config.protobuf
LMT_SRC=$MODDIR/payload/master/master64_luma.lmt
LMT_DIR=$JIEGE/gt8_master_lmt

FLAG=$MODDIR/config/master_m1
LMT_FLAG=$MODDIR/config/master_m1_lmt
GEN_FILE=$MODDIR/config/master_m1_gen
APPLIED=$MODDIR/config/master_m1_applied
LOG=$MODDIR/config/master_m1.log

STATE_MIRROR=$JIEGE/gt8_master_m1_state
ROLLBACK_MARKER=$JIEGE/gt8_master_m1_off

STOCK_UNIT_SHA=3280dc065b5d77bcbfcbd3531db1a5049df8e7428c38b4f43e06e5f6b3fca18c
XPAN_UNIT_SHA=c4c0ceb280a71d729dae17e07f470b4951e53b890f64e8fd162c28336ada58d5
POP_UNIT_SHA=bfe986e2a929a50e864dfc64294ae4dd5c7e74b65f6d8a74b2ef1001b02b7fd9
XPAN_POP_UNIT_SHA=ac683b62e093da7ef1b4e456fbf516e7aeee790a148045dee339f246b16949c3
STOCK_FEAT_SHA=8c6240f6f150dd4295b353f0f42b6698cf246739945bc3fa0d05925be3f18ee8
POP_FEAT_SHA=31eecaca7efbfdbd8499b0755b8704602c6e0693bd9aae5815881054dff8e0a5
HP_FEAT_SHA=b47702158cf8b96ed44fbba7ebd4e1618b1972d280dc05b15c10c4a4526e594c
LMT_SHA=88fc386efcbcffd7fdddbda6723e31cb03a9183e93699bfad51638ba2089605b

log() {
  mkdir -p "$MODDIR/config" 2>/dev/null
  echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOG" 2>/dev/null
}

sha_of() {
  local sum
  if [ -f "$1" ] && sum=$(sha256sum "$1" 2>/dev/null); then
    printf '%s' "${sum%% *}"
  else
    printf 'missing'
  fi
}

first_line() {
  local v=
  if [ -r "$1" ]; then
    IFS= read -r v < "$1" || true
    printf '%s' "${v:-}"
  fi
}

acquire_lock_if_needed() {
  [ "$1" = 1 ] && return 0
  [ -f "$MODDIR/bin/lifecycle.sh" ] || { echo "lifecycle.sh missing" >&2; exit 1; }
  . "$MODDIR/bin/lifecycle.sh"
  lock_module || { echo "module lock timeout" >&2; exit 1; }
  trap unlock_module EXIT
}

check_module_healthy() {
  if [ ! -f "$MODDIR/module.prop" ] || [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ]; then
    echo "module disabled or removing" >&2
    return 1
  fi
  if [ -f "$MODDIR/config/daemon_stop" ]; then
    echo "module stopped (daemon_stop)" >&2
    return 1
  fi
  return 0
}

flag() { [ -f "$1" ] && printf on || printf off; }

check_requests() {
  local mode want
  for mode in pop xpan hp; do
    case "$mode" in pop) want=$pop ;; xpan) want=$xpan ;; hp) want=$hp ;; esac
    if [ "$(flag "$MODDIR/config/$mode")" != "$want" ] ||
       [ "$(first_line "$MODDIR/config/${mode}_applied")" != "$want" ]; then
      echo "conflict: pending $mode receipt" >&2
      return 1
    fi
  done
  if [ "$(flag "$POP_ENABLE")" != "$pop" ] ||
     [ "$(first_line "$MODDIR/config/config_applied")" != "$config" ]; then
    echo "conflict: pending POP marker or configuration" >&2
    return 1
  fi
}

check_config() {
  local unit_sha feat_sha src_unit src_feat
  pop=$(flag "$MODDIR/config/pop")
  xpan=$(flag "$MODDIR/config/xpan")
  hp=$(flag "$MODDIR/config/hp")
  case "$pop:$xpan:$hp" in
    on:on:*) config=pop-xpan; unit_sha=$XPAN_POP_UNIT_SHA ;;
    on:off:*) config=pop; unit_sha=$POP_UNIT_SHA ;;
    off:on:*) config=xpan; unit_sha=$XPAN_UNIT_SHA ;;
    off:off:on) config=hp; unit_sha=$STOCK_UNIT_SHA ;;
    off:off:off) config=stock; unit_sha=$STOCK_UNIT_SHA ;;
    *) return 1 ;;
  esac
  check_requests || return 1

  # Ask the selector for its live sources. POP files persist across upgrades
  # and can differ from pop_seed. A correct target hash alone is insufficient.
  src_unit=$(OMNICAM_POP_DIR="$POP_DIR" sh "$MODDIR/bin/config.sh" unit-source) || return 1
  src_feat=$(OMNICAM_POP_DIR="$POP_DIR" sh "$MODDIR/bin/config.sh" feature-source) || return 1
  u_sha=$(sha_of "$UNIT_T")
  f_sha=$(sha_of "$FEAT_T")
  if [ "$u_sha" != "$unit_sha" ] || ! cmp -s "$src_unit" "$UNIT_T"; then
    echo "conflict: camera_unit_config mismatch ($config)" >&2
    return 1
  fi
  # Both approved POP variants contain retro_camera. Only the HP variant
  # includes the live_photo feature inside high_pixel_mode/common.
  if [ "$hp" = on ]; then
    feat_sha=$HP_FEAT_SHA
  elif [ "$pop" = on ]; then
    feat_sha=$POP_FEAT_SHA
    [ "$f_sha" != "$HP_FEAT_SHA" ] || feat_sha=$HP_FEAT_SHA
  else
    feat_sha=$STOCK_FEAT_SHA
  fi
  if [ "$f_sha" != "$feat_sha" ] || ! cmp -s "$src_feat" "$FEAT_T"; then
    echo "conflict: camera_unit_feature_config mismatch ($config/$hp)" >&2
    return 1
  fi
}

cur_gen() {
  local cur
  cur=$(first_line "$GEN_FILE")
  case "$cur" in ''|*[!0-9]*|0*) cur=0 ;; esac
  printf '%s' "$cur"
}

next_gen() {
  local next
  next=$(( $(cur_gen) + 1 ))
  [ "$next" -gt 0 ] && printf '%s\n' "$next" > "$GEN_FILE" || return 1
  printf '%s' "$next"
}

prepare_dir() {
  local uid gid
  [ ! -L "$CAM" ] && [ ! -L "$CAM/files" ] && [ ! -L "$JIEGE" ] || return 1
  [ ! -d "$JIEGE" ] || return 0
  if [ -n "$ROOT_PREFIX" ]; then
    mkdir -p "$JIEGE"
    return $?
  fi
  # Avoid creating the camera app's files/ as root before user unlock.
  # Preserve permissions and labels of any existing app-owned directory.
  [ -d "$CAM/files" ] || return 1
  uid=$(stat -c %u "$CAM") && gid=$(stat -c %g "$CAM") || return 1
  mkdir "$JIEGE" && chown "$uid:$gid" "$JIEGE" &&
    chmod 0700 "$JIEGE" && restorecon "$JIEGE"
}

# Only the Master's CombineLutHelper receives this directory. In particular,
# never mount a replacement over any of the six shared /odm LMT slots.
private_lmt_ready() {
  local n
  [ -d "$LMT_DIR" ] && [ ! -L "$LMT_DIR" ] &&
    [ -r "$LMT_DIR/BaseLut" ] && [ -s "$LMT_DIR/Photo/Sensor0/LMTLut0" ] || return 1
  for n in 0 1 2 3 4 5; do
    [ ! -L "$LMT_DIR/LMTLut$n" ] && cmp -s "$LMT_SRC" "$LMT_DIR/LMTLut$n" || return 1
  done
}

stage_lmt() (
  [ "$(sha_of "$LMT_SRC")" = "$LMT_SHA" ] &&
    [ -r "$ODM_LMT/BaseLut" ] && [ -s "$ODM_LMT/Photo/Sensor0/LMTLut0" ] || exit 1
  private_lmt_ready && exit 0
  stage=$(mktemp -d "$JIEGE/.gt8_master_lmt.XXXXXX") || exit 1
  trap 'rm -rf "$stage"' EXIT
  chmod 0755 "$stage" || exit 1
  [ -n "$ROOT_PREFIX" ] || restorecon "$stage" || exit 1
  cp "$LMT_SRC" "$stage/LMTLut0" || exit 1
  for n in 0 1 2 3 4 5; do
    dst=$stage/LMTLut$n
    if [ "$n" != 0 ]; then
      ln "$stage/LMTLut0" "$dst" 2>/dev/null || cp "$LMT_SRC" "$dst" || exit 1
    fi
    chmod 0644 "$dst" && cmp -s "$LMT_SRC" "$dst" || exit 1
    [ -n "$ROOT_PREFIX" ] || restorecon "$dst" || exit 1
  done
  # Keep the remaining tables, including Photo/Sensor*, read-only at their
  # existing paths. No chmod, relabel or writes through these links.
  for src in "$ODM_LMT"/*; do
    [ -e "$src" ] || continue
    name=${src##*/}
    case "$name" in LMTLut[0-5]) continue ;; esac
    ln -s "$src" "$stage/$name" || exit 1
  done
  [ -r "$stage/BaseLut" ] && [ -s "$stage/Photo/Sensor0/LMTLut0" ] || exit 1
  rm -rf "$LMT_DIR" && mv -T "$stage" "$LMT_DIR" || exit 1
  trap - EXIT
)

lmt_mounted_count() {
  c=0
  n=0
  while [ $n -lt 6 ]; do
    T=$ODM_LMT/LMTLut$n
    if [ -f "$LMT_SRC" ] && [ -f "$T" ] && cmp -s "$LMT_SRC" "$T" 2>/dev/null; then
      c=$((c + 1))
    fi
    n=$((n + 1))
  done
  printf '%s' "$c"
}

# Publish complete files in one rename. The caller must never acknowledge
# success to the settings app if the camera cannot receive this generation.
publish_file() (
  tmp=$(mktemp "$JIEGE/.gt8_master_state.XXXXXX") || exit 1
  trap 'rm -f "$tmp"' EXIT
  cat > "$tmp" && chmod 0644 "$tmp" || exit 1
  [ -n "$ROOT_PREFIX" ] || restorecon "$tmp" || exit 1
  mv -T "$tmp" "$1" || exit 1
  trap - EXIT
)

write_mirror() {
  local en=$1 gen=$2 lmt_state=$3 reason=$4 applied=on
  if [ "$en" = 0 ]; then
    applied=off
    printf '%s\n' "$reason" | publish_file "$ROLLBACK_MARKER" || return 1
    pop=$(flag "$MODDIR/config/pop")
    xpan=$(flag "$MODDIR/config/xpan")
    hp=$(flag "$MODDIR/config/hp")
    config=$(first_line "$MODDIR/config/config_applied")
    u_sha=$(sha_of "$UNIT_T")
    f_sha=$(sha_of "$FEAT_T")
  fi
  publish_file "$STATE_MIRROR" <<EOF || return 1
schema=$M1_COHORT
enabled=$en
gen=$gen
lmt=$lmt_state
unit=$u_sha
feat=$f_sha
pop=$pop
xpan=$xpan
hp=$hp
config=${config:-unknown}
reason=$reason
EOF
  printf '%s|%s|%s|%s\n' "$applied" "$gen" "$lmt_state" "$reason" > "$APPLIED" || return 1
  [ "$en" = 0 ] || rm -f "$ROLLBACK_MARKER"
}

# A switch can be in flight at boot or when the user opens settings. Keep
# the user's request and generation. Resume only after a full verification.
pending() {
  local gen
  if [ -f "$FLAG" ]; then
    gen=$(cur_gen)
    if [ ! -f "$ROLLBACK_MARKER" ] || [ "$(first_line "$APPLIED")" != "off|$gen|off|$1" ]; then
      write_mirror 0 "$gen" off "$1" || echo "master state write failed" >&2
      log "$1 gen=$gen"
    fi
  fi
  exit 1
}

stop_camera_quiet() {
  [ -n "${OMNICAM_TEST_ROOT:-}" ] && return 0
  am force-stop com.oplus.camera >/dev/null 2>&1 || true
}

ACTION=${1:-status}
[ $# -eq 0 ] || shift
LOCKED=0
WANT_LMT=keep
while [ $# -gt 0 ]; do
  case "$1" in
    --locked) LOCKED=1 ;;
    --lmt)
      [ "$ACTION" = enable ] && [ $# -gt 1 ] || exit 2
      shift
      case "$1" in on|off) WANT_LMT=$1 ;; *) exit 2 ;; esac
      ;;
    on|off)
      [ "$ACTION" = lmt ] || exit 2
      WANT_LMT=$1
      ;;
    *) exit 2 ;;
  esac
  shift
done
[ "$ACTION" != lmt ] || [ "$WANT_LMT" != keep ] || exit 2

case "$ACTION" in
  enable|lmt|reconcile)
    acquire_lock_if_needed "$LOCKED"
    gen=$(cur_gen)
    if [ "$ACTION" = reconcile ] && [ ! -f "$FLAG" ]; then
      # The zip intentionally excludes device flags. Invalidate any stale
      # camera mirror left behind when upgrading or reinstalling the module.
      if [ -f "$STATE_MIRROR" ] || [ -d "$LMT_DIR" ] || [ "$gen" -gt 0 ]; then
        prepare_dir && write_mirror 0 "$gen" off off && rm -rf "$LMT_DIR" || exit 1
      fi
      exit 0
    fi
    if [ "$ACTION" = lmt ] && [ ! -f "$FLAG" ]; then
      echo "master_m1 is off" >&2
      exit 1
    fi
    prepare_dir || exit 1
    check_module_healthy || pending module_pending
    check_config || pending config_pending
    lmt_now=$(flag "$LMT_FLAG")
    case "$WANT_LMT" in on|off) lmt_now=$WANT_LMT ;; esac
    if [ "$lmt_now" = on ] && ! stage_lmt; then
      echo "master64_luma private staging failed" >&2
      # A failed request to turn calibration on leaves a working uncalibrated
      # Master session unchanged. Never advertise a failed calibration.
      [ -f "$LMT_FLAG" ] && pending lmt_pending
      exit 1
    fi
    check_requests || pending config_pending
    if [ "$ACTION" = reconcile ]; then
      [ "$gen" -gt 0 ] || pending generation_missing
      why=reconciled
    else
      why=enabled
      [ "$ACTION" != lmt ] || why=lmt_updated
      if [ "$lmt_now" = on ]; then
        touch "$LMT_FLAG" || exit 1
      else
        rm -f "$LMT_FLAG" || exit 1
      fi
      printf 'on\n' > "$FLAG" || exit 1
      gen=$(next_gen) || pending generation_error
    fi
    write_mirror 1 "$gen" "$lmt_now" "$why" || pending state_error
    [ "$lmt_now" = on ] || rm -rf "$LMT_DIR"
    [ "$ACTION" != reconcile ] || exit 0
    stop_camera_quiet
    log "$why gen=$gen lmt=$lmt_now config=$config hp=$hp"
    echo "M1STATUS=on GEN=$gen LMT=$lmt_now REASON=$why"
    exit 0
    ;;
  disable|rollback)
    acquire_lock_if_needed "$LOCKED"
    why=disabled
    [ "$ACTION" = rollback ] && why=manual_rollback
    prepare_dir || exit 1
    rm -f "$FLAG" "$LMT_FLAG" || exit 1
    gen=$(next_gen) || exit 1
    write_mirror 0 "$gen" off "$why" || exit 1
    rm -rf "$LMT_DIR" || exit 1
    stop_camera_quiet
    log "$ACTION gen=$gen"
    echo "M1STATUS=off GEN=$gen LMT=off REASON=$why"
    exit 0
    ;;
  status)
    want=off
    [ -f "$FLAG" ] && want=on
    lmt_want=off
    [ -f "$LMT_FLAG" ] && lmt_want=on
    applied=$(first_line "$APPLIED")
    gen=$(cur_gen)
    lmt_cnt=$(lmt_mounted_count)
    private=off
    [ "$lmt_want" = on ] && [ "$(sha_of "$LMT_SRC")" = "$LMT_SHA" ] && private_lmt_ready && private=ready
    rb=clear
    [ -f "$ROLLBACK_MARKER" ] && rb=$(first_line "$ROLLBACK_MARKER")
    echo "M1_WANT=$want"
    echo "M1_LMT_WANT=$lmt_want"
    echo "M1_APPLIED=${applied:-off|0|off|none}"
    echo "M1_GEN=$gen"
    echo "M1_LMT_MOUNTED=$lmt_cnt"
    echo "M1_LMT_PRIVATE=$private"
    echo "M1_ROLLBACK=${rb:-clear}"
    echo "M1_UNIT_SHA=$(sha_of "$UNIT_T")"
    echo "M1_FEAT_SHA=$(sha_of "$FEAT_T")"
    exit 0
    ;;
  *)
    echo "usage: $0 enable|disable|lmt|rollback|reconcile|status" >&2
    exit 2
    ;;
esac
