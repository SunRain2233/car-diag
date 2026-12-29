# car-diag

HSAE NTDA3 车机现场诊断工具（Android 4.4.3 / API 19）。

> 用手机或 U 盘把 APK 装到车机上，**不需要 root、不需要连电脑**，读取车机状态、排查倒车影像问题。
>
> 本仓库只在 **2019 款东风日产轩逸（NTDA3_BOARD_S02 / NTDA3_P350）** 上验证过，其他车型请只用 `lite` 版做只读探测。

---

## 这是什么

一个零第三方依赖的 Android 工具：

- 通过车机自带的 **HSAE AutoSDK**（`com.hsae.autosdk.*`）反射调用系统接口
- 读取系统属性 / Settings / 日志，导出到 `/sdcard/car-diag/`
- 只有用户明确点击时才执行少量可逆的写操作

最初是为了排查一个问题：**恢复出厂设置之后，倒车影像画面偏移，引导线和画面对不齐**。
最后定位到 `persist.hsae.product.type` 被清空（`HS-N2164` → `HS_NONE`），
用 `AutoSettings.setProductType(3)` + 重启修好了。
完整过程和数据见 [docs/NTDA3_REVERSE_CAMERA_FIX.md](docs/NTDA3_REVERSE_CAMERA_FIX.md)。

---

## 两个版本

| 变体 | 包名 | 内容 | 适合谁 |
|---|---|---|---|
| **full** | `com.btprobe.diag` | 全部诊断 + 写操作（产品型号 / 车型 / 倒车模式 / 轨迹线 / 重启 / Settings / 本机 adb 探测） | 知道自己在做什么的人 |
| **lite** | `com.btprobe.diag.lite` | **只读探测 + 轨迹线开/关 + 导出日志**；无 INTERNET、无 Settings 权限 | 发给别人试用（例如排查其他车型的引导线问题） |

> **给陌生人的时候请发 `lite`，不要发 `full`。**

---

## 权限说明

| 权限 | 用在哪 | 哪个版本 |
|---|---|---|
| `WRITE_EXTERNAL_STORAGE` | 把诊断日志写到 `/sdcard/car-diag/`（API 19 是普通权限） | full + lite |
| `INTERNET` | 探测本机 `127.0.0.1:5037` 是否在跑 adb server —— **不访问外网** | 仅 full |
| `WRITE_SETTINGS` / `READ_SETTINGS` | 读写 Settings 库里的 `reverse.type` / `car.type`（API 19 普通权限） | 仅 full |

lite 版没有 `INTERNET`，也没有 Settings 权限。

---

## 安装与使用

1. 下载 Release 里的 APK，拷到 U 盘（或手机热点传）
2. 在车机上安装
3. 打开「车机诊断」（full）或「车机诊断·精简」（lite）

> Android 4.4 只认 **v1 (JAR) 签名**，所以本工程强制 `v1SigningEnabled true`。

### 常见排查流程

**A. 倒车影像画面偏移 / 引导线不齐（轩逸 NTDA3）**

见 [docs/NTDA3_REVERSE_CAMERA_FIX.md](docs/NTDA3_REVERSE_CAMERA_FIX.md)。

**B. 换了主机，倒车时画面上有两套引导线**

1. 装 **lite**，点「读取状态」
2. 如果显示 `加载: 失败` → 该车机不是 HSAE SDK 平台，本工具不适用
3. 如果加载成功 → 先记录 `getCameraType / getVehicleType / getFrameType / getReverseState`
4. 挂倒挡，点「轨迹线 OFF」看主机画的那两条线是否消失
5. 如果 OFF/ON 没反应 → 那些线很可能来自 360/全景盒而不是主机，需要从那边解决

---

## 构建

要求：**JDK 11**、**Android SDK platform 30**、**build-tools 30.0.3**。
工程固定 **AGP 4.2.2 + Gradle 6.7.1**（使用仓库里的 `./gradlew`，不要升级）。

```bash
# 1) 配置 SDK 路径（local.properties 不入库）
cp local.properties.sample local.properties
# 编辑 sdk.dir

# 2) 生成 release keystore（或让 ~/.android/debug.keystore 存在以使用 debug 签名）
scripts\gen-keystore.bat          # Windows
# 或手动 keytool -genkeypair ...

# 3) 把 keystore 信息填进 local.properties（也可用同名环境变量）
#   BT_KEYSTORE_FILE / BT_KEYSTORE_PASSWORD / BT_KEY_ALIAS / BT_KEY_PASSWORD

# 4) 构建
./gradlew assembleRelease
```

产物：

```
app/build/outputs/apk/full/release/car-diag-full-2.0.0-release.apk
app/build/outputs/apk/lite/release/car-diag-lite-2.0.0-release.apk
```

只构建其中一个：`./gradlew assembleLiteRelease` / `./gradlew assembleFullRelease`

### CI 构建

`.github/workflows/build-apk.yml` 会在 push 时自动构建两个版本，APK 作为 artifact 上传。

- **没有配置 Secrets** 时：每次构建会临时生成 keystore，**签名每次都不同**（覆盖安装会失败）
- **配置了 Secrets** 时：使用固定 keystore 签名（可覆盖升级）
  - `ANDROID_KEYSTORE_BASE64` — release.jks 的 base64
  - `ANDROID_KEYSTORE_PASSWORD`
  - `ANDROID_KEY_ALIAS`
  - `ANDROID_KEY_PASSWORD`

---

## ⚠️ 重要注意事项 / 免责声明

- 本工具**不是官方工具**，与 HSAE、东风日产无关。
- 只在 **NTDA3 / P350（2019 轩逸）** 上验证过。其他车型/车机请不要使用 **full** 版里的写操作按钮。
- **恢复出厂设置会清空 `/data/property/`**，导致 `persist.hsae.product.type` 丢失（本工具就是用来救这个的）。
  重置前请先记下产品型号；重置后若丢失，可用 full 版「写产品型号」写回并重启。
- full 版的写操作（`setProductType` / `setReverseType` / `setVehicleType`）会向 MCU 发命令，
  **写错车型可能影响车辆配置**。操作前请记录当前值，一次只改一个，出问题立即改回。
- 不要在驾驶/倒车过程中操作；停车、P 挡、拉手刹后再点。
- 本软件按「现状」提供，不附带任何明示或暗示担保；因使用本工具造成的任何后果由使用者自行承担。

---

## 许可

[MIT](LICENSE)
