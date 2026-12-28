#!/system/bin/sh
# OmniCam Hydrogen - camera configuration selector (unit + feature).
#
# Chooses one complete unit/feature pair from the current switches and bind-mounts it:
#   POP on  + XPAN on  -> payload/xpan_pop/camera_unit_config (POP + XPAN registration)
#   POP on  + XPAN off -> /data/adb/pop/camera_unit_config
#   POP off + XPAN on  -> payload/xpan/camera_unit_config (stock + XPAN registration)
#   POP off + XPAN off -> payload/stock/camera_unit_config (factory)
# The original POP seed lacks the HP live_photo feature. The HP payload is a
# superset. Prefer it only when both switches are on and the seed is known.
#
# This is the single last writer for unit/feature. It only bind-mounts the two config files;
# it never rebuilds mode_data.db, never clears other switches and never writes a partition.
#
# usage: config.sh apply | verify | status | unit-source | feature-source
set -u
MODDIR=$(cd "${0%/*}/.." && pwd) || exit 1

# A manual su can land in a private mount namespace; mounts must be made in init's namespace.
cur_ns=$(readlink /proc/self/ns/mnt) || exit 1
init_ns=$(readlink /proc/1/ns/mnt) || exit 1
if [ "${CONFIG_GLOBAL:-${M10A_GLOBAL:-}}" != 1 ] && [ "$cur_ns" != "$init_ns" ]; then
  CONFIG_GLOBAL=1
  export CONFIG_GLOBAL
  exec nsenter -t 1 -m -- /system/bin/sh "$0" "$@"
fi

STOCK_UNIT=$MODDIR/payload/stock/camera_unit_config
STOCK_FEAT=$MODDIR/payload/stock/camera_unit_feature_config.protobuf
XPAN_UNIT=$MODDIR/payload/xpan/camera_unit_config
XPAN_POP_UNIT=$MODDIR/payload/xpan_pop/camera_unit_config
POP_DIR=${OMNICAM_POP_DIR:-/data/adb/pop}
POP_UNIT=$POP_DIR/camera_unit_config
POP_FEAT=$POP_DIR/camera_unit_feature_config.protobuf
HP_FEAT=$MODDIR/payload/hp/camera_unit_feature_config.protobuf
UNIT_T=/odm/etc/camera/config/camera_unit_config
FEAT_T=/odm/etc/camera/config/camera_unit_feature_config.protobuf
BUSY=/data/adb/ksu/bin/busybox
LOG=$MODDIR/config/config.log
APPLIED=$MODDIR/config/config_applied

# Fixed payload hashes (verified before any mount).
STOCK_UNIT_SIZE=21575
STOCK_UNIT_MD5=5f10a6203df498af86b8b48bcf341ff8
STOCK_UNIT_SHA=3280dc065b5d77bcbfcbd3531db1a5049df8e7428c38b4f43e06e5f6b3fca18c
STOCK_FEAT_SIZE=59641
STOCK_FEAT_MD5=0f5b9f3311eccb15d2310341dbc3768e
STOCK_FEAT_SHA=8c6240f6f150dd4295b353f0f42b6698cf246739945bc3fa0d05925be3f18ee8
HP_FEAT_SIZE=67495
HP_FEAT_MD5=676669f243b0c080eedfbe6a9e5096be
HP_FEAT_SHA=b47702158cf8b96ed44fbba7ebd4e1618b1972d280dc05b15c10c4a4526e594c
XPAN_UNIT_SIZE=21776
XPAN_UNIT_MD5=db362ed1c5b656af7d2c39a862e6f949
XPAN_UNIT_SHA=c4c0ceb280a71d729dae17e07f470b4951e53b890f64e8fd162c28336ada58d5
XPAN_POP_UNIT_SIZE=30393
XPAN_POP_UNIT_MD5=9cf4126302d3abde61249b1c64a1c97b
XPAN_POP_UNIT_SHA=ac683b62e093da7ef1b4e456fbf516e7aeee790a148045dee339f246b16949c3

log() {
  echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$LOG" 2>/dev/null
}

fail() {
  log "FAIL: $*"
  echo "config: $*" >&2
  exit 1
}

md5_of() { md5sum "$1" 2>/dev/null | cut -d' ' -f1; }
sha_of() { sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }
size_of() { stat -c %s "$1" 2>/dev/null; }

pop_want() { [ -f "$MODDIR/config/pop" ] && echo on || echo off; }
xpan_want() { [ -f "$MODDIR/config/xpan" ] && echo on || echo off; }
hp_want() { [ -f "$MODDIR/config/hp" ] && echo on || echo off; }

unit_source() {
  if [ "$(pop_want)" = on ]; then
    if [ "$(xpan_want)" = on ] && [ -f "$XPAN_POP_UNIT" ]; then
      echo "$XPAN_POP_UNIT"
    else
      echo "$POP_UNIT"
    fi
  elif [ "$(xpan_want)" = on ]; then
    echo "$XPAN_UNIT"
  else
    echo "$STOCK_UNIT"
  fi
}

feature_source() {
  if [ "$(pop_want)" = on ]; then
    if [ "$(hp_want)" = on ] && [ -f "$HP_FEAT" ] &&
       [ "$(sha_of "$POP_FEAT")" = 31eecaca7efbfdbd8499b0755b8704602c6e0693bd9aae5815881054dff8e0a5 ]; then
      echo "$HP_FEAT"
    else
      echo "$POP_FEAT"
    fi
  elif [ "$(hp_want)" = on ] && [ -f "$HP_FEAT" ]; then
    echo "$HP_FEAT"
  else
    echo "$STOCK_FEAT"
  fi
}

state_of() {
  if [ "$(pop_want)" = on ]; then
    if [ "$(xpan_want)" = on ]; then echo pop-xpan; else echo pop; fi
  elif [ "$(xpan_want)" = on ]; then
    echo xpan
  elif [ "$(hp_want)" = on ]; then
    echo hp
  else
    echo stock
  fi
}

top_root() {
  awk -v t="$1" '$5 == t { r = $4 } END { if (r != "") print r }' /proc/self/mountinfo 2>/dev/null
}

prep() {
  chown root:root "$1" 2>/dev/null
  chmod 644 "$1" 2>/dev/null
  chcon u:object_r:vendor_configs_file:s0 "$1" 2>/dev/null
}

bind_one() {
  if $BUSY mount --bind "$1" "$2" 2>/dev/null; then return 0; fi
  mount --bind "$1" "$2"
}

# A previous bind may have stacked a mount on the source file itself. Clear only that file.
clear_src() {
  SRC_PATH=$1
  i=0
  while [ $i -lt 4 ]; do
    grep -qF " $SRC_PATH " /proc/self/mountinfo 2>/dev/null || break
    umount "$SRC_PATH" 2>/dev/null || break
    log "cleared source mount: $SRC_PATH"
    i=$((i+1))
  done
}

drop_target() {
  T=$1
  i=0
  while [ $i -lt 4 ]; do
    umount "$T" 2>/dev/null || break
    i=$((i+1))
  done
}

check_source() {
  SRC=$1
  NAME=$2
  [ -f "$SRC" ] || fail "$NAME source missing: $SRC"
  SIZE=$(size_of "$SRC")
  MD5=$(md5_of "$SRC")
  case "$SRC" in
    "$STOCK_UNIT") WANT_SIZE=$STOCK_UNIT_SIZE; WANT_MD5=$STOCK_UNIT_MD5 ;;
    "$STOCK_FEAT") WANT_SIZE=$STOCK_FEAT_SIZE; WANT_MD5=$STOCK_FEAT_MD5 ;;
    "$HP_FEAT") WANT_SIZE=$HP_FEAT_SIZE; WANT_MD5=$HP_FEAT_MD5 ;;
    "$XPAN_UNIT") WANT_SIZE=$XPAN_UNIT_SIZE; WANT_MD5=$XPAN_UNIT_MD5 ;;
    "$XPAN_POP_UNIT") WANT_SIZE=$XPAN_POP_UNIT_SIZE; WANT_MD5=$XPAN_POP_UNIT_MD5 ;;
    *) WANT_SIZE=; WANT_MD5= ;;
  esac
  if [ -n "$WANT_SIZE" ] && [ "$SIZE" != "$WANT_SIZE" ]; then
    fail "$NAME source size $SIZE != $WANT_SIZE: $SRC"
  fi
  if [ -n "$WANT_MD5" ] && [ "$MD5" != "$WANT_MD5" ]; then
    fail "$NAME source md5 $MD5 != $WANT_MD5: $SRC"
  fi
  log "$NAME source ok: $SIZE B md5=$MD5 sha256=$(sha_of "$SRC")"
}

mount_one() {
  SRC=$1
  T=$2
  NAME=$3
  BIND_FACTORY=${4:-0}
  check_source "$SRC" "$NAME"
  if [ -f "$T" ] && cmp -s "$SRC" "$T" 2>/dev/null; then
    if [ "$BIND_FACTORY" != 1 ] || [ -n "$(top_root "$T")" ]; then
      log "$NAME already correct ($(size_of "$T") B, root=$(top_root "$T"))"
      return 0
    fi
  fi
  clear_src "$SRC"
  drop_target "$T"
  prep "$SRC"
  bind_one "$SRC" "$T" || fail "$NAME bind failed"
  A=$(md5_of "$SRC"); B=$(md5_of "$T")
  if [ -n "$A" ] && [ "$A" = "$B" ]; then
    log "$NAME mounted $(size_of "$SRC") B md5=$A root=$(top_root "$T")"
    return 0
  fi
  log "$NAME MISMATCH src=$A target=$B -> retry"
  drop_target "$T"
  bind_one "$SRC" "$T" || fail "$NAME bind retry failed"
  A=$(md5_of "$SRC"); B=$(md5_of "$T")
  if [ -n "$A" ] && [ "$A" = "$B" ]; then
    log "$NAME mounted (retry) $(size_of "$SRC") B md5=$A"
    return 0
  fi
  fail "$NAME STILL MISMATCH src=$A target=$B"
}

verify_target() {
  T=$1
  EXPECT=$2
  NAME=$3
  [ -f "$T" ] || fail "$NAME target missing"
  [ -f "$EXPECT" ] || fail "$NAME expected missing: $EXPECT"
  WANT_MD5=$(md5_of "$EXPECT"); GOT_MD5=$(md5_of "$T")
  WANT_SIZE=$(size_of "$EXPECT"); GOT_SIZE=$(size_of "$T")
  if [ "$WANT_MD5" != "$GOT_MD5" ] || [ "$WANT_SIZE" != "$GOT_SIZE" ]; then
    fail "$NAME verify FAIL expected=$WANT_MD5/$WANT_SIZE got=$GOT_MD5/$GOT_SIZE"
  fi
  log "$NAME verify ok: $GOT_SIZE B md5=$GOT_MD5 root=$(top_root "$T")"
}

do_verify() {
  UNIT_SRC=$(unit_source)
  FEAT_SRC=$(feature_source)
  verify_target "$UNIT_T" "$UNIT_SRC" "unit"
  verify_target "$FEAT_T" "$FEAT_SRC" "feature"
  log "verify ok (state=$(state_of))"
}

do_apply() {
  UNIT_SRC=$(unit_source)
  FEAT_SRC=$(feature_source)
  : > "$LOG" 2>/dev/null
  touch "$LOG" 2>/dev/null
  log "apply: pop=$(pop_want) xpan=$(xpan_want) hp=$(hp_want) state=$(state_of)"
  mount_one "$UNIT_SRC" "$UNIT_T" unit 1 || fail "unit apply failed"
  mount_one "$FEAT_SRC" "$FEAT_T" feature 0 || fail "feature apply failed"
  do_verify
  state_of > "$APPLIED" 2>/dev/null
  log "apply: done (state=$(state_of))"
}

case "${1:-}" in
  apply)
    do_apply
    ;;
  verify)
    do_verify
    ;;
  status)
    echo "pop=$(pop_want) xpan=$(xpan_want) hp=$(hp_want) state=$(state_of)"
    echo "applied: $(cat "$APPLIED" 2>/dev/null)"
    echo "unit: $(size_of "$UNIT_T") B md5=$(md5_of "$UNIT_T") root=$(top_root "$UNIT_T")"
    echo "feature: $(size_of "$FEAT_T") B md5=$(md5_of "$FEAT_T") root=$(top_root "$FEAT_T")"
    echo "expected unit: $(unit_source)"
    echo "expected feature: $(feature_source)"
    ;;
  unit-source)
    unit_source
    ;;
  feature-source)
    feature_source
    ;;
  *)
    echo "usage: $0 apply|verify|status|unit-source|feature-source" >&2
    exit 2
    ;;
esac
