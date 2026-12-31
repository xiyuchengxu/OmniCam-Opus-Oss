# 第三方来源

OmniCam Muse 以 GPL-3.0 发布（[LICENSE](LICENSE)）。下列部分来自第三方项目，保留各自的许可。

## OPPO 相机数据与计算内核

- `app/src/main/cpp/ccm_dump_source.h` 的采样、白平衡与 CCM 计算前缀整理自 PMA110 原厂 `libOPAlgoCamHybridRaw.so` 的 ProProc OpenCL 内核，用于同帧线性 RGB 转储。

## 大师参数图识别

R34 在相机选图导入时使用 Google ML Kit 的中文文字识别组件（`com.google.mlkit:text-recognition-chinese:16.0.1`）。该组件通过 Gradle 依赖引入。小布闪记使用当次系统提供的文字。
