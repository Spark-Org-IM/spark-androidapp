# 论坛（Flarum）接入 — Android 实现与交接

> 更新时间：2026-11-14  
> 分支：`dev-261106`  
> 范围：**只读浏览 + 登录发帖**。不包含编辑、删除、点赞、通知、私信、管理操作。  
> 状态：App 侧已实现，**尚未在目标机编译**（本环境无 JDK / Android SDK）。

---

## 0. 结论

- 论坛是独立的 Flarum 实例：`https://forum.sparkorg.dpdns.org`。
- 2026-11-14 实测：
  - `GET /api` → 200；
  - `GET /api/discussions?sort=-lastPostedAt` → 200（3 条讨论）；
  - `GET /api/tags` → 200（6 个标签）；
  - `GET /api/users` → 403（需要登录，属正常）；
  - `POST /api/token` → 错误凭据返回 401 JSON:API 错误（无 CSRF 前置）。
- 论坛令牌与主站 `spark_...` 个人令牌**完全隔离**，单独加密存储。
- 只保存论坛 token / userId / 显示名；**绝不保存密码**。

---

## 1. 地址管理

### 1.1 配置项

`InstanceConfigRepository` 增加第四组地址：

```text
forum_override   // 手动覆盖；空 = 自动
auto_forum       // 最近一次从服务源同步成功的值
DEFAULT_FORUM_URL = https://forum.sparkorg.dpdns.org
```

生效顺序：

```text
effectiveForum = forumOverride ?: autoForum ?: DEFAULT_FORUM_URL
```

`normalizeForumUrl()`：

- 复用 `normalizeUrl()` 的协议补全、去尾斜杠、host 校验；
- 额外接受 `https://forum.example.com/api`，归一化为站点根
  `https://forum.example.com`（`ForumApi` 自己会拼 `/api`）。

### 1.2 同步源

`services.json`：

```json
{
  "home_domain": "sparkorg.dpdns.org",
  "services": {
    "HOME": "sparkorg.dpdns.org",
    "FORUM": "forum.sparkorg.dpdns.org",
    "STATUS": "status.sparkorg.dpdns.org"
  }
}
```

`InstanceSyncService`：

- `Parsed` / `Outcome` 增加 `forum` / `forumUrl` / `forumChanged`；
- 自动同步只更新 `auto_forum`，**永远不覆盖手动输入框**；
- 论坛令牌不参与主站/状态的凭据探测；
- 生效论坛地址实际变化时：
  - `ForumSessionStore.clear(context)`；
  - 提示“论坛地址已更新（论坛登录已清除）”。

### 1.3 设置页

`ui/settings/InstanceAddressFragment.kt`：

- 新增「论坛服务器」输入框、生效值；
- 校验使用 `normalizeForumUrl()`；
- `Form` / `isDirty()` / diff / 保存 / 同步结果全部包含 forum；
- 手动改论坛地址**不阻止保存**（没有主站凭据冲突），保存时清除本机论坛令牌；
- 设置页摘要显示 Main / Status / Forum 三行。

---

## 2. 数据层

| 文件 | 作用 |
| --- | --- |
| `data/ForumSessionStore.kt` | 独立 `EncryptedSharedPreferences`（`spark_forum_session`），只存 token / userId / displayName / base |
| `data/ForumModels.kt` | `ForumDiscussion` / `ForumPost` / `ForumTag` / `ForumUser` / `ForumPage` / `ForumException` / 时间与纯文本工具 |
| `data/ForumApi.kt` | Flarum JSON:API 阻塞客户端、分页、搜索、标签、登录、发帖 |
| `data/ForumRepository.kt` | UI 门面；401 时清 token，公开读取自动匿名重试 |

### 2.1 论坛令牌存储

- 文件：`spark_forum_session`（与 `spark_sessions` 分离）；
- 值：token、数字 userId、显示名、签发时的论坛根地址；
- `token(context)` 会比对当前 `effectiveForum()` 与存储的 base：
  - 不一致 → 清除旧 token 并返回 null，令牌绝不发往新主机；
- 密码只存在于账户页的论坛登录表单和 `POST /api/token` 请求体：
  - 表单提交后立即清空密码；
  - 不写日志、不写文档、不写 SharedPreferences。

### 2.2 401 处理

- 公开读取：带 token 的请求返回 401 → 清 token → **匿名重试一次**（浏览不中断）；
- 写操作（发帖/回复）：401 → 清 token → 抛出，由 UI 提示“论坛登录已失效”；
- 本地无法写入加密存储：`ForumException.LOCAL_FAILURE`（-1），UI 明确提示无法安全保存令牌。

---

## 3. 实际使用的端点

| 方法 | 路径 | 用途 |
| --- | --- | --- |
| GET | `/api/discussions?sort=-lastPostedAt&page[limit]=20&page[offset]=0` | 讨论列表 |
| GET | `/api/discussions?filter[q]=...` | 搜索 |
| GET | `/api/discussions?filter[tag]=<slug>` | 标签筛选 |
| GET | `/api/discussions/{id}` | 讨论详情（含 included） |
| GET | `/api/posts?filter[discussion]=<id>&sort=number&page[limit]=20&page[offset]=0` | 帖子/回复 |
| GET | `/api/tags` | 标签 |
| GET | `/api/users/{id}` | 登录后取显示名（失败不阻塞登录） |
| POST | `/api/token` | 登录换 token |
| POST | `/api/discussions` | 发新帖 |
| POST | `/api/posts` | 回复 |

**重要**：回复列表必须用 `/api/posts?filter[discussion]=...`；
`/api/discussions/{id}/posts` 实测 **404**，不要再用。

分页跟响应里的绝对 `links.next`，但只接受以当前论坛根开头的 URL，
避免异常响应把令牌带去别的主机。

---

## 4. JSON:API 解析要点

### 4.1 讨论列表

- `relationships.firstPost` 指向首帖；`included.posts` 里取 `contentHtml` 做摘要；
- `commentCount` **包含首帖**，UI 展示回复数用 `commentCount - 1`；
- `included.tags` / `included.users` 用于拼标签和作者；
- `data.attributes.canReply` 是**当前身份**（游客为 false），登录后必须重新拉取详情；
- `isSticky` / `isLocked` 直接展示徽标。

### 4.2 帖子

- 正文：`attributes.contentHtml`（已渲染 HTML，用 `HtmlCompat` 展示，链接可点）；
- 没有 Markdown 源文可用；`attributes.content` 只在系统事件帖里出现；
- `contentType`：
  - `comment` → 普通回复；
  - `discussionLocked` / `discussionUnlocked` / `discussionStickied` /
    `discussionUnstickied` / `discussionRenamed` / 隐藏 / 删除 → 系统事件行；
  - 未识别类型显示通用“论坛操作”；
- 系统事件帖 `contentHtml` 为 null，`content` 是对象（如 `{"locked":true}`），
  `discussionRenamed` 的标题在 `content.title`；
- `editedAt` 存在时展示“编辑于”。

### 4.3 标签与发帖

- 标签分两类（Flarum 约定）：
  - **主标签**：`position` 非 null；
  - **次标签**：`position` 为 null。
- 论坛当前配置：`maxPrimaryTags = 1`、`minPrimaryTags = 1`、
  `maxSecondaryTags = 10`。
- 发新帖 UI 因此拆成两组：
  - 主标签：单选，必选（论坛存在主标签时）；
  - 其它标签：可选，多选。
- 发帖 body：

```json
{
  "data": {
    "type": "discussions",
    "attributes": { "title": "…", "content": "Markdown 正文" },
    "relationships": {
      "tags": { "data": [{ "type": "tags", "id": "1" }] }
    }
  }
}
```

- 回复 body：

```json
{
  "data": {
    "type": "posts",
    "attributes": { "content": "Markdown 正文" },
    "relationships": {
      "discussion": { "data": { "type": "discussions", "id": "11" } }
    }
  }
}
```

- 服务端校验失败时读取 `errors[0].detail` 展示；不记录请求体。

### 4.4 登录

```http
POST /api/token
Content-Type: application/json

{"identification":"用户名或邮箱","password":"…","remember":true}
```

- 成功响应含 `token` 与 `userId`；
- 认证头：

```http
Authorization: Token <flarum-token>
```

- `remember: true` 获取长期 token；
- 不假设存在 revoke 端点：退出登录只清本机 token。

---

## 5. UI

| 文件 | 作用 |
| --- | --- |
| `ui/forum/ForumFragment.kt` | 讨论列表、搜索、标签筛选、分页、登录/退出、发新帖入口 |
| `ui/forum/ForumAdapter.kt` | 讨论行（标题、作者、时间、回复数、标签、摘要） |
| `ui/forum/ForumDiscussionFragment.kt` | 讨论详情、帖子分页、回复入口、登录后继续回复 |
| `ui/forum/ForumPostAdapter.kt` | 头信息 + 帖子/系统事件渲染 |
| `ui/forum/ForumComposeDialogFragment.kt` | 发新帖 / 回复对话框 |
| `AccountActivity.kt` / `AccountFragment.kt` | 账户页「论坛」Tab：论坛登录 / 退出，使用同一论坛令牌存储 |
| `res/menu/activity_main_drawer.xml` | 侧栏「论坛」入口 |
| `res/navigation/mobile_navigation.xml` | `nav_forum` / `nav_forum_detail` |

行为：

- 未登录：可浏览、搜索、看标签；点「发新帖」或「回复」先打开账户页「论坛」Tab；
- 登录成功后返回论坛：
  - 列表/详情重新按登录身份请求（拿到真实 `canReply`）；
  - 若之前是点「发新帖」触发的登录，返回后自动打开发帖框；
  - 若之前是点「回复」触发的登录，详情重新加载后自动打开回复框；
- 锁定主题或无回复权限：在打开编辑器前用 `canReply` / `isLocked` 提示；
- 退出登录：确认后只清本机论坛 token，不影响主站账号；
- 列表/详情无离线缓存，每次进入重新请求；论坛不可达只影响论坛页；
- 列表与详情支持下拉刷新；刷新失败保留已显示内容。

---

## 6. 安全与隐私

- 论坛 token：独立 `EncryptedSharedPreferences`，主站登出不影响论坛；
- 不保存密码；密码不进日志、不进文档、不进备份可见的普通 SharedPreferences；
- 切换论坛地址：清本机论坛 token；
- 分页 `links.next` 做同源校验，token 不跨主机；
- 论坛请求不参与新闻 / 联系人 / 状态数据，也不会把主站 token 发给论坛；
- 论坛内容在原生 TextView 渲染，不启用 WebView，不执行脚本。

---

## 7. 测试清单

### 地址

- [ ] `services.FORUM` 解析为 `https://forum.sparkorg.dpdns.org`
- [ ] 手动 forum 覆盖优先于 auto
- [ ] 无手动、无 auto 时回退 `DEFAULT_FORUM_URL`
- [ ] 自动同步不覆盖手动 forum
- [ ] 地址非法时保存失败并提示
- [ ] 同步源不可达时保留旧 forum 缓存
- [ ] 论坛地址变化后本机论坛登录被清除

### 只读浏览

- [ ] 讨论列表加载、分页（`links.next`）
- [ ] 搜索 `filter[q]`
- [ ] 标签筛选 `filter[tag]`
- [ ] 讨论详情首帖 + 回复
- [ ] 系统事件帖（锁定/置顶/改名）显示为事件行
- [ ] 游客状态不显示可发帖（点击先登录）

### 登录 / 发帖

- [ ] 错误密码提示登录失败
- [ ] 正确登录后显示“已登录：显示名”
- [ ] 新帖：主标签必选且只能一个；其它标签可选
- [ ] 回复：锁定主题 / 无权限时有提示
- [ ] 发帖成功后列表/详情刷新
- [ ] 账户页「论坛」Tab 可登录 / 退出；论坛页与讨论页的登录入口能直接定位到该 Tab
- [ ] 退出登录只清论坛 token，主站仍登录
- [ ] 过期 token：浏览自动降级为游客；发帖提示重新登录
- [ ] 401 / 403 / 400 / 网络超时均有可读提示

### 构建

- [ ] CodeOnTheGo：`./gradlew :app:assembleDebug`
- [ ] 无 Kotlin 编译错误

---

## 8. 已知限制 / 后续

- 不做编辑、删除、点赞、通知、私信、举报、管理操作；
- 无 Markdown 预览；正文按 Markdown 提交，展示用服务端 `contentHtml`；
- 无离线缓存；论坛断网时页面显示错误 + 重试；
- Flarum 的 Pusher / WebSocket push 未接入；当前使用下拉刷新手动更新；接入需要 Pusher 客户端与频道鉴权；
- 次标签上限（`maxSecondaryTags`）未在客户端强制，超限由服务端报错；
- 主标签按 `position != null` 判定（Flarum 约定）；若论坛以后调整标签结构，需要复查；
- 登录后可发帖依赖论坛权限；无权限时服务端 403，App 展示服务端 detail；
- 显示名取 `/api/users/{id}`；该请求失败时回退为用户名/输入值，不阻塞登录；
- 服务端校验文案默认英文（Flarum 语言包决定），App 不翻译服务端 detail。

---

## 9. 参考

- Flarum REST API（1.x）：<https://docs.flarum.org/1.x/rest-api/>
- Flarum Tags 扩展：<https://docs.flarum.org/extensions/tags/>
- 现有实现：
  - `data/InstanceConfigRepository.kt`
  - `data/InstanceSyncService.kt`
  - `data/ForumApi.kt`
  - `data/ForumRepository.kt`
  - `data/ForumSessionStore.kt`
  - `ui/forum/`
- 服务源：<https://spark-org-im.github.io/api/services.json>
