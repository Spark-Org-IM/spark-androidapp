# 账户登录：系统浏览器 OAuth + 应用内密码 / 2FA

## 1. 服务端前置条件（必须）

OAuth 客户端是 **public client**：APK 不能保存 `client_secret`，所以服务端必须强制 PKCE S256。

在站点后台创建客户端（管理面板 `/admin/oauth/clients/create`，或
`POST /api/v2/oauth/clients/create`）：

| 字段 | 值 |
| --- | --- |
| `client_id` | `spark-android` |
| `client_type` | `public` |
| `redirect_uri` | `sparkorg://auth` |
| `notes` | `Spark ORG Android App`（任意） |

要求：

- `redirect_uri` 是**精确匹配**，必须与 `SiteOAuth.REDIRECT_URI` 及
  `AndroidManifest.xml` 中的 intent filter 完全一致。
- 客户端不存在时，浏览器打开 `/oauth/authorize` 会直接显示
  `{"error":"invalid_client"}`，应用无法完成登录。
- 修改 `client_id` 时，同时改
  `app/src/main/java/org/sparkorg/sparkorg/data/SiteOAuth.kt` 中的
  `CLIENT_ID`。

## 2. 登录方式

### A. 系统浏览器 OAuth（推荐，能使用通行密钥）

1. App 生成一次性 `state` 与 PKCE `code_verifier`，把两者加密保存到
   `SessionStore`（`oauth_pending_home`）。
2. 用 `Intent.ACTION_VIEW` 打开
   `{主页地址}/oauth/authorize?client_id=…&redirect_uri=sparkorg%3A%2F%2Fauth&response_type=code&scope=profile&state=…&code_challenge=…&code_challenge_method=S256`。
3. 用户在系统浏览器里登录（可用通行密钥 / 密码自动填充），在授权页点“授权”。
4. 服务端 302 到 `sparkorg://auth?code=…&state=…`，Android 根据 intent filter
   拉起 `AccountActivity`。
5. App 校验 `state`，用 `code + code_verifier + client_id` 换 token。
6. 保存 token bundle（access / refresh / expiresAt）到 `SessionStore`。
7. 用 `Authorization: Bearer` 调 `/oauth/userinfo` 显示非隐私资料。

不使用 WebView：通行密钥、浏览器密码管理器和自动填充都依赖系统浏览器。

### B. 应用内账号密码 + 2FA

1. `POST /api/v2/auth/login {username, password}`。
2. 返回 `twofaRequired:true` 时，应用内弹出验证码输入框，
   `POST /api/v2/auth/login/2fa {code}`（6 位 TOTP 或恢复码）。
3. 2FA 会重新生成 session id，保存**第二步响应**里的 `spark_admin` Cookie。
4. 用 Cookie 调 `/api/v2/me.json` 显示非隐私资料。

## 3. 登录后显示内容

只显示：

- 用户名
- 显示名（与用户名不同时）
- 角色
- 注册时间 / 最近登录时间 / PGP 指纹（仅 Cookie 会话接口提供）

**不显示**：邮箱、权限位、preferences、PGP 公钥内容、access/refresh token。

OAuth 的 `/oauth/userinfo` 也会返回 `email`，客户端代码有意忽略。

## 4. 登出

1. 先弹确认对话框。
2. OAuth 会话：分别撤销 access token 与 refresh token（`/oauth/revoke`，
   public client 只需 `client_id`）。
3. Cookie 会话：调用 `/api/v2/auth/logout`。
4. 无论服务端调用是否成功，都清除本地加密存储。

## 5. 令牌刷新

- access token 有效期 1 小时，提前 60 秒刷新。
- 刷新会**轮换 refresh token**；新 bundle 立即写回 `SessionStore`。
- `/oauth/userinfo` 返回 401 时再尝试刷新一次。

## 6. 代码位置

| 文件 | 作用 |
| --- | --- |
| `data/SiteOAuth.kt` | 客户端配置、PKCE、state、token bundle 编解码 |
| `data/SiteAuthApi.kt` | 登录 / 2FA / OAuth token / refresh / revoke / userinfo HTTP |
| `data/SiteBackend.kt` | 站点账户的 `AccountBackend` 实现 |
| `data/SessionStore.kt` | EncryptedSharedPreferences：会话与 OAuth 待处理状态 |
| `data/AccountBackend.kt` | 通用后端接口、`WebLoginRequest`、失败类型 |
| `data/AccountRepository.kt` | UI 与后端之间的门面 |
| `AccountActivity.kt` | 接收 `sparkorg://auth` 回调并派发给首页 Fragment |
| `AccountFragment.kt` | 登录 UI、2FA、资料展示、确认登出 |
| `AndroidManifest.xml` | `sparkorg://auth` intent filter、`singleTop` |

## 7. 自测清单

1. 服务端已创建 `spark-android` public client。
2. 应用内密码登录（无 2FA）→ 显示资料 → 登出确认 → 已登出。
3. 应用内密码登录（TOTP）→ 应用内输入验证码 → 显示资料。
4. 应用内密码登录（恢复码）→ 应用内输入恢复码 → 显示资料。
5. 网页登录：系统浏览器打开 → 通行密钥/密码登录 → 授权 → 自动回到 App →
   显示资料。
6. 网页登录时在浏览器点“拒绝” → App 提示已取消。
7. 网页登录后不返回 App，直接点“取消网页登录”，再完成浏览器流程 → App
   应拒绝（state 已清除）。
8. 登出后检查服务端 token 已撤销（`/oauth/userinfo` 返回 401）。
9. access token 过期后（或手动改短 TTL）重新打开账户页 → 自动刷新成功。

## 8. 已知限制

- 自定义 scheme（`sparkorg://auth`）理论上可被其他应用抢占；PKCE + state
  能保证抢到 code 也无法兑换。更严格的做法是改用 HTTPS App Links。
- 浏览器是否自动跟随 302 到自定义 scheme 取决于浏览器实现；主流浏览器
  在用户主动点击授权后会拉起应用。
- 应用未内置任何 `client_secret`，服务端必须把该客户端登记为 `public`。
