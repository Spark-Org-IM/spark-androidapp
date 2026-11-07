# 账户登录：v2 个人令牌 + Device Code

## 0. 一句话

系统浏览器登录走 **Device Code（RFC 8628）**：

> App 申请 `device_code` + `user_code` → 打开 `/device?code=…` → 用户在浏览器登录并批准 →
> App 轮询，拿到 **v2 个人令牌 `spark_...`** → 之后全部用
> `Authorization: Bearer` 调 `/api/v2`。

服务端不需要注册 OAuth 客户端，也不需要 `redirect_uri`；App 只依赖配置好的站点地址，
所以自部署实例不用改 App。

## 1. 两条登录路径

### A. 应用内账号密码 + 2FA（纯 v2）

1. `POST /api/v2/auth/login {username, password}`
2. 若 `twofaRequired:true`：应用内输入 TOTP / 恢复码，
   `POST /api/v2/auth/login/2fa {code}`
3. 保存 `spark_admin` 会话 Cookie
4. `GET /api/v2/me.json` 显示资料

### B. 系统浏览器 + Device Code（通行密钥 / 自动填充）

```
App                         系统浏览器                        站点
 |-- POST /api/v2/auth/device/code --------------------------->|
 |<-- device_code, user_code, verification_uri(_complete) -----|
 |-- 打开 verification_uri_complete --------------------------->|
 |                            |-- 登录（passkey/2FA）--------->|
 |                            |-- 批准 / 拒绝 ---------------->|
 |-- 每 5 秒 POST /api/v2/auth/device/token ------------------>|
 |<-- authorization_pending … 或 {token, plaintext} -----------|
 |-- GET /api/v2/me.json  Authorization: Bearer spark_... ---->|
```

批准后拿到的是 `kind=personal` 的 v2 令牌，权限 = 批准账号的实时权限。
登出用 `POST /api/v2/me/tokens/{id}/revoke`。

## 2. 服务端契约（已实现）

### 申请设备码

```http
POST /api/v2/auth/device/code
Content-Type: application/json

{"client":"spark-android"}
```

```json
{
  "device_code": "64位hex",
  "user_code": "ABCD-EFGH",
  "verification_uri": "https://站点/device",
  "verification_uri_complete": "https://站点/device?code=ABCD-EFGH",
  "expires_in": 600,
  "interval": 5
}
```

### 轮询

```http
POST /api/v2/auth/device/token
Content-Type: application/json

{"device_code":"..."}
```

- 等待：`{"error":{"code":"authorization_pending","message":"…","interval":5}}`
- 拒绝：`{"error":{"code":"access_denied","message":"…"}}`
- 过期：`{"error":{"code":"expired_token","message":"…"}}`
- 限流：HTTP 429，`{"error":{"code":"rate_limited","retryAfter":N}}`
- 成功：`{"token":{"id":123,"kind":"personal","label":"Spark ORG Android"},"plaintext":"spark_..."}`

### 批准页

- `GET /device?code=XXXX-XXXX`：未登录 302 到 `/login?return=/device?code=…`。
- `POST /device`：登录 + CSRF，`code` + `action=approve|deny`。
- 批准页显示当前账号、设备代码和“只在你刚发起时批准”的警告。

## 3. App 端行为

| 场景 | 行为 |
| --- | --- |
| 点“网页登录” | 申请设备码，保存到 `SessionStore`（加密），打开浏览器 |
| App 在浏览器期间被杀 | 重新进入账户页时读取待处理设备码，未过期则继续轮询 |
| 用户切回 App | `onResume` 立即轮询一次，之后按 `interval` |
| 用户切到别的页面/后台 | `onStop` 停止计时器，避免无意义轮询 |
| 浏览器点“拒绝” | 停止轮询，提示“已在浏览器中拒绝登录” |
| 代码过期（10 分钟） | 清除本地待处理状态，提示重新发起 |
| 网络错误 / 5xx | 保留设备码，按间隔重试直到过期 |
| 服务器不支持（404） | 提示“该服务器不支持网页登录，请使用账号密码” |
| 站点地址变更 | 丢弃旧设备码，避免向错误站点轮询 |
| 成功 | 保存 `{kind:personal, token, tokenId}`，加载 `/api/v2/me.json` |

## 4. 代码位置

| 文件 | 作用 |
| --- | --- |
| `data/SiteWebLogin.kt` | 设备码请求/个人令牌编解码 |
| `data/SiteAuthApi.kt` | 登录、2FA、device code、device token、Bearer `me.json`、撤销令牌 |
| `data/SiteBackend.kt` | 站点账户的 `AccountBackend` 实现与轮询状态机 |
| `data/SessionStore.kt` | 加密保存会话、个人令牌、待处理设备码 |
| `data/AccountBackend.kt` | `WebLoginRequest` / `WebLoginPollResult` 等通用契约 |
| `data/AccountRepository.kt` | UI 与后端之间的门面 |
| `AccountFragment.kt` | 登录 UI、用户码展示、轮询、2FA、资料、确认登出 |
| `AccountActivity.kt` | 账户 Tab 容器（不再需要自定义协议回调） |
| `AndroidManifest.xml` | 无 intent filter；`AccountActivity` 保持 `exported=false` |

## 5. 自测清单

1. 应用内密码登录（无 2FA）→ 显示资料 → 确认登出。
2. 应用内密码 + TOTP / 恢复码 → 显示资料。
3. 网页登录：浏览器已登录 → 点“批准” → 切回 App → 自动登录。
4. 网页登录：浏览器未登录 → 登录后回到 `/device?code=…` → 批准。
5. 浏览器点“拒绝” → App 提示已拒绝。
6. 等 10 分钟让代码过期 → App 提示过期，按钮可重新发起。
7. 发起后杀掉 App，再打开账户页 → 若未过期，继续等待批准。
8. 登出后旧 `spark_...` 调 `/api/v2/me.json` 应返回 401。
9. 断网时轮询 → 恢复网络后继续，直到过期。

## 6. 已知限制

- Device Code 有钓鱼风险：攻击者可诱导用户批准攻击者发起的代码。批准页需要短 TTL、
  限流和明确警告；App 显示用户码，批准页也显示同一个码。
- 轮询必须等用户切回 App 才完成；不会像自定义协议那样自动回跳。
- 个人令牌是长期凭据；丢失时到 `/profile` 的个人令牌列表撤销。
