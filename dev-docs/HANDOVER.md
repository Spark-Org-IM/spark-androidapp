# Spark ORG Android — 开发交接（HANDOVER）

> 更新时间：2026-11-17  
> 分支：`dev-261106`  
> 最新提交：剥离服务器状态功能（前台页面、状态账号、状态地址、管理入口），代码移至 `~/Projects/spark-manage-aapp`<br>
> `main` 未改动；`~/Projects/Service-Newsite` 不做任何修改，Web 侧问题只反馈给用户。

---

## 0. 快速状态

### 已完成

- 新闻、联系人、搜索索引全部迁移到 v2 API。
- 账户登录：
  - 应用内密码 + TOTP/恢复码；
  - 系统浏览器 Device Code；
  - 两条路径最终都保存 **v2 个人令牌 `spark_...`**；
  - 令牌名可自定义（Web 端 `/profile` 用于区分设备）。
- 侧栏底部：用户 + 设置一排置底；登录后显示头像和全名。
- 实例地址：同步源 / 主业务 / 论坛服务器 三项配置；新 `services.json` 同步源；自动同步、凭据测试、保存冲突。
- 设置页地址板块改为单行入口，进入新的实例地址页。
- 内容管理（MVP）：侧栏「管理」→ 管理菜单（主页 / 论坛）→ 主页管理；`AdminActivity`（新闻 / 联系人 / 开放平台 Tab）、`AdminEditActivity`（按 `site.json` 语言列表动态生成的编辑表单）；新增 / 编辑 / 删除均走 v2 管理 API；原始 payload 优先取 `history.json`，保留未展示字段与旧语言 key。
- 论坛管理（讨论 MVP）：管理菜单 → 论坛 → 讨论列表；按 Flarum `can*` 标志提供置顶 / 锁定 / 隐藏 / 删除；删除二次确认；未登录论坛时引导到账户页论坛 Tab。帖子 / 标签 / 用户管理仍待后续。
- 新闻体系（Phase 0-4）：
  - 新闻列表改为 `picks` 置顶 → 最新 → 折叠归档三段；置顶不受 `active` 影响；
  - 首页「最新动态」改为读取 `/api/v2/home-news.json` 的 `picks`，为空时隐藏整块；
  - 详情支持 `date.end`、`place.geo` 地图、图片 `alt`/点击原图、原站链接、归档标签；
  - 管理端新增首页新闻 picker（增 / 删 / 上下移动，409 冲突刷新后重试）；
  - 语言解析统一走 `SiteConfigRepository`（`site.json.languages` + 内存/磁盘缓存 + 失败退避）。
- 论坛（Flarum）：
  - 实例地址增加第四项「论坛服务器」（手动 / 自动 / 内置默认）；
  - `services.FORUM` 自动同步；论坛地址变化时清除本机论坛令牌；
  - 独立的 `spark_forum_session` 加密存储，只存 token / userId / 显示名，不存密码；
  - 账户页新增「论坛」Tab，与主页账号并列管理论坛登录；
  - 侧栏「论坛」入口：讨论列表、搜索、标签筛选、分页、讨论详情、回复；
  - 登录发帖：`POST /api/token` 换取独立论坛 token；新帖 / 回复走 Flarum JSON:API；
  - 主标签单选必选，其它标签多选；未登录浏览，登录后才能发帖。

### 尚未完成

- 用户管理 Tab（API 传输层已预留 `AdminApi.listUsers/createUser/...`，UI 未接）。
- 本环境无 JDK/Android SDK，新闻体系、管理与论坛改动尚未编译，需在 CodeOnTheGo 验证。
- 论坛只做只读 + 登录发帖：编辑/删除/点赞/通知/私信/管理均未做；无离线缓存。
- 默认主站 `https://sparkorg.dpdns.org` 的 `/api/v2` 仍 404；按决定暂不改默认值，等新网站 1.0.0 成为主站后统一切换。
- 新闻体系 Phase 5 打磨（本地“新新闻”标记、服务端搜索兜底、最后更新时间）本轮不做。
- Web 侧个人令牌 label 仍写死 `Spark ORG Android`；App 通过 `/api/v2/me/tokens` 二次铸造实现自定义名称（见 7.3）。

### 构建

- 本开发环境没有 JDK/Android SDK，**不能编译**。
- 用户使用 CodeOnTheGo 构建；`b2513b5` 曾构建成功，只有一条 `extractCookie` 警告（已在 `85496b6` 修掉）。
- **本轮新闻体系 + 管理 + 论坛改动尚未在目标机构建**，请先执行 `assembleDebug`，把编译错误反馈回来再修。
- 构建命令：`./gradlew :app:assembleDebug`（或 CodeOnTheGo 的 `assembleDebug`）。
- release 构建已关闭 R8 混淆与资源压缩（开源项目，保留类名/行号，崩溃堆栈可直接读）；`proguard-rules.pro` 保留备用。

---

## 1. 项目与环境

- Android 原生，Kotlin，`minSdk 23`，`targetSdk/compileSdk 36`。
- Material3；没有引入图片库，头像/新闻图片使用自带的 `ImageLoader`。
- 数据层全部是阻塞式 HTTP；调用方必须在后台线程执行。
- 仓库规则：
  - 不修改、不推送 `main`；
  - 允许在 `dev-*` 提交和推送；
  - 不写入密码、令牌、Cookie、邮箱等隐私数据到日志/文档；
  - 不直接修改 Web 仓库。

---

## 2. 关键代码地图

### 内容

| 文件 | 作用 |
| --- | --- |
| `data/SiteApi.kt` | v2 基础地址、语言、分页集合、JSON GET |
| `data/SiteConfigRepository.kt` | `site.json` 语言解析、内存/磁盘缓存、失败退避 |
| `data/NewsRepository.kt` | 新闻列表/详情、首页 picks、三段 feed 排序、缓存、图片对象解析 |
| `data/ContactRepository.kt` | 联系人列表/详情、缓存 |
| `data/ContentCache.kt` | 内容磁盘缓存 + 显式 TTL + `clearAll()` |
| `data/SearchRepository.kt` | 本地全文索引（来源已是 v2） |

### 账户 / 令牌

| 文件 | 作用 |
| --- | --- |
| `data/AccountBackend.kt` | 通用后端接口、`AccountProfile`、`SignInResult`、`WebLogin*` |
| `data/SiteBackend.kt` | 站点登录、2FA、Device Code、个人令牌铸造、资料 |
| `data/SiteAuthApi.kt` | v2 auth / device / me / token HTTP |
| `data/SiteWebLogin.kt` | Device Code 请求、个人令牌 bundle |
| `data/TokenLabelRepository.kt` | 令牌显示名（默认/自定义前缀） |
| `data/SessionStore.kt` | EncryptedSharedPreferences：会话、令牌、Device 待处理 |
| `data/AccountRepository.kt` | 账户列表、登录/登出、资料、地址同步辅助 |
| `AccountActivity.kt` / `AccountFragment.kt` | 账户 UI、2FA、资料、登出确认、令牌名设置 |

### 实例地址

| 文件 | 作用 |
| --- | --- |
| `data/InstanceConfigRepository.kt` | 地址配置、手动/自动、迁移、`autoMain`/`autoForum` |
| `data/InstanceSyncService.kt` | 新 `services.json` 同步（HOME/FORUM）、凭据测试、自动退出、缓存清理 |
| `data/HomeUrlRepository.kt` | 旧单地址兼容门面（主业务地址） |
| `ui/settings/InstanceAddressFragment.kt` | 实例地址编辑页 |
| `ui/settings/SettingsFragment.kt` | 设置页：实例地址单行入口 + 其他设置 |

### 侧栏

| 文件 | 作用 |
| --- | --- |
| `MainActivity.kt` | 抽屉、底部用户/设置行、头像/姓名、管理入口、返回分发 |
| `res/layout/activity_main.xml` | NavigationView + 固定底部一行 + 管理行 |
| `res/menu/activity_main_drawer.xml` | 主菜单项（论坛、搜索等；账户/设置已移出） |
| `ui/widget/FadingTextView.kt` | 超长名字右侧渐隐 |

### 内容管理

| 文件 | 作用 |
| --- | --- |
| `data/AdminApi.kt` | v2 管理传输：站点语言、列表、history raw、公开详情合并 fallback、保存/删除、用户管理预留接口 |
| `ui/admin/AdminHubActivity.kt` | 管理菜单：主页管理 / 论坛管理（已实现讨论 MVP） |
| `ui/admin/AdminActivity.kt` | 主页管理列表、权限 Tab、新增/删除、401/403 处理；新闻 Tab 的溢出菜单进入首页 picker |
| `ui/admin/AdminForumActivity.kt` | 论坛管理：讨论列表、搜索、分页、置顶/锁定/隐藏/删除 |
| `ui/admin/AdminForumAdapter.kt` | 论坛管理讨论行；按 `can*` 显示「管理」 |
| `ui/admin/AdminEntryAdapter.kt` | 管理列表行 |
| `ui/admin/AdminEditActivity.kt` | 动态多语言编辑表单（raw payload 为唯一数据源） |
| `ui/admin/AdminHomeNewsActivity.kt` | 首页置顶 picker：增/删/上下移动、409 冲突刷新 |
| `ui/admin/AdminHomeNewsAdapter.kt` | 置顶行（序号、标题、上移/下移/移除） |
| `res/layout/activity_admin.xml` | 主页管理列表布局 |
| `res/layout/activity_admin_hub.xml` | 管理菜单布局（主页 / 论坛） |
| `res/layout/activity_admin_forum.xml` | 论坛管理布局（搜索 / 列表 / 登录提示） |
| `res/layout/item_admin_forum_discussion.xml` | 论坛管理讨论行 |
| `res/layout/activity_admin_edit.xml` | 编辑页布局 |
| `res/layout/item_admin_entry.xml` | 管理列表行布局 |
| `res/layout/activity_admin_home_news.xml` | 首页 picker 布局 |
| `res/layout/item_admin_home_news.xml` | 首页 picker 行布局 |
| `res/menu/menu_admin.xml` | 管理页溢出菜单（首页新闻，仅新闻 Tab 可见） |
| `dev-docs/admin-hub-plan.md` | 管理 Hub、论坛管理的范围与实施计划 |

### 论坛（Flarum）

| 文件 | 作用 |
| --- | --- |
| `data/ForumSessionStore.kt` | 独立 `EncryptedSharedPreferences`（`spark_forum_session`），只存 token / userId / 显示名 / base |
| `data/ForumModels.kt` | `ForumDiscussion` / `ForumPost` / `ForumTag` / `ForumUser` / `ForumPage` / `ForumException` |
| `data/ForumApi.kt` | Flarum JSON:API 阻塞客户端：列表、搜索、标签、详情、帖子分页、登录、发帖、回复 |
| `data/ForumRepository.kt` | UI 门面；公开读取 401 匿名重试；写操作 401 清 token；本地存储失败上报 |
| `ui/forum/ForumFragment.kt` | 讨论列表、搜索、标签筛选、分页、登录/退出、发新帖入口 |
| `ui/forum/ForumAdapter.kt` | 讨论行（标题、作者、时间、回复数、标签、摘要） |
| `ui/forum/ForumDiscussionFragment.kt` | 讨论详情、帖子分页、回复入口、登录后继续回复 |
| `ui/forum/ForumPostAdapter.kt` | 头信息 + 帖子/系统事件渲染 |
| `ui/forum/ForumComposeDialogFragment.kt` | 发新帖 / 回复对话框 |
| `AccountActivity.kt` / `AccountFragment.kt` | 账户页新增「论坛」Tab：论坛登录 / 退出（复用同一套论坛令牌存储） |
| `res/layout/fragment_forum.xml` | 列表页 |
| `res/layout/fragment_forum_discussion.xml` | 详情页 |
| `res/layout/dialog_forum_compose.xml` | 发帖/回复对话框（主/次标签两组 ChipGroup） |
| `res/navigation/mobile_navigation.xml` | `nav_forum` / `nav_forum_detail` |

### 新闻 UI

| 文件 | 作用 |
| --- | --- |
| `ui/news/NewsFragment.kt` | feed 加载、缓存优先、失败重试 |
| `ui/news/NewsAdapter.kt` | 置顶 / 最新 / 折叠归档三段渲染 |
| `ui/home/HomeFragment.kt` | 首页 picks；为空隐藏标题与列表 |
| `ui/detail/NewsDetailFragment.kt` | 日期范围、geo、图片 alt/原图、原站链接、归档标签 |

---

## 3. 内容 API（v2）

### 3.1 语言

`GET /api/v2/site.json`：

```json
{
  "name": "Spark ORG",
  "apiVersion": "v2",
  "defaultLanguage": "zh-cn",
  "languages": ["en-us", "zh-cn"]
}
```

App 当前 UI 语言只有 en / zh，但 **管理编辑器必须按 `languages` 动态支持所有语言，绝不能硬编码 zh-cn / en-us**。

语言解析统一由 `SiteConfigRepository` 负责：

- 内容请求走 `SiteApi.contentLanguage(context)`：优先 App 语言，其次站点 `defaultLanguage`，再其次 `languages.first()`；
- 管理端 `AdminApi.loadSite()` 强制刷新，失败时回退缓存；
- `site.json` 在磁盘缓存 24 小时；失败后 10 分钟内不再重试，避免默认主站 404 时每次请求都等超时；
- 缓存目录仍按 App 语言分目录（`ContentCache`），不影响切换后的一致性。

### 3.2 集合与详情

```text
GET /api/v2/{lang}/news.json
GET /api/v2/{lang}/news/{slug}.json
GET /api/v2/{lang}/contact.json
GET /api/v2/{lang}/contact/{slug}.json
GET /api/v2/{lang}/platform.json
GET /api/v2/{lang}/platform/{slug}.json
GET /api/v2/{lang}/search.json?q=...&snippet=1
```

- 集合默认 20 条，最大 `limit=100`；`SiteApi.getCollection()` 会跟 `hasMore`/`offset` 拉全量。
- 索引行含 `slug`、`title/name`、`url`、`priority`；新闻另有 `active`、`date`。
- 新闻 `images` 是对象数组：

```json
"images": [{"url": "https://…", "alt": "…"}]
```

- 旧缓存里的图片字符串仍兼容。

### 3.3 首页置顶（home-news）

```text
GET  /api/v2/home-news.json
POST /api/v2/home-news/add      {slug}
POST /api/v2/home-news/remove   {slug}
POST /api/v2/home-news/reorder  {picks:[slug…]}
```

- 公开读取返回 `{max,picks,items}`；持有 `news.edit` 的会话/令牌额外返回 `candidates` 与 `query`；
- 最多 `max=5`；add 重复或已满返回 409；reorder 提交的集合必须是当前 picks 的排列，否则 409；
- **`picks` 是置顶的唯一依据，不再受新闻 `active` 影响**；
- `picks` 为空时首页隐藏新闻块，**不回退全部新闻**；新闻页仍显示其余新闻；
- 排序：置顶按 picks 顺序；其余 `date.start` 倒序；无效日期排后；同时间按 `priority` 升序、再按 `slug`。

### 3.4 基础地址

`HomeUrlRepository.getHomeUrl(context)` 委托 `InstanceConfigRepository.effectiveMain()`：

1. 主业务手动值；
2. 最近同步的 `autoMainUrl`；
3. 内置默认 `https://sparkorg.dpdns.org`。

---

## 4. 账户与令牌

### 4.1 两条登录路径

**密码 + 2FA**

1. `POST /api/v2/auth/login`
2. `twofaRequired:true` → `POST /api/v2/auth/login/2fa`
3. 成功后用会话 Cookie 调 `POST /api/v2/me/tokens {label}` 铸个人令牌；
4. 调 `/api/v2/auth/logout` 注销 Cookie（best effort）；
5. 保存 `{kind:"personal", token, tokenId}`。

**Device Code**

1. `POST /api/v2/auth/device/code {client, label}`；**不传 scopes** = 全部账号权限。
2. 打开 `verification_uri_complete`。
3. 每 `interval` 秒 `POST /api/v2/auth/device/token {device_code}`。
4. 成功返回 `{token, plaintext}`。
5. 若自定义 label 且服务端返回的 `token.label` 不匹配，则用该令牌调 `/api/v2/me/tokens` 重新铸一个带自定义 label 的令牌，再撤销旧的。

### 4.2 权限 / 资料

`GET /api/v2/me.json`（Bearer 或 Cookie）返回：

```json
{
  "user": {
    "username": "…",
    "display_name": "…",
    "role": "admin|user|guest",
    "permissions": ["news.edit", "…"],
    "avatar": "assets/uploads/…",
    "email": "…",
    "preferences": {…},
    "pgp_…": "…"
  }
}
```

App 只展示非隐私字段：用户名、显示名、角色、注册/最近登录、PGP 指纹；**不展示 email / permissions / preferences / PGP 私密材料**。  
管理功能需要在内部使用 `role` 和 `permissions`（不显示）。

### 4.3 令牌 label

- 默认 `Spark ORG Android`。
- 自定义固定前缀：`Spark Android Client - <后缀>`。
- 后缀默认 `Build.MODEL`。
- App 不显示令牌名；Web `/profile` 用来区分设备。
- 已登录令牌不能改名；退出重登才会换新 label。
- 登出自动撤销当前个人令牌（`POST /api/v2/me/tokens/{id}/revoke`）；Cookie 路径调 `/api/v2/auth/logout`。

### 4.4 Device Code scopes

- App **默认不传 `scopes` / `scope`** → 服务端按“全部账号权限”处理。
- 不要添加收窄 UI（当前产品决定）。
- 响应里的 `scopes` 可以忽略。
- 自定义 label 的 re-mint 也未传 scopes，会继承设备令牌的 `[]`，仍是全权限。

---

## 5. 实例地址（已实现）

### 5.1 数据

`InstanceConfigRepository`：

```text
syncUrl            // 必填，默认 https://spark-org-im.github.io/api/services.json
mainUrlOverride    // 空 = 自动
statusUrlOverride  // 空 = 自动
forumUrlOverride   // 空 = 自动
autoMainUrl        // 最近同步成功值，持久化
autoStatusUrl      // 最近同步成功值，持久化
autoForumUrl       // 最近同步成功值，持久化
```

生效：

```text
effectiveMain =
    override ?: autoMain ?: https://sparkorg.dpdns.org

effectiveStatus =
    override ?: autoStatus ?: https://status.sparkorg.dpdns.org

effectiveForum =
    override ?: autoForum ?: https://forum.sparkorg.dpdns.org
```

`normalizeForumUrl()` 复用 `normalizeUrl()` 的协议补全 / 去尾斜杠 / host 校验，
并接受 `https://forum.example.com/api`（归一化为站点根，`ForumApi` 自己拼 `/api`）。

旧数据迁移：`custom_home_url` → main override；`updated_home_url` → autoMain。

### 5.2 同步源（新）

默认：

```text
https://spark-org-im.github.io/api/services.json
```

`GET` 返回：

```json
{
  "home_domain": "sparkorg.dpdns.org",
  "services": {
    "HOME": "sparkorg.dpdns.org",
    "FORUM": "forum.sparkorg.dpdns.org"
  }
}
```

也兼容纯文本 `home.txt` / `domain.txt`（只提供主业务；论坛保持旧值/默认）。
`services.STATUS` 仍可能出现在源里，但本应用已不读取。

**旧的 `api/domain.json` 已 404，不要再用。**

### 5.3 自动同步规则

- 同步**不会填写用户留空的输入框**；只更新 `autoMainUrl` / `autoForumUrl` 和页面上的「当前生效」。
- 主业务有手动值时：只更新 auto 缓存，不改生效地址、不测试、不退出。
- 论坛没有对应的主站凭据，自动同步只更新 `autoForumUrl`；论坛地址实际变化时清除本机论坛令牌（`ForumSessionStore.clear`）。
- 自动地址变化且账户已登录：
  - 旧凭据在新地址可用（主业务 `GET /api/v2/me.json`）→ 直接更新，保留登录；
  - 被拒绝（401/403 等）→ 旧地址尽力撤销/注销，清本地会话，更新地址；
  - 不可达 / 5xx → 保留旧地址和登录，下次再试。
- 主业务生效变化 → `ContentCache.clearAll()`。

### 5.4 保存页面规则（手动保存）

- 保存前展示 diff（含论坛地址）。
- 按**生效地址**判断冲突：
  - 主业务变化 + `home` 已登录 → 拒绝该字段；
  - 论坛变化不参与冲突判断，只清本机论坛令牌。
- 只提供「只保存不冲突项 / 去账号页 / 取消」。
- **保存绝不自动退出**；自动退出只发生在同步动作。
- “去账号页”通过 `AccountActivity.EXTRA_ACCOUNT_ID` 定位 Tab。
- 返回/工具栏返回有未保存改动 → 保存 / 放弃 / 取消。

---

## 6. 管理功能（MVP 已实现）

> 已按本节实现。**不要硬编码双语**：语言列表始终来自 `/api/v2/site.json` 的 `languages`。

### 6.1 入口

- 侧栏增加一个全宽「管理」行，放在底部用户/设置一排的**上方**。
- 仅在以下条件显示：
  - `home` 账户已登录；
  - `/api/v2/me.json` 的 `role == "admin"`，或 `permissions` 含 `news.edit` / `contact.edit` / `platform.edit` 中至少一项。
- 点击关闭抽屉并启动 `AdminHubActivity`（管理菜单），不再直接进入内容列表。
- 不满足条件/退出登录时隐藏。
- 侧栏只决定是否显示；Hub 与 `AdminActivity` 启动后会重新读取资料/权限，并在无权限时退出。

### 6.2 管理 Hub

`AdminHubActivity` 是管理入口的分层菜单：

```text
管理
  ├─ 主页     → AdminActivity（已实现）
  └─ 论坛     → AdminForumActivity（讨论管理 MVP）
```

- 主页入口打开现有 `AdminActivity`；其标题为「主页管理」。
- 论坛入口打开 `AdminForumActivity`：使用论坛令牌，按 `can*` 提供置顶 / 锁定 / 隐藏 / 删除；未登录时引导到账户页论坛 Tab。
- 当前 Hub 可见性：主页权限或论坛已登录；两个管理页各自再校验自己的权限。
- 详细计划见 `dev-docs/admin-hub-plan.md`。

### 6.3 AdminActivity（主页管理，MVP）

已实现：

- 顶部 Tab：`新闻` / `联系人` / `开放平台`（按权限动态显示）。
- 每个 Tab：
  - 列表：slug + 当前语言标题/姓名 + active/priority；
  - 新闻列表分为「已置顶 / 启用 / 禁用」三组：置顶顺序跟 `home-news.json` 的 picks，置顶项不再重复出现在启用/禁用组；
  - 点击进入编辑；
  - 「新增」按钮；
  - 删除前确认。
- 编辑界面是独立 `AdminEditActivity`（字段多，避免列表页过于复杂）。
- 新闻 Tab 右上角溢出菜单「首页新闻」进入 `AdminHomeNewsActivity`：
  - 列表按服务端 picks 顺序显示序号、标题；
  - 上移 / 下移提交完整 picks 数组；移除前确认；
  - add 打开候选列表（仅未置顶项）；
  - 成功后清缓存并重新加载；409 提示“已在别处变化”并刷新。
- 全部使用 v2 管理 API，不操作 Web 仓库。

### 6.4 多语言（**硬性要求**）

**不要编码成双语！** 站点语言由 `/api/v2/site.json` 的 `languages` 决定，未来可能增加语言。

设计：

1. 进入 AdminActivity 时调用 `GET /api/v2/site.json`，读取：
   - `languages`（如 `["en-us","zh-cn"]`）
   - `defaultLanguage`
2. 编辑页为**每个语言**动态生成一组输入：
   - 语言选择器（Tab / Dropdown / 横向滚动）；
   - 字段名与顺序由 kind 决定，但语言列表是数据驱动的；
   - 不要出现 if (lang == "zh-cn") … else if (lang == "en-us") 这类硬编码。
3. 原始内容数据中的语言字段本来就是 map：

```json
{
  "title": { "zh-cn": "标题", "en-us": "Title" },
  "desc":  { "zh-cn": "正文", "en-us": "Body" }
}
```

4. 保存时必须：
   - 更新当前语言列表里的 key；
   - **保留 raw payload 里存在、但当前 `languages` 没有的旧语言 key**（例如站点删过语言、历史数据残留）；
   - 不要用“当前两种语言”重建整个对象。
5. 新建内容：
   - 为当前每个配置语言创建空 map；
   - 允许空字符串；
   - 至少默认语言应有内容（具体校验可由服务端或 App 决定）。
6. 列表/详情展示：
   - 优先使用 App 当前语言；
   - 缺失时回退 `defaultLanguage`；
   - 再缺失时取 map 里第一个非空值。

实现说明：

- `AdminSiteConfig` 保存 `languages` + `defaultLanguage`；`displayLanguage()` 只在 App 语言确实存在于站点列表时使用它，否则回退站点默认语言。
- `AdminEditActivity` 用语言 Spinner 切换；切换前先把当前可见输入写回 `raw`，切回时再从 `raw` 读取，因此任一语言的编辑都不会丢。
- `writeLangValue()` / `ensureLanguageMap()` 支持点号路径（`place.desc`），不会造出字面量 `"place.desc"` key，也不会删除 raw 里已有的其它语言 key。
- 至少默认语言的标题/名称必填（新闻 `title`、平台 `name`）；其它语言允许留空。

### 6.5 每种 kind 的字段

> 语言 map 字段：每个语言一份；标量字段：不随语言变化。

#### 新闻

```json
{
  "title":   { "<lang>": "标题" },
  "desc":    { "<lang>": "正文" },
  "priority": 999,
  "active": true,
  "date": { "accuracy": "day", "start": "YYYY-MM-DD HH:MM:SS", "end": "…" },
  "place": {
    "desc": { "<lang>": "地点" },
    "geo": "lat,long"
  },
  "images": [ { "url": "…", "alt": "…" } ]
}
```

- `date.end`、`place.geo` 可空。
- 编辑时必须保留 raw 里未展示的字段。

#### 联系人

```json
{
  "name": "姓名（不随语言）",
  "title": { "<lang>": "职务" },
  "priority": 999,
  "tel": ["…"],
  "email": ["…"],
  "homepage": [ { "name": "…", "url": "…" } ],
  "telExtra": ["…"],
  "emailExtra": ["…"],
  "social": [ { "name": "…", "url": "…" } ],
  "homepageExtra": [ { "name": "…", "url": "…" } ],
  "pgpFingerprint": "…",
  "pgpKey": "-----BEGIN PGP PUBLIC KEY BLOCK-----…",
  "userId": 123
}
```

- `userId` 是联系人与站内账号的可选关联，v2 公开详情**不返回**它；
- 编辑时从 raw payload 原样保留；
- 如需要修改，增加用户选择器（`GET /api/v2/users.json`，`users.manage`）。

#### 开放平台

```json
{
  "name":   { "<lang>": "名称" },
  "desc":   { "<lang>": "简介" },
  "button": { "<lang>": "按钮文案" },
  "url": "https://…",
  "priority": 999
}
```

### 6.6 获取原始 raw data（关键）

v2 详情是按语言扁平化的，**不能直接拿来编辑再保存**，否则会丢：

- 联系人的 `userId`；
- 新闻的 `date.end`；
- raw 里其他未暴露字段；
- 不在当前语言列表里的旧语言 key。

正确做法：

```text
GET /api/v2/history.json?entity={kind}&slug={slug}
Authorization: Bearer spark_...
```

响应里的每个 op 都有 `payload`（原始 raw data）。取该 slug 最新一条 `payload != null` 的 op，作为编辑基础。  
该接口需要 `history.revert` 权限；管理员具备。  
如果没有历史或没有 payload，退回用 v2 两种/多种语言详情合并，但要在 UI 说明可能丢失未展示字段。

实现：`AdminApi.loadRaw()` 先请求 history；401 → 登录失效；其它失败（含只有编辑权限时的 403）→ 逐语言拉公开详情合并，返回 `complete = false`，`AdminEditActivity` 顶部显示警告。合并只重建公开 API 有的字段：`contact.userId`、未知扩展字段、以及不在站点 `languages` 里的旧语言 key 会丢；`date` 对象是整体复制的，`date.end` 不受影响。

### 6.7 保存 / 删除

保存：

```http
POST /api/v2/{kind}/save
Authorization: Bearer spark_...
Content-Type: application/json

{"slug": "post-slug", "data": { …raw data + 编辑后的字段… }}
```

删除：

```http
POST /api/v2/{kind}/{slug}/delete
Authorization: Bearer spark_...
```

- 新建 slug 必须匹配 `^[a-z0-9]+(?:-[a-z0-9]+)*$`。
- 编辑时 slug 只读。
- 成功后：
  - `ContentCache.clearAll(context)`；
  - 刷新列表；
  - 提示 op（create/update/delete）。服务端对“内容未变化”的保存也返回 200（`changed:false`），App 同样按成功处理。
- 错误：
  - 401 → 登录失效，结束管理界面；
  - 403 → 无权限；
  - 400/409 → 显示服务端 `error.message`。

### 6.8 用户管理（本轮不做，接口已预留）

API 已支持：

```text
GET  /api/v2/users.json
POST /api/v2/users/create {username,password,role?,display_name?}
POST /api/v2/users/{username}/password {password}
POST /api/v2/users/{username}/role {role,permissions?}
POST /api/v2/users/{username}/delete
```

`AdminApi` 已实现对应方法（`listUsers` / `createUser` / `changeUserPassword` / `changeUserRole` / `deleteUser`），但 UI 尚未接入。后续建议单独 Tab，复用 `users.manage` 权限与二次确认。

### 6.9 管理按钮的权限来源

- `AccountProfile.permissions: List<String>`（内部使用，不展示）。
- `SiteBackend.loadProfile` 从 `/me.json` 解析 `permissions`。
- `AccountProfile.hasPermission()`：`role == "admin"` 隐含全部权限，其他人按显式授权判断。
- 侧栏在 `MainActivity.showDrawerProfile` 里用 `ContentKind.values().any { profile.hasPermission(it.permission) }` 控制管理行可见性。
- `AdminActivity` 启动时再次校验（避免旧资料/越权），并按权限动态建 Tab。
- `AdminEditActivity` 只做表单；真正的授权仍由服务端每个请求的 `requireApi()` 裁决。

---

## 7. 已实现功能的细节

### 7.1 内容 v2

- 新闻/联系人/搜索已全部 v2。
- 集合分页：`SiteApi.getCollection` 固定 `limit=100` + `hasMore`/`offset`；任一页失败返回 null，避免缓存截断数据。
- 新闻图片对象 `{url, alt}`；旧缓存字符串兼容。
- `date.accuracy` 支持 `hour/minute/second/day/month/year`。
- 主业务地址变化清内容缓存。

### 7.2 账户

- 密码/2FA 成功后铸个人令牌；失败回退 Cookie。
- 个人令牌保存为加密 JSON bundle。
- 资料读取：Bearer `/api/v2/me.json`；不显示隐私字段。
- 登出：个人令牌撤销；Cookie 注销。
- 账户页令牌名设置：默认/自定义；仅登录前；App 不显示令牌名。

### 7.3 令牌 label 的 Web 依赖

Web 端 device token 目前固定：

```php
Auth::tokenCreate('Spark ORG Android', DeviceCode::scopesOf($fresh), $username, 'personal');
```

所以 App 的自定义 label 采用：

1. 发起 device code 时带上 `label`（服务端目前忽略）；
2. 批准拿到默认 label 的令牌后，用 `/api/v2/me/tokens` 再铸一个自定义 label 的令牌；
3. 撤销旧令牌；
4. 保存新令牌。

副作用：Web `/profile` 会多一条已撤销的默认令牌。若 Web 侧以后支持 `/device/code` 的 label，可跳过二次铸造。

### 7.4 侧栏

- 底部固定一行：用户 + 设置。
- 用户行上方：管理入口，仅当 home 账户有任一内容编辑权限（或为管理员）时显示。
- 未登录：默认 `ic_account` + 「用户」；管理入口隐藏。
- 已登录 home：`avatar` + 全名；无头像保留默认图标。
- 刷新：`MainActivity.onResume` + 抽屉打开。
- 名字：>10 半角；有空格最多 3 行；无空格或 >3 行 → 单行截断 + 右侧渐隐。

### 7.5 新闻体系

- 列表：`NewsFragment` 先渲染缓存，再后台刷新；无缓存且刷新失败显示错误 + 重试按钮。
- 三段结构：`pinned`（picks 顺序，不过滤 active）→ `latest`（其余 active，日期倒序）→ `archived`（其余 inactive，日期倒序，默认折叠）。
- 首页：`HomeFragment` 按 picks 渲染标题 + 日期；`picks` 为空时标题和列表一起隐藏；picks 接口不可达且无缓存时，回退最新 3 条 active 新闻。
- 详情：`date.end` 显示为范围；`place.geo` 点击打开 `geo:`（无地图应用回退 OpenStreetMap）；图片用 `alt` 作 contentDescription 并点击打开原图；`detail.url` 提供“在网站打开”；`active=false` 显示“已归档”。
- 缓存 TTL：新闻列表 20 分钟、home-news 5 分钟、site.json 24 小时；详情按 `date.accuracy`。
- 管理端任何保存/删除/置顶成功后调用 `ContentCache.clearAll()` 并刷新列表。

### 7.6 新闻相关测试清单

- 有 picks：新闻页置顶按菜单顺序，且不重复出现在最新。
- picks 为空：首页新闻块整体隐藏；新闻页仍显示最新/归档。
- picks 含 `active=false`：仍置顶显示。
- 无网络 + 有缓存：列表/首页/详情正常显示，刷新失败不清空。
- 无网络 + 无缓存：新闻页显示错误 + 重试。
- 切换 App 语言：请求 `contentLanguage()` 选出的语言；站点无该语言时回退默认。
- 详情：有 `date.end`、有 `geo`、多图 `alt`、原站链接、归档标签。
- 管理：增/删/上移/下移；第 6 条被禁用；409 冲突提示并刷新；401 结束页面；403 提示无权限。

### 7.7 论坛（Flarum）

- 范围：**只读浏览 + 登录发帖**。不包含编辑、删除、点赞、通知、私信、举报、管理操作。
- 入口：侧栏「论坛」→ `nav_forum`；讨论详情 `nav_forum_detail`。
- 侧栏进入论坛使用干净的 `navigate`（不 restore 旧 back stack），避免发帖后从后台返回时恢复过期状态。
- 列表：`GET /api/discussions?sort=-lastPostedAt&page[limit]=20&page[offset]=0`；
  - 搜索 `filter[q]`；标签筛选 `filter[tag]=<slug>`；
  - 分页跟响应里的绝对 `links.next`，但只接受以当前论坛根开头的 URL（token 不跨主机）；
  - `commentCount` 包含首帖，展示回复数用 `commentCount - 1`；
  - 摘要取 `relationships.firstPost` 指向的首帖（`included.posts` 的 `contentHtml`）。
- 详情：`GET /api/discussions/{id}`；帖子列表用
  `GET /api/posts?filter[discussion]=<id>&sort=number&page[limit]=20&page[offset]=0`
  （`/api/discussions/{id}/posts` 实测 404，不要用）。
- 帖子正文：`attributes.contentHtml`，用 `HtmlCompat` 在原生 TextView 渲染，不启用 WebView。
- 系统事件帖：`contentHtml` 为 null，`content` 是对象；`discussionLocked` /
  `discussionStickied` / `discussionRenamed` 等显示为事件行。
- 登录：**账户页新增「论坛」Tab**（与主页 / 状态并列），调用
  `POST /api/token {identification,password,remember:true}`，成功后保存
  `token` / `userId` / 显示名；认证头 `Authorization: Token <token>`。
  - 只存 token，不存密码；账户页表单提交后立即清空密码。
  - 论坛页 / 讨论页的「登录」按钮跳转到账户页论坛 Tab，不再弹独立登录框。
  - 显示名取 `/api/users/{id}`；失败回退用户名/输入值，不阻塞登录。
- 发帖/回复：
  - 新帖 `POST /api/discussions`，`attributes.title`/`attributes.content` +
    `relationships.tags`；
  - 回复 `POST /api/posts`，`attributes.content` + `relationships.discussion`；
  - 正文按 Markdown 提交，展示用服务端 `contentHtml`；无 Markdown 预览。
- 标签：
  - 主标签 = `position != null`；次标签 = `position == null`（Flarum 约定）；
  - 论坛当前 `maxPrimaryTags=1`、`minPrimaryTags=1`、`maxSecondaryTags=10`；
  - 发帖 UI：主标签单选必选（论坛存在主标签时），其它标签可选多选；
  - 次标签上限未在客户端强制，超限由服务端报错。
- 登录态：
  - 公开读取带过期 token 收到 401 → 清 token → 匿名重试一次，浏览不中断；
  - 写操作 401 → 清 token 并提示重新登录；
  - 论坛 token 与主站 `spark_...` 完全隔离，主站登出不影响论坛；
  - 切换论坛地址清除本机论坛 token；
  - 本地加密存储不可用 → `ForumException.LOCAL_FAILURE`，提示无法安全保存令牌。
- 无离线缓存：每次进入重新请求；论坛不可达只影响论坛页，不影响新闻/联系人/状态。
- 列表与详情都支持下拉刷新；刷新失败时保留已有内容并提示。
- 列表的搜索词和标签在 `onSaveInstanceState` 中保留。

### 7.8 论坛测试清单

- 地址：`services.FORUM` 生效；手动覆盖优先；地址变化清论坛 token；非法地址保存失败。
- 只读：列表、分页、搜索、标签筛选、详情、系统事件帖；游客可浏览。
- 登录：账户页「论坛」Tab 错误密码提示；正确登录显示已登录；退出只清论坛 token。
- 论坛页/讨论页点「登录」能直接打开账户页论坛 Tab；返回后自动刷新并按需继续发帖。
- 发帖：主标签必选且只能一个；其它标签可选；成功后列表/详情刷新。
- 权限：锁定主题/无回复权限在打开编辑器前提示；403 显示服务端 detail。
- 异常：过期 token 浏览自动降级游客；发帖提示重新登录；401/400/网络超时均有可读提示。
- 构建：CodeOnTheGo `./gradlew :app:assembleDebug` 无 Kotlin 编译错误。

### 7.9 论坛管理（讨论 MVP）

- 入口：管理菜单 → 论坛 → `AdminForumActivity`。
- 认证：只使用论坛令牌；未登录时显示登录提示，按钮跳账户页论坛 Tab，返回后自动加载。
- 列表：`ForumRepository.discussions`，支持搜索与 `links.next` 分页；状态徽标显示置顶 / 锁定 / 已隐藏。
- 支持下拉刷新；刷新失败保留当前列表，仅提示错误。
- 操作按 Flarum 返回的 `canSticky` / `canLock` / `canHide` / `canDelete` 显示：
  - 置顶 / 取消置顶：`PATCH /api/discussions/{id}` + `isSticky`；
  - 锁定 / 解锁：`PATCH /api/discussions/{id}` + `isLocked`；
  - 隐藏 / 恢复：`PATCH /api/discussions/{id}` + `isHidden`；
  - 删除：`DELETE /api/discussions/{id}`，二次确认。
- 401 → 清论坛 token 并回到登录提示；403 → 无权限；其它错误展示 Flarum detail。
- Android `HttpURLConnection` 不支持 PATCH，`ForumApi` 用 `POST` + `X-HTTP-Method-Override: PATCH`；已用匿名请求确认论坛按 PATCH 路由。
- **注意**：`PATCH` 字段仍需用管理员账号在真实论坛验证；若论坛版本不接受 `isHidden`，需改为对应隐藏端点。
- 帖子 / 标签 / 用户管理尚未实现。

### 7.10 服务器状态剥离

- 服务器状态（Komari）功能已从本应用移除，准备作为独立软件继续开发。
- 移除内容：`ui/status/*`、`data/Komari*.kt`、`data/MetricsHistoryStore.kt`、状态相关布局/图标/文案、抽屉 `nav_status`、导航图 `nav_status` / `nav_status_detail`、状态账号（`Kind.STATUS`）、实例地址中的「状态服务器」、设置页「状态刷新间隔」、管理菜单「状态页」入口。
- 保留：`services.json` 中 `services.STATUS` 仍可被解析器忽略；`InstanceSyncService` 只同步 HOME / FORUM。
- 代码存放：`~/Projects/spark-manage-aapp`（含源码、资源、中英文案与 `docs/PORTING.md` 接入说明）。
- 本应用不再需要 `status` 账号；已登录过状态账号的旧安装会在升级后自然忽略该会话。

---

## 8. 待办 / 已知限制

1. 管理功能 MVP 已实现；用户管理 UI 仍未做（`AdminApi` 接口已预留）。
2. 本轮新闻体系 + 管理 + 论坛改动尚未在目标机构建；先构建再继续。
3. Web 端 device token label 仍写死；当前靠 App 二次铸造。
4. 密码登录若铸令牌失败会回退 Cookie（老服务器/令牌上限）。
5. `HomeUrlRepository` 仍保留一些未使用的旧方法（`setCustomHomeUrl` 等），可在后续清理。
7. 启动同步在内容预取之前执行；同步失败不会阻塞 App。
8. 自部署实例如果使用 HTTP，Android 的 cleartext 策略可能阻止请求；当前未改 `usesCleartextTraffic`。
9. Device Code scopes 当前不传 = 全部权限；不要添加收窄 UI（产品决定）。
10. 管理编辑必须用 `history.json` 的 raw payload；不要用 v2 扁平详情直接重建。
11. 只有编辑权限（无 `history.revert`）的账号走公开详情合并时，`contact.userId` 等未暴露字段会丢；UI 已警告。
12. 默认主站 `https://sparkorg.dpdns.org` 的 `/api/v2` 仍 404。按已确认决定，暂不改默认值、不做探测回退；等新网站 1.0.0 成为主站后统一切换。当前代码在不可达时优雅降级。
13. 首页 `picks` 是置顶唯一依据，**不要再用 `active` 过滤置顶**；`picks` 为空也不回退全部新闻。
14. 新闻 Phase 5 未做：本地“新新闻”标记、服务端 search 兜底、最后更新时间。
15. 论坛前台只做只读 + 登录发帖：编辑/点赞/通知/私信/举报未做；管理端只做了讨论置顶/锁定/隐藏/删除，帖子/标签/用户未做。
16. 论坛无离线缓存；无 Markdown 预览；次标签上限未在客户端强制。
17. Flarum 返回的服务端校验文案默认英文，App 不翻译 `errors[0].detail`。
18. 论坛管理的 `PATCH /api/discussions/{id}` 字段（`isSticky` / `isLocked` / `isHidden`）仍需用管理员账号在真实论坛验证。见 `dev-docs/admin-hub-plan.md`。
19. 管理菜单当前按「主页内容权限或论坛已登录」显示；论坛管理页会再校验论坛侧的 `can*`。
20. Flarum 的 Pusher / WebSocket push 未接入；当前用下拉刷新手动获取最新内容。接入 push 需要 Pusher 客户端、频道鉴权和后台/前台生命周期处理，单独立项。

---

## 9. 测试清单

### 构建

- `:app:assembleDebug` 成功。
- 无 Kotlin 编译警告/错误。

### 内容 v2

- 新闻列表 39 条、联系人 14 条（以实际站点为准）。
- 新闻详情图片对象能显示。
- 分页 `hasMore` 生效。
- 自定义主页地址后，新闻/联系人跟随新地址。

### 新闻体系

- 新闻页三段：置顶（picks 顺序）→ 最新（日期倒序）→ 归档（默认折叠，日期倒序）。
- 首页 picks：顺序正确；为空时标题与列表都不显示。
- picks 含 inactive 新闻仍置顶。
- 详情：日期范围、geo 地图、图片 alt/点击原图、原站链接、归档标签。
- 断网 + 缓存：列表/首页/详情可读；断网 + 无缓存：新闻页错误 + 重试。
- 管理端置顶 picker：增/删/上移/下移；第 6 条禁用；409 后刷新；401/403 提示正确。

### 账户

- 密码登录（无 2FA、TOTP、恢复码）。
- 浏览器 Device Code 登录、拒绝、取消、过期、杀进程恢复。
- Web `/profile` 能看到对应令牌；登出后令牌失效。
- 自定义令牌名只影响 Web 显示；App 不显示。
- 「论坛」Tab：论坛用户名/密码登录、退出；不影响主页登录；论坛页登录入口直达该 Tab。

### 实例地址

- 设置页单行入口进入。
- 默认主/论坛留空，当前生效来自 `services.json`。
- 主业务已登录时手动保存被拒；“去账号页”定位 Tab；退出后保存成功。
- “立即更新”不填输入框，只更新生效地址。
- 同步源改错 → 保留旧地址/登录。
- 地址变化 → 缓存清理。

### 侧栏

- 未登录/登录后的图标与名字。
- 长名字（有空格 / 无空格）。
- 用户/设置点击行为。

### 管理

- 管理员侧栏按钮出现；非管理员隐藏。
- 侧栏「管理」进入管理菜单；主页入口进入主页管理，标题为「主页管理」。
- 论坛入口进入论坛管理；未登录论坛时显示登录提示，登录返回后自动加载。
- 论坛管理：非管理员无「管理」按钮或 403；管理员可置顶 / 锁定 / 隐藏 / 删除（删除需确认）。
- 论坛列表、讨论详情、论坛管理列表支持下拉刷新；刷新失败不清空已有内容。
- 新闻/联系人/平台列表、新增、修改、删除。
- 新闻列表分组：已置顶（picks 顺序）→ 启用 → 禁用；置顶项不重复；空组不显示。
- 多语言：站点 `languages` 增加/减少时，编辑页动态变化，不硬编码。
- 保存后保留 raw 里未展示字段（contact.userId、news.date.end、旧语言 key）。
- 401/403/400/409 提示。
- 新闻 Tab 溢出菜单仅在新闻 Tab 可见；首页新闻 picker 增删排序正常。

### 论坛

- `forum.sparkorg.dpdns.org` 为默认论坛；`services.FORUM` 可自动同步；手动覆盖优先。
- 地址变化后本机论坛登录被清除；主站账号不受影响。
- 讨论列表、分页、搜索、标签筛选、详情、系统事件帖正常；游客可浏览。
- 登录：错误密码、正确登录、显示名、退出登录（只清论坛 token）。
- 发帖：主标签单选必选，其它标签多选；成功后列表/详情刷新。
- 锁定主题 / 无回复权限在打开编辑器前提示；403 显示服务端 detail。
- 过期 token：浏览自动降级游客；发帖提示重新登录。
- 论坛不可达只影响论坛页，新闻/联系人/状态正常。

---

## 10. Web API 速查

```text
# 语言
GET  /api/v2/site.json

# 内容
GET  /api/v2/{lang}/news.json?limit=100&offset=0
GET  /api/v2/{lang}/news/{slug}.json
GET  /api/v2/{lang}/contact.json
GET  /api/v2/{lang}/contact/{slug}.json
GET  /api/v2/{lang}/platform.json
GET  /api/v2/{lang}/platform/{slug}.json

# 首页置顶
GET  /api/v2/home-news.json
POST /api/v2/home-news/add
POST /api/v2/home-news/remove
POST /api/v2/home-news/reorder

# 账户
POST /api/v2/auth/login
POST /api/v2/auth/login/2fa
POST /api/v2/auth/logout
POST /api/v2/auth/device/code
POST /api/v2/auth/device/token
GET  /api/v2/me.json
POST /api/v2/me/tokens
POST /api/v2/me/tokens/{id}/revoke

# 管理
POST /api/v2/news/save
POST /api/v2/news/{slug}/delete
POST /api/v2/contact/save
POST /api/v2/contact/{slug}/delete
POST /api/v2/platform/save
POST /api/v2/platform/{slug}/delete
GET  /api/v2/history.json?entity={kind}&slug={slug}
GET  /api/v2/users.json
POST /api/v2/users/create
POST /api/v2/users/{username}/password
POST /api/v2/users/{username}/role
POST /api/v2/users/{username}/delete
```

论坛（Flarum，独立主机、独立令牌）：

```text
GET  /api
GET  /api/discussions?sort=-lastPostedAt&page[limit]=20&page[offset]=0
GET  /api/discussions?filter[q]=...
GET  /api/discussions?filter[tag]=<slug>
GET  /api/discussions/{id}
GET  /api/posts?filter[discussion]=<id>&sort=number&page[limit]=20&page[offset]=0
GET  /api/tags
GET  /api/users/{id}
POST /api/token
POST /api/discussions
POST /api/posts
```

论坛认证头：

```http
Authorization: Token <flarum-token>
```

**不要**用论坛令牌访问主站 v2，也不要把 `spark_...` 发给论坛。

管理端点全部接受：

```http
Authorization: Bearer spark_...
Content-Type: application/json
```

个人令牌权限 = 账号实时权限；管理员令牌具备全部管理权限。

---

## 11. 下一步建议顺序

1. 在 CodeOnTheGo 构建本轮提交（管理 Hub + 论坛管理 + 新闻体系 + 论坛），先修编译错误。
2. 用新站地址（`new.sparkorg.dpdns.org`）手动设置主业务地址，验证新闻列表/首页/详情/管理 picker。
3. 验证管理菜单：主页管理入口、论坛管理入口。
4. 用论坛 **管理员账号** 验证讨论置顶 / 锁定 / 隐藏 / 删除；如果 `isHidden` 不生效，按真实论坛请求修正字段。
5. 验证论坛前台：默认地址、列表/搜索/标签、详情、登录、发新帖、回复、退出登录、旧 token 失效。
6. 确认默认主站不可达时的降级行为（错误 + 重试、不崩溃、不写坏缓存）。
7. 视结果决定是否做新闻 Phase 5（本地“新新闻”标记、服务端 search 兜底、最后更新时间）。
8. 用户管理 Tab 单独排期（接口已就绪）。
9. 论坛帖子 / 标签 / 用户管理按 `dev-docs/admin-hub-plan.md` 继续。
10. 等新网站 1.0.0 成为主站后，统一切换默认 `HOME` 与 `services.json`。

---

## 12. 重要原则

- **管理编辑器是多语言，不是双语**：语言列表来自 `/api/v2/site.json`，字段 map 动态生成，保存时保留旧/未知语言 key。
- **管理按服务分层**：主页、论坛是独立系统，权限互不继承；Hub 每个入口独立判断，不能用一个管理员开关覆盖全部。
- **服务器状态已剥离**：不要再把 Komari / 状态账号 / 状态地址加回本应用；代码在 `~/Projects/spark-manage-aapp`。
- **首页置顶只看 `picks`**：不要再用新闻自身的 `active` 决定置顶；`picks` 为空时首页隐藏新闻块，不回退全部新闻。
- **新闻与论坛是两套体系**：新闻只使用站点 v2 API，不抓取论坛、不交叉发布；论坛不可达不影响新闻。
- **不直接改 Web 仓库**：需要 Web 改动时写进反馈。
- **不把令牌/密码/Cookie/邮箱写入日志或文档**。
- **不自动退出用户**：只有地址自动同步的凭据测试允许自动退出；手动保存永远不退出。
- **不修改 `main`**。
