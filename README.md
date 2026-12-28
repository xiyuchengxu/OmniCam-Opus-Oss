(增加了大师模式，嗯对)
(jpgmax和rawmax不可用)
# OmniCam Hydrogen

为 **realme GT8 Pro（RMX5200 / lafa）** 制作的原厂相机增强模块。项目从 [OmniCam Muse](https://github.com/benbaobaoshigemi/OmniCam-Muse) 移植起步，后续参考 [OmniCam Opus](https://github.com/benbaobaoshigemi/OmniCam-Opus-Oss) 的实现。1.4.2 由 KernelSU 模块和 LSPosed 设置应用组成，验证基线为原厂相机 7.006.424。

## 功能

### 拍摄模式

- **POP 复古**：九档滤镜，支持 SDR 风格和 Ultra HDR、前后摄、0.6× 鱼眼、快捷焦段、基础色彩调节，以及光线合适时的 25MP 拍摄。
- **POP 实况与即影相框**：支持 4:3、1:1、16:9 和宽幅实况。即影相框跟随相机的「照片水印」，可扩展到全 POP 滤镜，覆盖静态照片、实况封面和播放画面。
- **XPAN 宽幅**：支持焦段拓展、真 50MP 拍摄条件调节、XPAN 水印隔离，以及取景框遮罩和显影动画设置。显影实况保存为带显影视频的 JPEG。
- **哈苏超清**：补齐滤镜、调色盘与柔光入口，提供焦段拓展、真 50MP 拍摄条件调节、4K 实况封面和实况色彩设置。1.8× 关闭实况时可用真 50MP 采集后裁切；切入模式时清理上一模式残留的左下角控件。
- **理光 GR 与移轴**：补充 GR 快门声、长曝光提示和水印支持，适配移轴预览和成片方向。

### 照片与视频

- **25MP 成片**：配合相机的「超清优先」和适用焦段，调节 ISO、快门以及运动和 HDR 场景限制。
- **取景与焦段**：普通照片支持主摄、长焦满画幅和实况视野拓展，以及取景框亮度优化。
- **拍照自然化**：可关闭 AI 细节、局部反差、落日特调和 AI 超清望远；在适用的长焦拍照链路中可减轻局部对比度和进一步柔化。
- **快速滤镜与 X10 滤镜**：在原厂滤镜面板加入自定义 look、X10 清透和琥珀，支持手势打开及原厂预览与成片。
- **物理柔光（实验性）**：弱、中、强三挡可切换为 HDF、1/4 黑柔和白柔模拟。
- **4K / 60fps 视频滤镜**：普通视频在 4K、60fps 下可保留滤镜。

### 相册与水印

- **水印机型与 EXIF 机型**：分别开关，支持自定义机型预设。
- **相册水印**：解锁哈苏、LUMO 和理光水印系列，支持批量添加或去除水印。
- **相册滤镜与调色盘**：扩展相册滤镜列表，使用系统调色盘重新编辑。
- **拍摄位置**：点击照片详情里的地址，在地图应用中打开。

### 操控与维护

- **快门声**：现代、复古、XPAN 和 GR 四种音效，支持试听、独立音量、静音和震动模式下播放，以及不打断媒体音。
- **按模式记忆**：闪光灯和实况开关可按拍摄模式分别保存。
- **模块管理**：检查 KernelSU、LSPosed 和注入状态，重启相机或相册，采集日志和诊断信息。

## 安装

1. 从 [1.4.2 发布页](https://github.com/Zekuku/OmniCam-Opus-Oss/releases/tag/v1.4.2) 下载 APK 和 ZIP。在已安装 KernelSU 和 LSPosed 的 GT8 Pro 上，用 KernelSU 刷入 `OmniCam-1.4.2.zip`，重启手机。
2. 安装 `OmniCam-1.4.2.apk`，在 LSPosed 中启用 OmniCam Hydrogen，并勾选系统框架、相机和相册。
3. 强制停止原厂相机后重新打开。模块设置在桌面的 OmniCam Hydrogen 里。

## 构建

使用 Linux 或 WSL。准备 Python 3、JDK 17、Android SDK Platform 37、NDK 29.0.14206865 和 CMake 3.22.1。将 `ANDROID_HOME` 指向 SDK 目录，并确保 `JAVA_HOME` 指向 JDK。

以下命令适用于拥有完整构建输入的工作树。APK 中的即影相框与模块 ZIP 共用 `module/lafa_look/payload/pld_watermark/`；完整模块还需要同一目录树下的相机配置、LUT、滤镜资源和厂商库。

```bash
mkdir -p dist/OmniCam-1.4.2
(cd lafa-port && ./gradlew :app:assembleDebug)
cp lafa-port/app/build/outputs/apk/debug/app-debug.apk dist/OmniCam-1.4.2/OmniCam-1.4.2.apk
python3 tools/pack_module.py --output dist/OmniCam-1.4.2/OmniCam-1.4.2.zip
(cd dist/OmniCam-1.4.2 && sha256sum OmniCam-1.4.2.apk OmniCam-1.4.2.zip > SHA256SUMS.txt)
```

Gradle 会用本机的调试密钥签名。自行构建的 APK 可能使用不同签名，签名不同的 APK 无法直接覆盖安装。

## 上游与许可证

衍生代码沿用 [GPL-3.0](lafa-port/LICENSE)。保留上游署名和许可，第三方来源见 [NOTICE](lafa-port/NOTICE.md)；ROM 资源和厂商库的分发权由各自的授权决定。
