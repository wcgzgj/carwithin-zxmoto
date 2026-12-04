# ColorOS 流体云 / 实时通知探索

## 结论

- ColorOS 的“流体云/实时通知”是系统级展示能力，没有找到面向第三方 App 的公开 SDK/API；系统里只有 `com.oplus.notificationmanager` 等系统组件，不能由普通应用直接注册卡片。
- **可行的标准路径是 Android 16 Live Updates**：`Notification.ProgressStyle` + `setRequestPromotedOngoing(true)` + 动态 shortcut。v43 已实现；系统接受了通知（见下方 dump），ColorOS 是否把它展示成流体云卡片由系统策略决定。
- 不使用任何 OPPO 私有接口/签名权限，避免版本升级后失效。

## 已实现（v43）

前台服务通知现在：

- 使用 `Notification.ProgressStyle`（indeterminate）
- `setRequestPromotedOngoing(true)`
- `setShortcutId("zxmoto-cast")`，并注册了同 ID 的动态 shortcut
- 标题 `ZXMOTO 投屏`，正文显示实时发送状态（`张雪仪表发送中 · 20 帧/秒 · 1024×480…`）
- 保留“停止”动作
- 每秒随发送统计刷新（`setOnlyAlertOnce`，不响铃）

`dumpsys notification` 已确认系统接受：

```
android.template=android.app.Notification$ProgressStyle
android.requestPromotedOngoing=Boolean (true)
android.progressIndeterminate=Boolean (true)
shortcut=zxmoto-cast
flags=ONGOING_EVENT|ONLY_ALERT_ONCE|NO_CLEAR|FOREGROUND_SERVICE
```

## 限制

- 流体云卡片的外观/是否出现由 ColorOS 决定；普通应用不能自定义布局或强制展示。
- 当前通知渠道 `projection` 是 `IMPORTANCE_LOW`；如果系统不展示，可以先确认用户没有关闭该渠道，再考虑单独建一个“实时投屏”渠道做 A/B。
- 通知每秒更新是 Live Update 的预期用法；如果用户设备卡顿，可降到 2 秒/只在状态变化时更新。
- 车机屏幕触控不可用（车机不发 `TP`），与流体云无关。

## 后续可验证

1. 实车投屏时下拉通知/状态栏，确认是否出现“流体云”形态；记录系统版本和 ColorOS 设置。
2. 如果未出现，A/B 通知渠道 importance（LOW vs DEFAULT）和 `setStyledByProgress`。
3. 如果 ColorOS 提供合作伙伴 API，再单独接入；当前不依赖私有接口。

## 参考

- Android 16 Live Updates：`Notification.ProgressStyle`、`Notification.Builder.setRequestPromotedOngoing`、`setShortcutId`（API 36）。
- 设备：OPPO Find N5，Android 17 / ColorOS（系统 `com.oplus.notificationmanager`）。
