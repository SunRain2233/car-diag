# NTDA3 倒车影像偏移排查记录（2019 轩逸）

> 仅记录本次排查过程和结论，不包含任何厂商代码或固件文件。
> 供遇到同类问题的车友参考。

## 现象

- 车机：HSAE NTDA3_BOARD_S02 / 软件 NTDA3_P350 / Android 4.4.3（API 19）
- 某次**恢复出厂设置**之后，出现倒车影像异常：
  - 画面整体看似偏右 / 被裁切
  - 但屏幕上的引导线本身是居中的
  - 结果：左后轮已经压线，屏幕还显示有距离；右边快蹭上了，引导线还没到
- 重新刷机、换原厂包、改设置都无效

## 排查（排除法）

| 怀疑点 | 检查 | 结论 |
|---|---|---|
| 导引文件被破解包改坏 | `Traj.bin` md5 与固件一致 | 排除 |
| eMMC 上引导线数据损坏 | 切换系统语言强制 `backcar.sh` 重写 eMMC，画面无变化 | 排除 |
| 设置项 `reverse.type` | 通过 Settings 改成 0/1/2/3 并重启，画面无变化 | 排除 |
| 摄像头硬件 | 从未拆卸；车牌在镜像后位置符合几何预期 | 排除 |

最终线索来自一张旧截图：产品型号从 **`HS-N2164(0010)`** 变成了 **`HS_NONE(0010)`**。

## 根因

1. `persist.hsae.product.type`（产线烧录的车型 ID）存放在 `/data/property/`
2. **恢复出厂设置会清空 `/data`** → 该属性丢失
3. 但 `persist.hsae.product.type.done` 仍为 `1`（"已识别"标记），系统既不重新识别，也查不到型号 → 显示 `HS_NONE`
4. 开机脚本 `/system/bin/backcar.sh` 发现车型为空，走默认分支写入：
   `product_type=1`（对应 N2162 车型）
5. 该值进入内核启动参数 / MCU 配置。MCU 按 **N2162 的几何参数**配置倒车视频通路，画面被按错误车型裁剪；
   而引导线仍使用 1280×720 的原尺寸 → **线正中、画面偏**

## 车型对照表

来自车机内 `/system/app/Tools.apk` 的 `res/xml/productdetect.xml`，以及 `backcar.sh` 中的分支：

| productId | 型号 | | productId | 型号 |
|---|---|---|---|---|
| 1 | HS-N2162 | | 8 | HS-N2169 |
| 2 | HS-N2163 | | 9 | HS-N2163A |
| **3** | **HS-N2164** ← 本车 | | 10 | HS-N2163B |
| 4 | HS-N2165 | | 11 | HS-N2164A |
| 5 | HS-N2166 | | 12 | HS-N2165A |
| 6 | HS-N2167 | | 13 | HS-N2168A |
| 7 | HS-N2168 | | | |

## 修复

车机自带的 HSAE AutoSDK 提供了写产品型号的接口：

```
com.hsae.autosdk.settings.AutoSettings
    setProductType(int)   ← 写产品型号（产线工具用的同一个接口）
    restartSystem()       ← 重启
```

调用 `setProductType(3)` → 回读 `persist.hsae.product.type = 3` → 重启。
重启后 `backcar.sh` 用正确的 `product_type=3` 配置，倒车画面恢复正常；版本信息页也变回 `HS-N2164`。

> 注意：**仅写 Settings 里的 `reverse.type` 是不够的**，它不会通知 MCU。
> 真正发 MCU 命令的是 `com.hsae.autosdk.reverse.Reverse`（`setReverseType` / `setVehicleType` 等）。

## 另一个结论：`car.type` 不是车型

`com.hsae.autosdk.reverse.ReverseConst$CarType` 的取值是 **CVT=1 / MT=2**（变速箱类型），
和产品型号是两回事。

## 相关常量（来自 HSAE AutoSDK 反射读取）

```
ReverseConst$ReverserType : AVM=0, RVM=1, INVALID=-1
ReverseConst$CarType      : CVT=1, MT=2
ReverseConst$TrackLine    : OFF=0, ON=1
ReverseConst$AVMFrame     : DA_FRAME_OR_UNUSED=0 ... REAR_180_WIDE_ANGLE=6 ...
```

`com.hsae.autosdk.reverse.Reverse` 关键方法：

```
getCameraType() / getVehicleType() / getFrameType() / getReverseState()
setReverseType(int) / setVehicleType(int)
reqDisplayTrackLine(byte)   ← 轨迹线开关
reqAVMSwitchScreen(byte)    ← 切换全景视角（仅 AVM 车型有效）
```

## 代码在哪里

| 文件 | 作用 |
|---|---|
| `app/src/main/java/com/btprobe/diag/AutoSettingsSdk.java` | 反射调用 `AutoSettings.setProductType` 等 |
| `app/src/main/java/com/btprobe/diag/ReverseSdk.java` | 反射调用 `Reverse` 的只读接口 / 轨迹线开关 |
| `app/src/main/java/com/btprobe/diag/SettingsProbe.java` | 读写 Settings（`reverse.type` / `car.type`） |
| `app/src/main/java/com/btprobe/diag/ShellRunner.java` | 脚本执行、root 探测、日志导出 |
| `app/src/main/java/com/btprobe/diag/DiagScripts.java` | 只读诊断用的 shell 脚本 |
| `app/src/main/java/com/btprobe/diag/AdbLocal.java` | 探测本机 `127.0.0.1:5037` 的 adb server（仅 full 版使用） |

## 安全提醒

1. **恢复出厂设置会再次清空 `persist.hsae.product.type`**。重置前先记下产品型号（`Settings → 版本信息`）；
   重置后若变了，用 full 版「写产品型号」写回并重启即可。
2. 4S / 维修厂只会刷系统包，而系统包不包含 `/data/property/` 里的产线属性，所以修不了这个问题。
3. 不要用别的车型的 productId 乱试。
4. 写型号后需要**重启**才完全生效。
