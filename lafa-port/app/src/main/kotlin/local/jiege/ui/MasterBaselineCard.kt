package local.jiege.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import local.jiege.master.MasterBaseline
import local.jiege.master.MasterModule
import local.jiege.master.MasterProfile
import local.jiege.settings.DiagnosticsContract
import local.jiege.settings.ModuleSettings

/** GT8 Pro M1 switch, camera receipts and the C0 read-only observation window. */
@Composable
internal fun MasterBaselineCard(store: SettingsStore) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()

    val m1Pending = store.masterBusy()
    val m1Enabled = store.get(ModuleSettings.GT8_MASTER_M1_ENABLE)
    val m1Lmt = store.get(ModuleSettings.GT8_MASTER_M1_PREVIEW_LMT)
    var jpgMax by remember(store) { mutableStateOf(store.get(ModuleSettings.GT8_MASTER_JPG_MAX)) }
    var rawCompat by remember(store) { mutableStateOf(store.get(ModuleSettings.GT8_MASTER_RAW_COMPAT)) }
    var raw50 by remember(store) { mutableStateOf(store.get(ModuleSettings.GT8_MASTER_RAW_50)) }
    var querying by remember { mutableStateOf(false) }
    var checkText by remember { mutableStateOf<String?>(null) }
    var m1StatusText by remember { mutableStateOf<String?>(null) }
    var lastReceipt by remember { mutableStateOf<String?>(null) }

    var c0Request by remember { mutableStateOf<UUID?>(null) }
    var c0Result by remember { mutableStateOf<C0Result?>(null) }
    var c0Busy by remember { mutableStateOf(false) }

    fun verifyDeviceAndCamera(): String? {
        val camera = runCatching { context.packageManager.getPackageInfo("com.oplus.camera", 0) }.getOrNull()
            ?: return "找不到原厂相机应用 com.oplus.camera"
        if (!MasterBaseline.compatible(
                Build.MODEL,
                Build.DEVICE,
                Build.DISPLAY,
                camera.versionName,
                camera.longVersionCode,
            )
        ) {
            return "机型/系统/相机版本不在已验证范围（需 RMX5200 17.0.2.300 + 相机 7.006.424）"
        }
        return null
    }

    val busy = m1Pending || c0Busy || querying

    fun checkMaster(): String? {
        verifyDeviceAndCamera()?.let { return it }
        val result = rootResult(MasterModule.M1_COMMAND, 10)
        return result.problem() ?: MasterBaseline.m1Problem(result.output, store.shootingProfile())
    }

    fun changeMaster(action: MasterAction, lmt: Boolean) {
        if (busy) return
        checkText = null
        lastReceipt = null
        store.changeMaster(action.enabled, operation = operation@{
            if (action.enabled) {
                val problem = checkMaster()
                if (problem != null) return@operation problem
            }
            applyMaster(store, action, lmt)
        }) { message ->
            m1StatusText = message
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    fun queryM1Receipt(checkOnly: Boolean) {
        if (busy) return
        querying = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    if (checkOnly) {
                        checkMaster() ?: run {
                            val state = rootResult(MasterModule.STATE_COMMAND, 10, mountNamespace = true)
                            state.problem() ?: MasterModule.inspect(state.output, store.shootingProfile())
                        }
                    } else {
                        M1Client.query(context, store.masterGeneration(), m1Enabled)
                    }
                }
                if (checkOnly) {
                    checkText = result
                } else {
                    m1StatusText = result
                    lastReceipt = result.takeIf { it.contains("本进程进入次数") }
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                if (checkOnly) checkText = "无法完成兼容性检查" else {
                    lastReceipt = null
                    m1StatusText = "无法读取相机回执"
                }
            } finally {
                querying = false
            }
        }
    }

    fun doC0Request(action: suspend () -> C0Result) {
        if (busy) return
        c0Busy = true
        scope.launch {
            val next = withContext(Dispatchers.IO) { action() }
            c0Result = next
            if (next.finished || next.error != null) c0Request = null
            c0Busy = false
        }
    }

    fun startC0() {
        if (busy || m1Enabled) return
        c0Busy = true
        scope.launch {
            val next = withContext(Dispatchers.IO) {
                runCatching {
                    val compatErr = verifyDeviceAndCamera()
                    if (compatErr != null) return@runCatching C0Result(error = "$compatErr；未启动检查")
                    val result = rootResult(MasterModule.C0_COMMAND, 8)
                    val problem = result.problem() ?: MasterBaseline.problem(result.output)
                    if (problem != null) return@runCatching C0Result(error = "$problem；没有自动切换任何开关")
                    C0Client.start(context)
                }.getOrElse { C0Result(error = "只读检查失败：${it.message ?: "未知错误"}") }
            }
            c0Result = next
            c0Request = next.request?.takeIf { next.error == null }
            c0Busy = false
        }
    }

    UiGroup(
        title = "大师模式（R43 实验）",
        footer = "沿用原厂「专业」入口，可与 POP、XPAN 和哈苏超清同时开启。切换时会停止相机，请先等照片保存完成。",
    ) {
        CouiSwitchRow(
            title = "开启大师模式（v2.0）",
            summary = "开关表示模块请求。重开相机进入「专业」后，请刷新回执确认实际模式。",
            checked = m1Enabled,
            enabled = !busy && c0Request == null,
            loading = m1Pending,
            onCheckedChange = { want ->
                changeMaster(if (want) MasterAction.ENABLE else MasterAction.DISABLE, want && m1Lmt)
            },
        )
        ZoneOptions(visible = m1Enabled) {
            CouiSwitchRow(
                title = "取景框亮度校准（64³ Luma LMT）",
                summary = if (m1Lmt) "重开相机进入「专业」后刷新回执，查看校准表是否加载。"
                          else "若大师取景发白、成片正常，建议开启。只校准预览，不改变曝光和成片。",
                checked = m1Lmt,
                enabled = !busy,
                onCheckedChange = { changeMaster(MasterAction.LMT, it) },
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.GT8_MASTER_M1_STYLE_PANEL,
                enabled = !busy,
                title = "大师风格面板与自定义预设",
                summary = "点右下角叠片按钮，左右滑动切换风格。不同风格的微调值默认都可以是 0，手调后按风格记忆。Pro 挡的「⋮」菜单可记忆专业参数或另存预设。识图导入支持文字攻略。使用一键闪记导入时，请在 LSPosed 中勾选小布记忆和小布助手，并重开这两个应用。",
                onChange = {
                    lastReceipt = null
                    m1StatusText = "风格面板设置已更新，请重开相机后刷新回执"
                },
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.GT8_MASTER_JPG_HDR,
                enabled = !busy,
                title = "普通 JPG 的 ProXDR（实验）",
                summary = "仅向大师普通 JPG 静态照片请求 HDR 增益图。实况、RAW 和 JPG MAX 不使用此开关。默认关闭。",
                onChange = {
                    lastReceipt = null
                    m1StatusText = "普通 JPG 的 ProXDR 设置已更新，请重开相机"
                },
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.GT8_MASTER_JPG_MAX,
                enabled = !busy,
                title = "大师 JPG MAX（实验）",
                summary = "重开相机后在大师顶部选择 JPG MAX。长焦 2.7×（4:3）可在左上角切换 5000 万和 2 亿计算输出。两亿档用 5000 万多帧处理，合成时显示哈苏超清的加载动画。其他镜头由相机自动选择。关闭前请切回 JPG。",
                onChange = {
                    jpgMax = it
                    lastReceipt = null
                    m1StatusText = "JPG MAX 设置已更新，请重开相机后刷新回执"
                },
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.GT8_MASTER_JPG_MAX_HDR,
                enabled = !busy && jpgMax,
                title = "JPG MAX 的 ProXDR（实验）",
                summary = "仅在大师 JPG MAX 使用独立的亮度和色彩校正，并请求原厂 HDR 增益图。若亮度或颜色仍不自然，可关闭此项恢复 SDR。",
                onChange = {
                    lastReceipt = null
                    m1StatusText = "ProXDR 设置已更新，请重开相机后刷新回执"
                },
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.GT8_MASTER_LIVE,
                enabled = !busy,
                title = "大师实况照片（实验）",
                summary = "重开相机后，点实况图标会切到普通 JPG，切到其他格式时暂停实况。大师使用普通实况图标。快门白环消失后即可移动手机。",
                onChange = {
                    lastReceipt = null
                    m1StatusText = "大师实况设置已更新，请重开相机后刷新回执"
                },
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.GT8_MASTER_RAW_COMPAT,
                enabled = !busy,
                title = "大师 RAW 兼容（实验）",
                summary = "普通 RAW 优先嵌入全分辨率预览，内存不足时降级。RAW MAX 默认使用本机 Super RAW。未收到匹配存储回调时会暂停后续 RAW。",
                onChange = {
                    rawCompat = it
                    lastReceipt = null
                    m1StatusText = "RAW / RAW MAX 设置已更新，请重开相机后刷新回执"
                },
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.GT8_MASTER_RAW_50,
                enabled = !busy && rawCompat,
                title = "RAW MAX 保存 5000 万像素（实验）",
                summary = "主摄和长焦使用完整传感器视角，推荐 0.9× 和 2.7×。默认取一帧保存，每张约 100 MB。关闭后恢复原厂 1250 万 Super RAW。普通 RAW 不受影响。",
                onChange = {
                    raw50 = it
                    lastReceipt = null
                    m1StatusText = "RAW MAX 分辨率已更新，请重开相机"
                },
            )
            SettingSwitch(
                store = store,
                key = ModuleSettings.GT8_MASTER_RAW_50_PAIR,
                enabled = !busy && rawCompat && raw50,
                title = "5000 万 RAW MAX 双帧降噪（实验）",
                summary = "适合固定机位拍静物。曝光相同时合并稳定区域，按传感器位置重建 Bayer，减轻噪点和锯齿。未匹配时保留单帧。可在运行时回执中查看实际结果。",
                onChange = {
                    lastReceipt = null
                    m1StatusText = "双帧降噪已更新，请重开相机"
                },
            )
        }
        if (!m1Enabled) {
            UiDivider()
            UiInfoRow(
                title = "检查大师模式兼容性",
                summary = checkText ?: "只读核对机型、相机和当前拍摄组合的 KSU 配置，不启动相机",
                value = "检查",
                onClick = if (busy) null else ({ queryM1Receipt(true) }),
            )
        }
        UiDivider()
        UiInfoRow(
            title = "读取大师运行时回执",
            summary = m1StatusText ?: "查看本次相机进程中四个模式的进入次数及大师拍摄回调。查询可能启动相机进程。",
            value = if (busy) "处理中" else "刷新",
            onClick = if (busy) null else ({ queryM1Receipt(false) }),
        )
        lastReceipt?.let { receipt ->
            UiDivider()
            UiInfoRow(
                title = "复制最近一次回执",
                summary = "只复制文字，不含照片和文件路径",
                value = "复制",
                onClick = if (busy) null else ({
                    val ok = runCatching {
                        val clipboard = requireNotNull(context.getSystemService(ClipboardManager::class.java))
                        clipboard.setPrimaryClip(ClipData.newPlainText("OmniCam GT8 R43", "GT8 M1 R43\n$receipt"))
                    }.isSuccess
                    if (!ok) Toast.makeText(context, "未能复制回执", Toast.LENGTH_SHORT).show()
                }),
            )
        }
        UiDivider()
        UiInfoRow(
            title = "一键回退原厂专业模式",
            summary = "停用大师和专属校准表并停止相机，保留其他拍摄开关",
            value = "回退",
            onClick = if (busy) null else ({ changeMaster(MasterAction.ROLLBACK, false) }),
        )
        if (!m1Enabled) {
            val activeRequest = c0Request
            UiDivider()
            UiInfoRow(
                title = if (activeRequest == null) "原厂专业基线观察（C0 只读）" else "只读观察结果",
                summary = when {
                    c0Busy -> "正在读取状态"
                    c0Result?.error != null -> c0Result?.error
                    else -> c0Result?.summary ?: "大师关闭时可做 120 秒只读观察（需 POP/XPAN/哈苏超清全关）"
                },
                value = when {
                    c0Busy -> "检查中"
                    activeRequest != null -> "刷新"
                    c0Result?.error != null -> "未开始"
                    else -> "只读"
                },
                onClick = if (busy) null else if (activeRequest == null) ::startC0
                else ({ doC0Request { C0Client.status(context, activeRequest) } }),
            )
            if (activeRequest != null) {
                UiDivider()
                UiInfoRow(
                    title = "结束只读观察",
                    summary = "不会停止相机或影响当前拍摄模式",
                    onClick = if (busy) null else ({ doC0Request { C0Client.stop(context, activeRequest) } }),
                )
            }
        }
    }
}

private fun CommandResult.problem(): String? =
    failure ?: MasterModule.problem(exitCode ?: -1, output)

private fun SettingsStore.shootingProfile() = MasterProfile(
    get(ModuleSettings.POP_MODE), get(ModuleSettings.XPAN_MODE), get(ModuleSettings.HASSELBLAD_HP),
)

private enum class MasterAction(val enabled: Boolean, val reason: String) {
    ENABLE(true, "enabled"),
    DISABLE(false, "disabled"),
    LMT(true, "lmt_updated"),
    ROLLBACK(false, "manual_rollback"),
}

private fun applyMaster(store: SettingsStore, action: MasterAction, lmt: Boolean): String {
    val result = rootResult(
        MasterModule.actionCommand(action.reason, lmt),
        timeoutSeconds = 40,
        mountNamespace = true,
    )
    result.problem()?.let { return "$it。未确认大师状态，请刷新回执" }
    val receipt = MasterModule.confirm(result.output, action.reason, lmt, store.shootingProfile())
    receipt.problem()?.let { return "$it。未保存开关，请检查大师模式兼容性或回退" }
    if (!store.commitMaster(action.enabled, lmt, receipt.generation())) {
        return "模块已执行，应用设置保存失败，请重试回退"
    }
    return when (action) {
        MasterAction.ENABLE -> "模块已接受大师请求，请重开相机进入「专业」并刷新回执"
        MasterAction.DISABLE -> "模块已关闭大师，请重开相机确认原厂专业模式"
        MasterAction.LMT -> if (lmt) "模块已开启取景校准，请重开相机" else "模块已关闭取景校准，请重开相机"
        MasterAction.ROLLBACK -> "模块已确认回退，请重开相机确认原厂专业模式"
    }
}

private object M1Client {
    fun query(context: Context, expectedGeneration: Long, enabled: Boolean): String {
        val input = Bundle().apply {
            putString(DiagnosticsContract.M1_ACTION, "status")
            putString(DiagnosticsContract.M1_PACKAGE, "com.oplus.camera")
        }
        val output = try {
            context.contentResolver.call(
                Uri.parse("content://${DiagnosticsContract.CAMERA_AUTHORITY}"),
                DiagnosticsContract.METHOD_MASTER_M1,
                "com.oplus.camera",
                input,
            )
        } catch (error: Exception) {
            return "无法连接相机 M1 回执接口（请先打开一次相机）：${error.message ?: "未知错误"}"
        } ?: return "相机未返回 M1 回执（请确认新版 LSPosed 模块已生效并重启过相机）"
        val err = output.getString(DiagnosticsContract.M1_ERROR)
        if (err != null) return "回执错误：$err"
        val summary = output.getString(DiagnosticsContract.M1_SUMMARY) ?: return "相机未返回有效回执"
        val generation = output.getLong(DiagnosticsContract.M1_GENERATION, -1L)
        if (expectedGeneration > 0 && generation != expectedGeneration) {
            return "请求编号 $expectedGeneration 与相机回执 $generation 不一致，请重开相机核对\n$summary"
        }
        if (enabled != output.getBoolean(DiagnosticsContract.M1_ACTIVE)) {
            return "请求与相机状态不一致，尚未确认生效\n$summary"
        }
        return summary
    }
}

private data class C0Result(
    val request: UUID? = null,
    val summary: String? = null,
    val error: String? = null,
    val finished: Boolean = false,
)

private object C0Client {
    private const val WINDOW_MS = 120_000L

    fun start(context: Context): C0Result {
        val request = UUID.randomUUID()
        val input = Bundle().apply {
            putString(DiagnosticsContract.C0_ACTION, "start")
            putString(DiagnosticsContract.C0_PACKAGE, "com.oplus.camera")
            putString(DiagnosticsContract.C0_REQUEST, request.toString())
            putLong(DiagnosticsContract.C0_UNTIL, System.currentTimeMillis() + WINDOW_MS)
        }
        return call(context, request, input)
    }

    fun status(context: Context, request: UUID): C0Result {
        val input = Bundle().apply {
            putString(DiagnosticsContract.C0_ACTION, "status")
            putString(DiagnosticsContract.C0_PACKAGE, "com.oplus.camera")
            putString(DiagnosticsContract.C0_REQUEST, request.toString())
        }
        return call(context, request, input)
    }

    fun stop(context: Context, request: UUID): C0Result {
        val input = Bundle().apply {
            putString(DiagnosticsContract.C0_ACTION, "stop")
            putString(DiagnosticsContract.C0_PACKAGE, "com.oplus.camera")
            putString(DiagnosticsContract.C0_REQUEST, request.toString())
        }
        return call(context, request, input)
    }

    private fun call(context: Context, request: UUID, input: Bundle): C0Result {
        val output = try {
            context.contentResolver.call(
                Uri.parse("content://${DiagnosticsContract.CAMERA_AUTHORITY}"),
                DiagnosticsContract.METHOD_MASTER_C0,
                "com.oplus.camera",
                input,
            )
        } catch (error: Exception) {
            return C0Result(request = request, error = "无法连接相机检查接口：${error.message ?: "未知错误"}")
        } ?: return C0Result(request = request, error = "相机未返回检查结果")
        val error = output.getString(DiagnosticsContract.C0_ERROR)
        if (error != null) return C0Result(request = request, error = error)
        val summary = output.getString(DiagnosticsContract.C0_SUMMARY) ?: "相机观察钩子已加载"
        val action = input.getString(DiagnosticsContract.C0_ACTION)
        val finished = action == "stop" || (action == "status" && summary.contains("检查窗口已结束"))
        return C0Result(request = request, summary = summary, finished = finished)
    }
}
