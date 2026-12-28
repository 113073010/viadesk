# 岁岁长安 Desk（ViaDesk）

Android 车机桌面（Launcher）。基于 StradaOS 的开源代码（GPL-3.0）改造，界面与功能重写。

- 包名：`com.viadesk.launcher`
- 系统要求：Android 4.1+（minSdk 16 / targetSdk 28 / compileSdk 35）

## 功能

- **桌面**：卡片网格（1×1 / 2×1 / 2×2 / 2×3 / 2×4，自动找空位、防重叠、不跨页），左右连续滚动（范围跟随卡片），拖动跟手 + 惯性滚动。在卡片或空白处滑动都能拖动桌面。
- **卡片**：
  - 天气（Open-Meteo 天气 + BigDataCloud 反向地理编码，无需 API key）
  - 音乐（读取系统 MediaSession：封面、歌名、歌词（优先播放器 metadata，其次网易云在线歌词）、进度、上一首 / 播放暂停 / 下一首；可通过通知使用权授权）
  - 地图（高德瓦片，支持缩放、定位）
  - 速度（GPS）
  - 车模（10 个内置车模、12 种车漆，按原图明暗上色、玻璃/轮毂避让）
- **Dock / 应用抽屉**：Dock 顶部 WiFi / 蓝牙状态、时钟日期、应用槽位（长按可改）、应用抽屉（后台预缓存，打开不卡）、设置入口。
- **外观设置**：背景（地图 / 纯色 / 图片）、全部卡片透明度 / 圆角 / 颜色、Dock 透明度 / 圆角 / 颜色、桌面字体（6 种）与字号缩放（80%～140%）、自定义 DPI。
- **局域网手机上传**：设置里开启后显示二维码，手机同 WiFi 扫码打开网页即可上传图片并设为壁纸。
- **启动**：开机自启、开机后延迟拉起指定应用（可设置延迟/间隔，支持无障碍服务与悬浮窗权限）。

## 构建

需要：JDK 17、Android SDK（platform 35、build-tools 35.0.0）。

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleRelease
```

产物：`app/build/outputs/apk/release/ViaDesk-0.16.0.apk`（未签名），用你自己的 keystore 签名：

```bash
apksigner sign --ks your.keystore --ks-key-alias youralias \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out ViaDesk-release.apk app/build/outputs/apk/release/ViaDesk-0.16.0.apk
```

> 兼容 Android 4.x / 5.x 需要打开 v1 签名；不要启用 v3。

## 权限

| 权限 | 用途 |
| --- | --- |
| INTERNET / ACCESS_NETWORK_STATE | 地图瓦片、天气、歌词 |
| ACCESS_FINE_LOCATION / ACCESS_COARSE_LOCATION | 天气定位、地图定位、速度 |
| RECEIVE_BOOT_COMPLETED | 开机自启 |
| SYSTEM_ALERT_WINDOW | 安卓 10+ 开机自启 / 后台拉起应用 |
| BLUETOOTH / BLUETOOTH_ADMIN | 显示蓝牙状态 |
| READ_EXTERNAL_STORAGE | 选择背景图片 |
| 通知使用权（系统设置） | 音乐卡片读取当前播放 |
| 无障碍服务（系统设置，可选） | 开机拉起其他应用更稳；不读取屏幕内容 |

## 目录

```
app/src/main/java/com/viadesk/launcher/   桌面实现
app/src/main/java/io/nayuki/qrcodegen/    二维码生成（Project Nayuki, MIT）
app/src/main/assets/ic/                   Material Symbols 图标
app/src/main/assets/carphotos/            内置车模图片
```

## 开源协议

本项目基于 StradaOS（GPL-3.0）的源代码修改，整体以 **GPL-3.0** 协议发布（见 `LICENSE`），第三方组件许可见 `NOTICE.md`。

## 致谢

- StradaOS 开源项目
- Project Nayuki — QR Code generator library (MIT)
- Google Material Symbols 图标 (Apache 2.0)
- Open-Meteo、BigDataCloud、高德地图瓦片
