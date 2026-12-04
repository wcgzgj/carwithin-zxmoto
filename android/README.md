# ZXMOTO 820 投屏 · Android

Android 手机上的 CarLife → 张雪 ZXMOTO 820 / 500RR 投屏应用。

本目录是 Android 工程，维护目标是 820 投屏。协议、连接和排查说明见 [820 投屏说明](../docs/张雪-820-安卓实验.md)；性能数据见 [v40 测试报告](../docs/性能测试-v40-20261204.md)；交互与 UI 方案见 [交互优化分析](../docs/交互优化分析-20261204.md) 和 [UI 方案](../docs/UI优化方案.md)。

## 构建

需要 JDK 21 和 Android SDK 37。

```bash
cd android
GRADLE_USER_HOME=/tmp/gradle-home \
ANDROID_USER_HOME=/tmp/android-user-home \
JAVA_HOME=$(/usr/libexec/java_home -v 21) \
./gradlew --no-daemon testDebugUnitTest assembleDebug
```

Debug APK：`app/build/outputs/apk/debug/app-debug.apk`。release 包需要自行签名。

## 使用

1. 手机保留兼容的 Car+ / CarLife 组件（OPPO：`com.oplus.ocar`、`com.baidu.carlife.oppo`）。
2. 仪表进入“手机互联 / 投屏”页面。
3. 输出设置选「张雪 820」；通过 Wi-Fi Direct、仪表热点或手动 IP 连接仪表，也可扫描车机二维码导入。
4. 先「动态测试图」确认协议，再回首页「启动并投送 CarLife」。
5. 设置 → CarLife 可切换帧率、画面铺满/保持比例；820 默认单解码硬解，失败自动回退软解。

820 的编码尺寸/码率由仪表 `OK` 应答决定；CarLife 实际源通常为 848×480@20fps，编码目标为 1024×480。

## 日志

```bash
adb shell run-as com.xmz28.carwithin cat files/carwithin.log | tail -80
adb logcat -s CarWithin
```

关键行：`ZXMOTO 已协商`、`ZXMOTO 硬解直通已启用`、`硬解直通…回退软解`、`ZXMOTO 累计 N 帧`、`视频发送阻塞`。

## 通知与系统联动

前台服务通知会显示投屏状态。Android 16+ 使用 Live Updates（`Notification.ProgressStyle` + `setRequestPromotedOngoing(true)` + dynamic shortcut）；ColorOS 的流体云/实时通知是否展示由系统策略决定，详见 [ColorOS 流体云探索](../docs/ColorOS-流体云探索.md)。

## 测试工具

`tools/zxmoto_mock_dashboard.py` 是本地假 820 仪表（TCP 11111/11113，回 1024×480@20/2000kbps），用于无车机时校验 func 4/5/6/0、SPS/PPS、时间戳与 20fps 输出。

```bash
python3 -u tools/zxmoto_mock_dashboard.py
```

## 许可

AGPL-3.0；第三方组件见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) 与 `app/src/main/assets/licenses/`。
