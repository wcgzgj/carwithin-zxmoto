# CarWithin ZXMOTO 820（Android）

把手机上的 **Car+ / CarLife** 画面投送到 **张雪 ZXMOTO 820 / 500RR** 仪表的 Android 应用。

本仓库只保留 820 投屏核心：CarLife 车机端协议、Erya/ZXMOTO H.264 输出、手机预览、扫码导入、诊断日志，以及单解码器硬解实验。iOS 端、赞赏/更新/社区入口和无关文档已移除。

## 工作方式

```
手机 Car+（CarLife 客户端）
  → CarWithin 冒充 CarLife 车机端（localhost 7 个 TCP 通道），接收 848×480 H.264
  → MediaCodec 硬编为 1024×480@20 / 2000kbps
  → Erya/ZXMOTO 协议（TCP 11113 控制 + TCP 11111 视频）
  → 仪表
```

- 仪表协议：`func 4` 启动、`OK` 11 字节参数、`func 6` 窗口、`func 0` Annex-B H.264、`func 5` 停止。
- 只传视频；声音留在手机/蓝牙。820 仪表不下发触控，暂不实现触控回传。
- 820 默认走「单解码硬解」：H.264 解码到 SurfaceTexture，GL 同时输出仪表编码器和手机预览；初始化/运行中失败自动回退软解。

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

1. 手机安装并保留兼容的 Car+ / CarLife 组件（OPPO Car+：`com.oplus.ocar`、`com.baidu.carlife.oppo`）。
2. 仪表进入“手机互联 / 投屏”页面。
3. 连接设置 → 当前输出选「张雪 820（实验）」。
4. 连接方式任选：Wi-Fi Direct 扫描仪表、仪表热点、或手动填仪表 IP（820 常见 `192.168.21.1`）；也可以扫描车机屏幕二维码导入。
5. 先点「动态测试图」确认协议和出画，再回首页「启动本机 CarLife」。
6. 投屏中可回 CarWithin 查看预览；锁屏后仪表输出继续。
7. 结束用「停止仪表投屏」/「停止 CarLife」。

设置 → CarLife 可切换 20/25/30 FPS 和 820 画面铺满/保持比例；820 默认单解码硬解，失败自动回退软解。编码尺寸/码率以仪表 `OK` 应答为准；CarLife 实际源帧率通常为 20fps。

## 文档与测试

- [张雪 820 安卓实验说明](docs/张雪-820-安卓实验.md)：协议、连接、日志与排查。
- [v40 性能测试](docs/性能测试-v40-20261204.md)：v38/v40 协议对比、软件路径与单解码器硬解 CPU 数据。
- `android/tools/zxmoto_mock_dashboard.py`：Mac 上的假 820 仪表，用于无车机时验证协议/编码和性能。

```bash
python3 -u android/tools/zxmoto_mock_dashboard.py
```

## 许可

本项目基于 CarWithin（AGPL-3.0）的 Android 分支。完整许可见 [LICENSE](LICENSE)、[LICENSES/](LICENSES/)，Android 第三方组件见 [android/THIRD_PARTY_NOTICES.md](android/THIRD_PARTY_NOTICES.md)。
