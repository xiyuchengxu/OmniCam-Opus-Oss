# Reno 17 Pro SC32Lut0..8 来源登记

- 来源机型：OPPO Reno 17 Pro（PND110，Android 17）
- OTA：`PND110_11.A.01_001_202611112309`（`ro.product.model=PND110`）
- 原路径：`/odm/etc/camera/basictone/lmt/SC32Lut0` .. `SC32Lut8`
- 本机解包位置：`/home/zeku/rom/PND110/x_odm/etc/camera/basictone/lmt/`
- 格式：32×32×32 × RGB float32，每张 393216 字节
- 转换：无；逐字节复制原文件，未做任何修改（`cp`）
- 运行期：`module/lafa_look/bin/pop.sh` 在开机/启用 POP 时 stage 到
  `/data/user/0/com.oplus.camera/files/jiege/pop_sc32_reno/`；APK 的
  `pop_path_remap.cpp` 只在 `live_mode=retroCamera` 时把 SC32Lut 读取指向该目录，其它模式仍读
  原厂表。
- 验收：POP SDR 基础档，光感 +100 成片 luma 平均值 147.1 对中性 108.0（+36.3%），
  自然饱和度 +100 chroma 54.7 对中性 23.5（+133%）；预览与成片一致（1348）。

| 文件 | SHA-256 |
|---|---|
| `SC32Lut0` | `b1feb3e83ebb054b012a5e81ace87b766e22671f41a4616efa7c2177fed4fa86` |
| `SC32Lut1` | `963e5e5b4a0b1fb08e7e946a2bebe7208547cd9f8ae91d3f548ee64818dfa733` |
| `SC32Lut2` | `f18dd576000add3dce57bd9fab653f6c235e2de2a0e22cfc4762d8d92603b441` |
| `SC32Lut3` | `86f816993eda1759432a1aee7dc7761fc5f2088a99ca1d774773dbdec697b65d` |
| `SC32Lut4` | `3c6483fddaf2ebc2cf1aa94aa855133acf8950e7565ffadf109a73e47a9c5456` |
| `SC32Lut5` | `4253fa60dbc8be2ba086a810d6bfa52453fb718d5fe827faef1cfb22c144453c` |
| `SC32Lut6` | `cd0844b91025e5fd4c331671da7bcee2f2d6fbb265e66063b167410790341242` |
| `SC32Lut7` | `76c41572c6b4fa9a973162b50f559c4fd94a083d41870cc3b781de1c8a9754e7` |
| `SC32Lut8` | `5b12a97c61568efdc1bb438a0db138986f9d7c9ecf34b291f62ac51d8b0faf11` |

`SimTool_Photo_Master.ini`（`payload/pop_seed/setting_Retro/`，668 B，SHA-256
`f5b4d4681d8ecfa5a1cd317fcdcfd94073a5cd2ed89f64ec7fc524e3f729eb3a`）与 1348 验收用的
APK asset 逐字节一致；它把 `SimTool_Photo_Master.ini` 的 SCLut/CMCWLut 设为 32。
