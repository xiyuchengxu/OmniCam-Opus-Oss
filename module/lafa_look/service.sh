#!/system/bin/sh
MODDIR=${0%/*}
. "$MODDIR/bin/lifecycle.sh"

# 脚本权限自愈（第 85 轮真机）：`ksud module install` 解压 zip 时不保留可执行位，
# 刷完包里所有 bin/*.sh 都是 644，于是下面每一个 `[ -x ... ]` 判断都失败 ——
# 表现是"开机后 SC 表、SAT 之类的开关功能全部静默不执行"，而 service.sh 自己照样跑（它被 sh 调用，
# 不需要可执行位）。每次开机先把权限补回来，代价是几十毫秒。
chmod 755 "$MODDIR"/*.sh "$MODDIR"/bin/*.sh 2>/dev/null

# 全局总开关（第 84 轮）：一键还原 / 卸载会写这个文件。开机时看到它就整个不跑，
# 保证「还原过 = 真的还原」，不会因为重启又挂回来。
if [ -f "$MODDIR/config/daemon_stop" ]; then
  echo "OmniCam Hydrogen: daemon_stop present, module inactive this boot" >&2
  exit 0
fi

# 诊断日志（第 86 轮）：默认常开、开机最先起，这样开机阶段的相机日志也留得住。
# 用户什么都不用点；出问题时 App 里「导出日志」会把 /data/adb/lafa_logs 一起打包。
# 关掉：touch config/logs_off 后重启。详见 bin/logs.sh 顶部注释。
[ -x "$MODDIR/bin/logs.sh" ] && sh "$MODDIR/bin/logs.sh" start >/dev/null 2>&1

# Wait for /odm camera files and a settled boot.
i=0
while [ $i -lt 120 ]; do
  [ -f /odm/etc/camera/basictone/lmt/Photo/Sensor0/LMTLut0 ] && [ "$(getprop sys.boot_completed)" = "1" ] && break
  sleep 2; i=$((i+1))
done

lock_module || exit 1
[ ! -f "$MODDIR/config/daemon_stop" ] || { unlock_module; exit 0; }

# 暗片护栏（第 271 轮）：**默认关 = 原厂逻辑**。
# 开：touch config/darkfix（或 sh bin/darkfix.sh on）→ 把 HybridRaw 基准帧钉在 EV0 帧 0，
# 修掉「夜间 9 帧计划里长曝光帧（下标 8）被当成 EV0 候选 → 落盘线性帧 → 照片全黑」。
# 关：rm config/darkfix（或 sh bin/darkfix.sh off）→ 清空属性，回到原厂"挑最清晰帧"。
# 属性是 persist.*（会跨重启），所以关掉时必须主动清空，否则关不掉。
# 代价：钉死会失去全场景的"挑最清晰 EV0 帧"，白天也会降级。细节见 bin/darkfix.sh。
[ -x "$MODDIR/bin/darkfix.sh" ] && sh "$MODDIR/bin/darkfix.sh" apply >/dev/null 2>&1

# 不做版本检测（第 84 轮决定）：测试员就是要测不同系统/相机版本下哪些功能可用，
# 所以任何版本都照常挂载。安全性由「卸载即还原 + 重启即恢复」保证，见 uninstall.sh /
# bin/restore.sh：/odm 是只读分区，模块只做内存 bind，重启就没了。

# 2026-11-13（续四十七）：清掉「孤儿延迟拍照任务」目录。
# APS 的延迟作业（capture_defer）参数只活在内存里，进程一退就没了；可
# /data/vendor/camera_process/<user>/job_<..> 目录会留在磁盘上。下次开相机时 APS 会尝试恢复它，
# 找不到参数就把空参数对象塞给 APS 工作线程，工作线程随即在 pthread_mutex_lock 上段错误
# （fault addr 0x4348），相机进程被带走 —— 用户看到的就是「拍完点成片、返回时相机没了」。
# 判据：目录超过 10 分钟没动过即视为孤儿（相机正常收尾时会在几秒内自己删掉）。
for CAMUSER in /data/vendor/camera_process/*; do
  [ -d "$CAMUSER" ] || continue
  for JOB in "$CAMUSER"/job_*; do
    [ -d "$JOB" ] || continue
    if [ -n "$(find "$JOB" -maxdepth 0 -mmin +10 2>/dev/null)" ]; then
      rm -rf "$JOB" 2>/dev/null && echo "cleaned stale aps job: $JOB"
    fi
  done
done

# 理光 GR 专属 LMT 目录（第 82 轮 · B 步）。必须在 apply.sh / pop.sh 之前跑：那之前 /odm
# 还是原厂 erofs（没有被 LOOK 挂载、POP 整目录 bind、大师表盖住），拷贝出来的 41MB lmt 树才干净。
# 这一步只建目录、不改任何读取路径，所以对用户不可见；真正的重定向留到下一步。
sh "$MODDIR/bin/gr_lmt.sh" >/dev/null

# Retire the old ordinary-photo colour selection on upgrade.
mkdir -p "$MODDIR/config"
echo stock > "$MODDIR/config/current"
echo stock > "$MODDIR/config/applied"
echo stock > "$MODDIR/config/request"
rm -f /data/user/0/com.oplus.camera/files/lafa_request /data/user/0/com.oplus.camera/files/lafa_applied

# POP still needs the writable LUT directory.
sh "$MODDIR/bin/mslut.sh" >/dev/null 2>&1

# 原厂根 LMT 的干净副本（2026-11-14 第 82 轮）。POP 会把 /odm/etc/camera/basictone 整目录 bind 走，
# 之后 /data/adb/pop 那份不能再当"原厂"。开 POP 之前先从 /odm 抄一份，gr_lmt.sh 与回滚链
# 用它把原厂表放回 6 个根槽（叠层撤不干净时也能保证内容对）。
STOCK_DIR=/data/adb/lafa_stock_lmt
if [ ! -f "$STOCK_DIR/LMTLut0" ] && [ -f /odm/etc/camera/basictone/lmt/LMTLut0 ]; then
  mkdir -p "$STOCK_DIR"
  for n in 0 1 2 3 4 5; do
    S=/odm/etc/camera/basictone/lmt/LMTLut$n
    [ -f "$S" ] || continue
    cp "$S" "$STOCK_DIR/LMTLut$n" && chmod 644 "$STOCK_DIR/LMTLut$n"
    chcon u:object_r:vendor_configs_file:s0 "$STOCK_DIR/LMTLut$n" 2>/dev/null
  done
fi

# 重刷模块会清空 config/ 下的现场开关（zip 只带 config/current）。这里按应用设置把「应该开着」的
# 开关补回来，避免出现「设置页显示开着、模块其实关着」的静默不一致——2026-12-01 第 262 轮就是
# 因此让主摄满画幅的 HAL 表一直没挂（wide21.sh 读到的是关）。只补不删：要关仍以 flag 文件为准。
# POP（M1.2-A）：偏好里的 pop_mode 只是「用户点过开」，不能单独把 POP 放回来——当前 App 开关仍置灰，
# 用户没有关掉它的入口。恢复必须同时满足：prefs pop_mode=true、内部启用标记 /data/adb/pop/enable
# 存在（只有 toggle-pop.sh on 迁移成功才写，off 或失败即清）、config/pop 不存在。缺一不创建。
restore_app_flags() {
  local prefs key flag pair enable=/data/adb/pop/enable
  prefs=$(ls /data/misc/apexdata/*/prefs/local.zk.camera/module_settings.xml 2>/dev/null | head -1)
  [ -z "$prefs" ] && prefs=/data/user/0/local.zk.camera/shared_prefs/module_settings.xml
  [ -f "$prefs" ] || return 0
  for pair in xpan_mode:xpan hasselblad_hp:hp pop_mode:pop; do
    key=${pair%%:*}
    flag=${pair#*:}
    [ -f "$MODDIR/config/$flag" ] && continue
    grep -q "name=\"$key\" value=\"true\"" "$prefs" 2>/dev/null || continue
    if [ "$flag" = pop ] && [ ! -f "$enable" ]; then
      echo "OmniCam: pop_mode preference ignored (no $enable)" >&2
      continue
    fi
    touch "$MODDIR/config/$flag"
  done
}
restore_app_flags

# Palette chain retired 2026-12-12: the ROM now ships the palette backend, tables and SDK, so the
# module no longer mounts the X9U/X10 libraries, camera configs, basictone copy or SDK dex, and no
# longer stages the gallery SDK jar. Run this before POP/HP so a stale palette_on flag can never
# make config.sh rebind the old algo config; the mount sources are gone after the module update,
# and a reboot is enough for the old layers.
cleanup_legacy_palette() {
  rm -f "$MODDIR/config/palette_on" "$MODDIR/config/palette_off" \
        "$MODDIR/config/palette_applied" "$MODDIR/config/palette.log"
  rm -rf /data/adb/lafa_palette
  CAM_JIEGE=/data/user/0/com.oplus.camera/files/jiege
  rm -rf "$CAM_JIEGE/ipu" "$CAM_JIEGE/palette_preview"
  rm -f "$CAM_JIEGE/palette_capture_on" "$CAM_JIEGE/palette_capture_off" \
        "$CAM_JIEGE/palette_gate_on" "$CAM_JIEGE/palette_preview_tables_on" \
        "$CAM_JIEGE/lut_mode_refresh_on" "$CAM_JIEGE/combine_lut_probe"
  rm -rf /data/user/0/com.coloros.gallery3d/files/jiege_ipu
  # In case the module update left the old payload/scripts in place.
  rm -rf "$MODDIR/payload/palette" "$MODDIR/payload/ipu"
  rm -f "$MODDIR/bin/palette.sh" "$MODDIR/bin/palette-files.txt"
}
cleanup_legacy_palette

# POP (retroCamera) config layers. Dying without them is worse than not having POP: the mode row
# lives in the camera's private mode_data.db, so the app keeps listing POP while the configs are
# gone, and entering it freezes the viewfinder. `touch config/pop` turns this on; turn it off with
# bin/toggle-pop.sh off, which also drops the mode_data.db row (M1 安全流程).
[ -f "$MODDIR/config/pop" ] && sh "$MODDIR/bin/pop.sh" >/dev/null 2>&1
# pop.sh 内部已经跑过 hp.sh（它要先把 HP 的 feature 补进去）。POP 开着时这里**不能**再跑一次
# hp.sh：那会在 SAT 的 feature 之上再 bind 一层，toybox 的 bind-on-bind 会顺带把挂载点落到
# payload 源文件上，把 SAT 的 feature 盖成 HP 版（2026-11-12 续四十二实测）。
if [ ! -f "$MODDIR/config/pop" ] && [ -f "$MODDIR/config/hp" ]; then
  sh "$MODDIR/bin/hp.sh" >/dev/null 2>&1
fi
hp_want() {
  if [ -f "$MODDIR/config/hp" ]; then echo on; else echo off; fi
}
hp_record() {
  if sh "$MODDIR/bin/hp.sh" verify "$1" > "$MODDIR/config/hp.log" 2>&1; then
    echo "$1" > "$MODDIR/config/hp_applied"
  else
    echo "failed-$1" > "$MODDIR/config/hp_applied"
  fi
}
# POP 总开关回执（M1 / S10）：不再按 flag 无条件写。开机这一段只让脚本复核一次挂载与模式库，
# 由 pop_on/off 自己写 on/off 或 failed-*；期望态与回执不一致时交给下面的守护进程补做。
if [ -f "$MODDIR/config/pop" ]; then
  sh "$MODDIR/bin/pop_on.sh" --verify-only --locked >/dev/null 2>&1
else
  sh "$MODDIR/bin/pop_off.sh" --verify-only --locked >/dev/null 2>&1
fi
# M1.3: refresh the camera-readable POP state mirror after the boot-time recheck. The receipt itself
# stays written by pop_on/off only; this only copies expected/applied/detail.
[ -x "$MODDIR/bin/pop_state.sh" ] && sh "$MODDIR/bin/pop_state.sh" >/dev/null 2>&1

# XPAN 开关的前提（第 128 轮）：payload 不在就自动把标记删掉 —— 门控开了但 native 没注册，
# 结果就是「入口在、进去冻住」。对应脚本 bin/xpan.sh 负责切换与重建模式库。
if [ -f "$MODDIR/config/xpan" ] &&
    [ ! -f "$MODDIR/payload/xpan/camera_unit_config" ] &&
    [ ! -f "$MODDIR/payload/xpan_pop/camera_unit_config" ]; then
  rm -f "$MODDIR/config/xpan" 2>/dev/null
  echo "OmniCam Hydrogen: xpan payload missing, flag cleared" >&2
fi

# config.sh is the single last writer for unit/feature: it chooses stock / XPAN / POP / POP+XPAN
# and the HP or POP feature table from the current switches. pop.sh / hp.sh remount the whole
# files, so this must run after them; the script is idempotent.
[ -x "$MODDIR/bin/config.sh" ] && sh "$MODDIR/bin/config.sh" apply >/dev/null 2>&1
# Verify the final feature table (HP or POP).
hp_record "$(hp_want)"
# 开机重新核对现有回执，未完成的切换交给守护进程。
sh "$MODDIR/bin/xpan.sh" verify >/dev/null 2>&1

# 大师模式只验证最终配置。切换暂未完成时保留请求与代数，稍后重试。
M1_RETRY=-1
reconcile_master() {
  if sh "$MODDIR/bin/master_m1.sh" reconcile --locked >/dev/null 2>&1; then
    M1_RETRY=-1
  else
    M1_RETRY=100
  fi
}
[ ! -f "$MODDIR/bin/master_m1.sh" ] || reconcile_master

# 只有状态变化或需重试时才验证文件，避免每 50 ms 计算哈希。除本轮操作外，
# 还要识别直接调用 toggle-pop.sh / xpan.sh 等已经写好回执的变化。
watch_master() {
  local key value signature
  if [ ! -f "$MODDIR/config/master_m1" ]; then
    M1_LAST=
    M1_RETRY=-1
    return 0
  fi
  signature="$POP:$XPAN:$HP"
  [ ! -f /data/adb/pop/enable ] || signature="$signature:armed"
  for key in pop_applied xpan_applied hp_applied config_applied; do
    value=
    [ ! -r "$MODDIR/config/$key" ] || IFS= read -r value < "$MODDIR/config/$key"
    signature="$signature:${value:-unknown}"
  done
  if [ "$HP_RECHECK" = 1 ] || [ "$M1_RETRY" = 0 ] ||
     { [ -n "$M1_LAST" ] && [ "$signature" != "$M1_LAST" ]; }; then
    reconcile_master
  elif [ "$M1_RETRY" -gt 0 ]; then
    M1_RETRY=$((M1_RETRY - 1))
  fi
  M1_LAST=$signature
}

# 21mm 主摄满幅·HAL 半（第七十三轮）：换镜头点 [SATSwitchRatio] 0.9186 -> 0.875。
# post-fs-data.sh 已经先挂过一次（那时 HAL 还没起来）；这里再兜一次，顺便处理「关掉开关」的情况。
sh "$MODDIR/bin/wide21.sh" auto >/dev/null 2>&1

# The module is enabled again only after boot-time setup.
rm -f "$CAMERA_PAUSE" || echo "OmniCam: could not resume camera patches" >&2
unlock_module

# Apply camera mode and feature switches in the global mount namespace.
(
  CAM_DIR=/data/user/0/com.oplus.camera/files
  STOP=$MODDIR/config/daemon_stop
  # In a subshell $$ is the parent PID. Read the background shell's actual PID for diagnostics only.
  read -r daemon_pid rest </proc/self/stat
  printf '%s\n' "$daemon_pid" > "$MODDIR/config/daemon_pid" 2>/dev/null
  lock_module || exit 1
  [ ! -f "$STOP" ] || { unlock_module; exit 0; }
  mkdir -p "$CAM_DIR/jiege"
  unlock_module
  XPAN_FAILED=
  M1_LAST=
  while true; do
    # 一键还原 / 卸载写过 daemon_stop 就退出，不再重挂任何东西
    [ -f "$STOP" ] && break
    # 模块目录没了（KernelSU 卸载完成）也必须退出：否则下面读不到 hp_applied，
    # 每一轮都判定"开关变了"，会无限 am force-stop 相机，相机再也打不开。
    [ -d "$MODDIR" ] || break
    lock_module || break
    [ ! -f "$STOP" ] || { unlock_module; break; }
    # POP 总开关（第 88 轮）：设置页只写/删 config/pop，挂载与模式库由这里按脚本做。
    # 关闭时 pop_off.sh 会连相机私有库里的 retroCamera 行一起清掉，否则模式栏留一个
    # 「进去就冻住」的 POP。两个方向都会自己停一次相机，这里不再重复 am force-stop。
    HP_RECHECK=0
    POP=$( [ -f "$MODDIR/config/pop" ] && echo on || echo off )
    POPA=$(cat "$MODDIR/config/pop_applied" 2>/dev/null)
    # 回执由 pop_on/off 自己写（成功 on/off，失败 failed-*）；失败后等下一次明确的状态变化或重启，
    # 不在 50 ms 循环里反复停相机（与 hp 同一套失败退避）。
    if [ "$POP" != "$POPA" ] && [ "failed-$POP" != "$POPA" ]; then
      if [ "$POP" = "on" ]; then
        sh "$MODDIR/bin/pop_on.sh" --locked >/dev/null 2>&1
      else
        sh "$MODDIR/bin/pop_off.sh" --locked >/dev/null 2>&1
      fi
      # 唯一最后写者：pop_on/off.sh 内部已调 config.sh；这里再确认一次，避免旧状态残留。
      [ -x "$MODDIR/bin/config.sh" ] && sh "$MODDIR/bin/config.sh" apply >/dev/null 2>&1
      HP_RECHECK=1
    fi
    HP=$(hp_want)
    HPA=$(cat "$MODDIR/config/hp_applied" 2>/dev/null)
    if [ "$HP" != "$HPA" ] && [ "failed-$HP" != "$HPA" ]; then
      if [ -f "$MODDIR/config/pop" ]; then
        sh "$MODDIR/bin/pop.sh" >/dev/null 2>&1
      else
        sh "$MODDIR/bin/hp.sh" >/dev/null 2>&1
      fi
      # 唯一最后写者：HP 或 POP 重挂 unit/feature 之后，都由 config.sh 按状态补。
      [ -x "$MODDIR/bin/config.sh" ] && sh "$MODDIR/bin/config.sh" apply >/dev/null 2>&1
      HP_RECHECK=1
      am force-stop com.oplus.camera >/dev/null 2>&1
    fi
    # XPAN 开关（第 128 轮）：设置页只写/删 config/xpan；切 unit 配置、停相机、删模式库
    # 都由 bin/xpan.sh 做（开=重建成 24 项含 xpan，关=23 项）。放在 POP/HP 之后，
    # 这样它们重挂 unit 时 config.sh 已经能选对版本。
    XPAN=$( [ -f "$MODDIR/config/xpan" ] && echo on || echo off )
    XPANA=$(cat "$MODDIR/config/xpan_applied" 2>/dev/null)
    # 同一请求失败后等开关变化，避免每 50 ms 再停一次相机。
    [ "$XPAN" = "$XPAN_FAILED" ] || XPAN_FAILED=
    if [ "$XPAN" != "$XPANA" ] && [ -z "$XPAN_FAILED" ]; then
      sh "$MODDIR/bin/xpan.sh" "$XPAN" --requested >/dev/null 2>&1 || XPAN_FAILED=$XPAN
      HP_RECHECK=1
    fi
    [ "$HP_RECHECK" != 1 ] || hp_record "$HP"
    watch_master
    unlock_module
    sleep 0.05
  done
) >/dev/null 2>&1 &
