# UnifiedPush 推送

> 状态：已实现（站内通知）  
> 目标：站点发布通知时主动推送到客户端，**不依赖 Google FCM**。

## 结构

| 位置 | 作用 |
| --- | --- |
| `data/push/PushStore` | 加密保存 enabled / endpoint / hook id / 去重 id |
| `data/push/PushManager` | 注册、注销、与站点 Webhook 对账 |
| `data/push/PushApi` | 调用 `/api/v2/me/hooks*` |
| `data/push/PushPayload` | 解析 `{event,notice}` 信封（兼容 ntfy 与纯文本） |
| `data/push/PushNotifications` | 通知渠道与本地通知 |
| `push/SparkPushService` | 接收分发器回调 |

依赖 `org.unifiedpush.android:connector:3.3.6`。分发器由用户安装（ntfy、NextPush 等），
首次开启时若装有多个会用系统选择器让用户挑一个。

> 构建注意：connector 声明的是 JVM 版 `com.google.crypto.tink:tink`，与
> `androidx.security` 带来的 `tink-android` 类名冲突，因此对 connector 做了
> `exclude` 并显式依赖 `tink-android`。

## 流程

1. 设置页打开开关 → `PushManager.enable()`；
2. 分发器返回 endpoint → `SparkPushService.onNewEndpoint()` 保存并 `requestSync()`；
3. `syncHook()` 列出本站 hook，复用指向当前 endpoint 的那条，否则删掉旧的再
   `POST /api/v2/me/hooks` 创建新的（`direction=out`、`format=json`）；
4. 站点发布站内通知 → `Notice::dispatchOut()` POST 原始 JSON 到 endpoint；
5. 分发器把 body 原样交给 `onMessage()` → 解析、按通知 id 去重、弹通知。

关闭开关会 `unregister` 并删除对应 hook。

## 限制

- 站点当前只有「站内通知」会走出站 Webhook；内容/论坛/状态事件尚未接入。
- 出站 Hook 按**精确目标**匹配：个人 Hook 只收到发给该账号的定向通知，广播通知只发给
  管理端创建的广播 Hook。普通用户的手机目前收不到广播通知，需要服务端批量分发才能支持。
- 出站 Webhook 只允许公网地址，自建 ntfy 必须能被站点访问。
- UnifiedPush 不转发 `X-Spark-Signature`，App 不做 HMAC 校验；安全性依赖
  endpoint（能力 URL）的保密性，它保存于加密偏好中。
- 必须登录主站点（`home` 账号）才能创建 hook；未登录时会提示先登录。
