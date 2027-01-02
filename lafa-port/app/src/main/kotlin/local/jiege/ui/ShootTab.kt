package local.jiege.ui

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import local.jiege.settings.ModuleSettings

/** The 拍摄 tab: photo mode, 哈苏超清, XPAN, POP and video. */
@Composable
internal fun ShootTab(
    contentPadding: PaddingValues,
    overscrollEffect: OverscrollEffect,
    listState: LazyListState,
    store: SettingsStore,
    popState: PopState?,
    onPopChanged: (PopState) -> Unit,
    onOpenSoftLight: () -> Unit,
    onOpenXpanClean: () -> Unit,
) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
        overscrollEffect = overscrollEffect,
    ) {
        shootItems(store, popState, onPopChanged, onOpenSoftLight, onOpenXpanClean)
    }
}

private fun LazyListScope.shootItems(
    store: SettingsStore,
    popState: PopState?,
    onPopChanged: (PopState) -> Unit,
    onOpenSoftLight: () -> Unit,
    onOpenXpanClean: () -> Unit,
) {
    item(key = "photo") {
        PhotoSection(store)
    }
    if (LafaSupport.isLafa) {
        item(key = "gt8_gr_quality") {
            val key = ModuleSettings.GT8_GR_TELE_QUALITY
            var level by remember(store) { mutableStateOf(store.getInt(key).coerceIn(0, 2)) }
            UiGroup(title = "理光 GR") {
                CouiMenuRow(
                    title = "长焦 JPG 画质",
                    items = listOf("标准 · 1250 万", "高清 · 2600 万", "超清 · 5000 万"),
                    selectedIndex = level,
                    summary = when (level) {
                        0 -> "优先六帧降噪，适合弱光或抓拍"
                        1 -> "5000 万采集，缩至 2600 万保存，适合日常拍摄"
                        else -> "全尺寸保存，建议光线充足时使用"
                    } + "。切回主摄再进入长焦生效。",
                    onSelect = {
                        level = it
                        store.setInt(key, it)
                    },
                )
            }
        }
        item(key = "gt8_master_v1") { MasterBaselineCard(store) }
    }
    item(key = "highpixel") {
        var hpColor by remember { mutableStateOf(store.getInt(ModuleSettings.HP_LIVE_COLOR_MODE)) }
        val hpOn = store.moduleFlagState(ModuleSettings.HASSELBLAD_HP).checked
        UiGroup(title = "哈苏超清") {
            ModuleFlagSwitch(
                store = store,
                key = ModuleSettings.HASSELBLAD_HP,
                flag = "hp",
                receipt = "hp_applied",
                title = "哈苏超清",
                summary = "开启 OPPO Find X 系列同款的哈苏超清模式",
            )
            ZoneOptions(visible = hpOn) {
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.HASSELBLAD_HP_50M_LIVE,
                    title = "4K 实况封面 50MP",
                    summary = "默认实况封面为12MP，开启后为放大的50MP",
                )
                CouiMenuRow(
                    title = "实况色彩标准",
                    items = listOf("BT.2020+HLG(需转码）", "BT.709 + SDR（快速，不转码）"),
                    selectedIndex = hpColor,
                    summary = "仅作用于哈苏超清模式",
                    onSelect = {
                        hpColor = it
                        store.setInt(ModuleSettings.HP_LIVE_COLOR_MODE, it)
                    },
                )
                var gateOn by remember {
                    mutableStateOf(store.get(ModuleSettings.HASSELBLAD_HP_FORCE_HQRAW))
                }
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.HASSELBLAD_HP_FORCE_HQRAW,
                    title = "放宽真50MP成片限制",
                    summary = "自定义主摄和长焦50MP采集的门槛",
                    onChange = { gateOn = it },
                )
                // 打开开关后出现五个滑块；阈值由 native 的 hp_gates 文件承载
                // （HasselbladHighPixel 在相机启动时按这几个设置写）。
                AnimatedVisibility(visible = gateOn) {
                    Column {
                        SettingRangeUnlimited(
                            store = store,
                            key = ModuleSettings.HP_GATE_GAIN,
                            title = "增益上限",
                            min = ModuleSettings.HP_GATE_GAIN_FACTORY,
                            max = ModuleSettings.HP_GATE_GAIN_UNLIMITED,
                            scaled = true,
                            step = 5,
                        )
                        SettingRangeUnlimited(
                            store = store,
                            key = ModuleSettings.HP_GATE_LUX_MAIN,
                            title = "主摄亮度阈值",
                            min = ModuleSettings.HP_GATE_LUX_MAIN_FACTORY,
                            max = ModuleSettings.HP_GATE_LUX_UNLIMITED,
                            step = 50,
                        )
                        SettingRangeUnlimited(
                            store = store,
                            key = ModuleSettings.HP_GATE_ISO_MAIN,
                            title = "主摄 ISO 上限",
                            min = ModuleSettings.HP_GATE_ISO_MAIN_FACTORY,
                            max = ModuleSettings.HP_GATE_ISO_UNLIMITED,
                            step = 100,
                        )
                        SettingRangeUnlimited(
                            store = store,
                            key = ModuleSettings.HP_GATE_LUX_TELE,
                            title = "长焦亮度阈值",
                            min = ModuleSettings.HP_GATE_LUX_TELE_FACTORY,
                            max = ModuleSettings.HP_GATE_LUX_UNLIMITED,
                            step = 50,
                        )
                        SettingRangeUnlimited(
                            store = store,
                            key = ModuleSettings.HP_GATE_ISO_TELE,
                            title = "长焦 ISO 上限",
                            min = ModuleSettings.HP_GATE_ISO_TELE_FACTORY,
                            max = ModuleSettings.HP_GATE_ISO_UNLIMITED,
                            step = 100,
                        )
                    }
                }
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.HP_ZOOM_EXTEND,
                    title = "焦段拓展",
                    summary = "为哈苏超清模式添加42mm和130mm两个焦段",
                )
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.HIGH_PIXEL_EFFECTS,
                    title = "哈苏超清滤镜与调色盘",
                    summary = "使用拍照模式的滤镜、调色盘和柔光",
                )
            }
        }
    }
    item(key = "xpan") {
        val xpanOn = store.moduleFlagState(ModuleSettings.XPAN_MODE).checked
        UiGroup(title = "XPAN") {
            ModuleFlagSwitch(
                store = store,
                key = ModuleSettings.XPAN_MODE,
                flag = "xpan",
                receipt = "xpan_applied",
                title = "开启XPAN模式",
                summary = "开启OPPO Find X 系列同款的XPAN模式",
            )
            ZoneOptions(visible = xpanOn) {
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.ZOOM_EXTRA_STOPS,
                    title = "焦段拓展",
                    summary = "为XPAN模式添加42mm和130mm两个焦段",
                )
                var relaxLimits by remember { mutableStateOf(store.get(ModuleSettings.XPAN_LIMITS_RELAX)) }
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.XPAN_LIMITS_RELAX,
                    title = "放宽真 50MP 成片限制",
                    summary = "自定义50MP采集的门槛，滑块越往右，限制条件越宽松",
                    onChange = { relaxLimits = it },
                )
                ZoneOptions(visible = relaxLimits) {
                    XpanLimitSliders(store)
                }
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.XPAN_DEVELOPING_LIVE,
                    title = "XPAN显影实况",
                    summary = "XPAN 照片存为实况，播放负片显影动画",
                )
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.XPAN_WATERMARK_ISOLATION,
                    title = "XPAN 水印隔离",
                    summary = "XPAN 水印只在 XPAN 模式出现，其他模式不受影响",
                )
                XpanCleanEntry(store, onOpenXpanClean)
            }
        }
    }
    item(key = "pop") {
        val context = LocalContext.current.applicationContext
        // While a request is in flight the switch shows the requested position and is disabled;
        // the row's title and summary stay fixed.
        var requested by remember { mutableStateOf<Boolean?>(null) }
        val pending = store.popPending()
        val state = popState
        val popOn = state?.on == true
        val blocked = store.masterBusy()
        UiGroup(title = "POP") {
            // M4.8: one dedicated path — toggle-pop.sh on/off, wait for the receipt, only then
            // save pop_mode. Pending disables the switch; a failure keeps the previous state.
            CouiSwitchRow(
                title = "POP模式",
                summary = if (blocked) "正在应用大师设置…" else POP_SUMMARY,
                checked = if (pending) requested ?: popOn else popOn,
                enabled = !pending && !blocked,
                loading = pending,
                onCheckedChange = { want ->
                    requested = want
                    Toast.makeText(context, "正在应用…", Toast.LENGTH_SHORT).show()
                    store.changePopMode(want) { result ->
                        onPopChanged(result.state)
                        val message = when {
                            result.ok && result.requestedOn -> "POP 已开启，请重开相机"
                            result.ok -> "POP 已关闭，POP 入口已移除"
                            !result.state.readable -> "POP 开关失败：无法读取状态，请确认已给模块 App 授权 Root"
                            !result.state.module -> "POP 开关失败：模块不可用或已停用，请确认 lafa_look 已启用"
                            result.state.detail.isNotEmpty() ->
                                "POP 开关失败：${result.state.detail}，已保持原状态"
                            else -> "POP 开关失败：无法完成，请检查 Root 授权与模块状态"
                        }
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                },
            )
            ZoneOptions(visible = popOn) {
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.POP_SDR_STYLE,
                    title = "POP 使用 SDR 风格",
                    summary = "默认为 UHDR，开启后成片为 SDR，更具 CCD 风味",
                )
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.POP_PLD_ALL_FILTERS,
                    title = "POP 全滤镜使用即影相框",
                    summary = "开启相机的照片水印后，基础和其他 POP 滤镜也会添加即影相框",
                )
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.POP_HIGH_PIXEL,
                    title = "POP 高像素",
                    summary = "光线充足时，POP 成片从 12MP 提升到 25MP",
                )
            }
        }
    }
    item(key = "video") {
        UiGroup(title = "视频") {
            if (LafaSupport.isLafa) {
                SettingSwitch(
                    store = store,
                    key = ModuleSettings.GT8_VIDEO_LOG_LUT,
                    title = "专业视频 LOG 自定义 LUT（实验）",
                    summary = "重开相机，在专业视频的 Log 模式点 LUT → ⋮ 导入 33 或 65 阶 .cube。16:9 的 1080p、4K 最高 60 帧支持直出 8 位 Rec.709。保留 10 位 Log 请关闭「录制效果直出」。",
                )
            }
            SettingSwitch(
                store = store,
                key = ModuleSettings.VIDEO_FILTER_HIGH_SPEC,
                title = "4K / 60fps 视频滤镜",
                summary = "普通视频在 4K、60fps 下保留滤镜，不回退到 1080p30",
            )
        }
    }
    softLightItems(store, onOpenSoftLight)
}
