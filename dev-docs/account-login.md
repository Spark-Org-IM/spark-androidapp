# 账户登录：v2 个人令牌 + 系统浏览器回传

## 0. 一句话

不是 OAuth 授权登录，也不是设备码登录。它是：

> **在系统浏览器里完成登录 → 服务端 302 回 `sparkorg://auth?code=…` →
> App 用一次性 code 换一个 v2 个人令牌 `spark_...` → 之后全部用
> `Authorization: Bearer` 调 `/api/v2`。**

这样权限完全走 v2 的账号实时权限体系；OAuth access token 不再参与。

## 1. 为什么不用 OAuth access token

服务端 `/api/v2/*` 只认两种身份：

- 浏览器会话 Cookie `spark_admin`
- `api_tokens` 表里的个人令牌 `spark_...`

OAuth 的 access token 存在另一张表 `oauth_access_tokens`，`/api/v2/me.json`
会直接返回 401，只能调 `/oauth/userinfo` 拿用户名/显示名/角色。因此它不适合
组织自己的 App。

## 2. 两条登录路径

### A. 应用内账号密码 + 2FA（已经是纯 v2）

1. `POST /api/v2/auth/login {username, password}`
2. 若返回 `twofaRequired:true`，应用内输入 TOTP / 恢复码：
   `POST /api/v2/auth/login/2fa {code}`
3. 保存 `spark_admin` 会话 Cookie
4. `GET /api/v2/me.json` 显示资料

全程不经过网页，权限就是该账号的 v2 权限。

### B. 系统浏览器登录（通行密钥 / 浏览器自动填充）

这里只是**借用 OAuth 授权端的“浏览器登录 + PKCE + 自定义协议回跳”管道**，
最终发放的不是 OAuth access token，而是 v2 个人令牌。

```
App                          系统浏览器                        站点
 |-- 打开 /oauth/authorize ------>|                              |
 |                               |-- 登录（passkey/2FA）------->|
 |                               |<-- 授权页 -------------------|
 |                               |-- 点“授权” ---------------->|
 |<-- sparkorg://auth?code=…&state=… ---------------------------|
 |-- POST /oauth/token (code + code_verifier) ----------------->|
 |<-- { plaintext: "spark_...", token: { id: … } } -------------|
 |-- GET /api/v2/me.json  Authorization: Bearer spark_... ----->|
```

关键点：

- `state` 与 PKCE `code_verifier` 加密保存在 `SessionStore`，`state` 一次性。
- 服务端对首方客户端 `spark-android` 返回 **v2 个人令牌**，不是 OAuth token。
- 个人令牌的权限 = 账号实时权限；改授权、降权、删号立即生效。
- 登出时用 `POST /api/v2/me/tokens/{id}/revoke` 撤销该令牌。

## 3. 和设备码登录（GitHub `/login/device`）的区别

| | 设备码（RFC 8628） | 本方案 |
| --- | --- | --- |
| 入口 | App 显示 user code | App 直接打开浏览器 |
| 用户操作 | 在另一台设备输入 code | 本机浏览器登录后点“授权” |
| 取凭据 | App 轮询 token 端点 | 浏览器 302 回 App，App 主动换一次 |
| 服务端 | 需要 device code + 轮询端点 | 复用现有 `/oauth/authorize` + `/oauth/token` |
| 自定义协议 | 不需要 | 需要 `sparkorg://auth` |

如果你更想要 `/login/device` 那种，也可以做，但 Web 侧要多加 device-code
发放、轮询和验证页；当前方案对服务端改动最小。

## 4. 服务端需要改什么（当前唯一阻塞）

现有 `/oauth/token` 对 `spark-android` 仍然返回 OAuth access token（存
`oauth_access_tokens`）。需要让它在 `grant_type=authorization_code` 且客户端
是首方 App 时，改为：

1. 校验 code / redirect_uri / PKCE（沿用现有逻辑）。
2. 标记 code 已使用。
3. 用 `Auth::tokenCreate('Spark ORG Android', [], $username, 'personal')`
   创建个人令牌（`scopes: []` = 不收窄，权限跟随账号）。
4. 返回下面任意一种形状（App 两种都认）：

```json
{
  "ok": true,
  "token_type": "Bearer",
  "access_token": "spark_...",
  "token_id": 123,
  "expires_in": 0
}
```

或复用 `/api/v2/me/tokens` 的形状：

```json
{
  "ok": true,
  "token": { "id": 123, "kind": "personal", "label": "Spark ORG Android" },
  "plaintext": "spark_..."
}
```

实现建议：

- 给 `oauth_clients` 增加 `client_type='first_party'`（或
  `issues_personal_token=1`），不要用“public 就发个人令牌”，否则第三方
  public client 也能拿到全权限令牌。
- `first_party` 客户端同时保留 public + PKCE S256 的校验。
- 个人令牌的 `label` 建议固定为 `Spark ORG Android`，便于在 `/profile`
  的个人令牌列表里识别。
- 不需要 refresh token：个人令牌不过期，撤销即失效。

## 5. App 端现状

| 文件 | 作用 |
| --- | --- |
| `data/SiteWebLogin.kt` | `client_id` / redirect / PKCE / state / `PersonalToken` 编解码 |
| `data/SiteAuthApi.kt` | 登录、2FA、`/oauth/token` 换个人令牌、Bearer `me.json`、撤销令牌 |
| `data/SiteBackend.kt` | 站点账户的 `AccountBackend` 实现 |
| `data/SessionStore.kt` | 加密保存会话、个人令牌、OAuth 待处理 state |
| `data/AccountBackend.kt` | 通用后端接口、`WebLoginRequest`、失败类型 |
| `data/AccountRepository.kt` | UI 与后端之间的门面 |
| `AccountActivity.kt` | 接收 `sparkorg://auth` 回调 |
| `AccountFragment.kt` | 登录 UI、2FA、资料展示、确认登出 |
| `AndroidManifest.xml` | `sparkorg://auth` intent filter、`singleTop` |

App 已经按第 4 节的契约实现：换到 `spark_...` 后，`loadProfile` /
`isSessionValid` 都用 `Authorization: Bearer` 调 `/api/v2/me.json`；登出调用
`/api/v2/me/tokens/{id}/revoke`。

## 6. 自测清单

1. 服务端已实现首方客户端发放个人令牌。
2. 应用内密码登录（无 2FA）→ 显示资料 → 确认登出。
3. 应用内密码 + TOTP / 恢复码 → 显示资料。
4. 浏览器登录（通行密钥）→ 授权 → 回 App → 显示资料。
5. 浏览器点“拒绝” → App 提示已取消。
6. 取消网页登录后再完成浏览器流程 → 应被 state 校验拒绝。
7. 登出后 `/api/v2/me.json` 用旧令牌应返回 401。
8. 用普通账号登录后，确认 `me.json` 的权限就是该账号的实时权限。

## 7. 已知限制

- 自定义 scheme 可被其他应用抢占，但 PKCE + state 保证抢到 code 也无法兑换。
- 个人令牌是长期凭据；丢失时到 `/profile` 的个人令牌列表撤销。
- App 内密码路径保存的是 `spark_admin` 会话 Cookie（也是 v2 身份）；浏览器
  路径保存的是 `spark_...` 个人令牌。两者都能调 `/api/v2`。
