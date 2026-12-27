# payload/stock

Stock camera unit and feature configuration. The unit is a byte-for-byte copy of the factory
file; the feature is the plain factory copy. When HP is on, runtime uses `payload/hp/` instead
(factory plus the accepted 哈苏超清 live/filter/beauty features).

| File | size | md5 | sha256 |
|---|---|---|---|
| `camera_unit_config` | 21575 | `5f10a6203df498af86b8b48bcf341ff8` | `3280dc065b5d77bcbfcbd3531db1a5049df8e7428c38b4f43e06e5f6b3fca18c` |
| `camera_unit_feature_config.protobuf` | 59641 | `0f5b9f3311eccb15d2310341dbc3768e` | `8c6240f6f150dd4295b353f0f42b6698cf246739945bc3fa0d05925be3f18ee8` |

`bin/config.sh` chooses the runtime unit/feature pair:

| Switches | unit | feature |
|---|---|---|
| POP on + XPAN on | `payload/xpan_pop/camera_unit_config` | `/data/adb/pop/camera_unit_feature_config.protobuf` |
| POP on + XPAN off | `/data/adb/pop/camera_unit_config` | `/data/adb/pop/camera_unit_feature_config.protobuf` |
| POP off + XPAN on | `payload/xpan/camera_unit_config` | HP feature when HP is on, else this stock feature |
| POP off + XPAN off | this stock unit | HP feature when HP is on, else this stock feature |

