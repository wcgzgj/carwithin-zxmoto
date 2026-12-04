# ZXMOTO 820 手机投屏

把 Android 手机上的 **Car+ / CarLife** 画面投送到 **张雪 ZXMOTO 820 / 500RR** 仪表的独立 Android 应用。

项目只围绕 820 投屏：CarLife 车机端模拟、Erya/ZXMOTO H.264 输出、手机预览、扫码导入、诊断日志，以及默认启用的单解码硬解。

## 功能

- **本机 CarLife**：在手机上模拟 CarLife 车机端，接收 Car+ 的 848×480 画面。
- **ZXMOTO 820 输出**：按仪表 `OK` 协商 1024×480 / 2000kbps，Erya/ZXMOTO H.264 over TCP（11111 视频 + 11113 控制）。
- **单解码硬解（默认）**：H.264 解码到 SurfaceTexture，GL 同时输出仪表编码器和手机预览；初始化/运行中失败自动回退软解。
- **连接方式**：Wi-Fi Direct、仪表热点（应用内 `WifiNetworkSpecifier`）、手动 IP、车机二维码导入（扫码页支持双指缩放）。
- **手机预览与触控**：在手机上查看 Car+ 画面，并通过 CarLife TOUCH 通道把手机预览的触摸转给 Car+。
- **诊断**：持久化日志、动态测试图、CarLife 接收/预览 FPS、电池保活提示。
- **系统通知**：前台服务通知显示实时状态；Android 16+ 使用 Live Updates（promoted ongoing），在支持的系统上可呈现为实时/流体云卡片。

## 工作方式

```
手机 Car+（CarLife 客户端）
  → 本应用模拟 CarLife 车机端（localhost 7 个 TCP 通道），接收 848×480 H.264
  → 单解码硬解：MediaCodec → SurfaceTexture → GL
      ├─ 仪表编码器 1024×480@20 / 2000kbps
      └─ 手机预览
  → Erya/ZXMOTO 协议（TCP 11113 控制 + TCP 11111 视频）
  → 820 仪表
```

只传视频；声音留在手机/蓝牙。820 仪表不下发触控包，车机屏幕触控暂不可用；手机预览可触控 Car+。

## 构建

要求：macOS/Linux、JDK 21、Android SDK 37（platform 37、build-tools 最新）。

```bash
cd android
GRADLE_USER_HOME=/tmp/gradle-home \
ANDROID_USER_HOME=/tmp/android-user-home \
JAVA_HOME=$(/usr/libexec/java_home -v 21) \
./gradlew --no-daemon testDebugUnitTest assembleDebug
```

产物：`android/app/build/outputs/apk/debug/app-debug.apk`（debug 签名，可直接安装）。

## 安装与使用

```bash
export PATH="$HOME/Library/Android/sdk/platform-tools:$PATH"
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

1. 手机保留兼容的 Car+ / CarLife 组件（OPPO Car+：`com.oplus.ocar`、`com.baidu.carlife.oppo`）。
2. 仪表进入“手机互联 / 投屏”页面。
3. 连接设置 → 当前输出选「张雪 820」。
4. 连接方式任选：Wi-Fi Direct 扫描仪表、仪表热点、手动填仪表 IP（820 常见 `192.168.21.1`），或扫描车机二维码导入。
5. 先点「动态测试图」确认协议和出画，再回首页「启动并投送 CarLife」。
6. 投屏中可回本应用查看预览；锁屏或切到后台时预览暂停，仪表输出继续。
7. 结束用「停止仪表投屏」/「停止 CarLife」。

设置 → CarLife 可切换 20/25/30 FPS 和 820 画面铺满/保持比例；实际编码帧率以 CarLife 协商值为准（通常 20fps），不会为了凑帧率重复编码。

## 文档与测试

- [820 投屏说明](docs/张雪-820-安卓实验.md)：协议、连接、日志与排查。
- [v40 性能测试](docs/性能测试-v40-20261204.md)：软件路径与单解码硬解的 CPU 对比。
- [交互优化分析](docs/交互优化分析-20261204.md)、[分辨率与帧率选择](docs/分辨率与帧率选择.md)、[UI 方案](docs/UI优化方案.md)、[ColorOS 流体云探索](docs/ColorOS-流体云探索.md)。
- `android/tools/zxmoto_mock_dashboard.py`：Mac 上的假 820 仪表，用于无车机时验证协议/编码和性能。

```bash
python3 -u android/tools/zxmoto_mock_dashboard.py
```

## 许可与来源

本项目以 **AGPL-3.0** 发布。Android 投屏实现源自 CarWithin 项目的 Android 版本（AGPL-3.0），并针对张雪 820 做了大量专项改造；完整许可见 [LICENSE](LICENSE)、[LICENSES/](LICENSES/)，Android 第三方组件见 [android/THIRD_PARTY_NOTICES.md](android/THIRD_PARTY_NOTICES.md)。
