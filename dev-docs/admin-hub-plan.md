# 管理入口分层与论坛管理计划

> 更新时间：2026-11-14  
> 分支：`dev-261106`  
> 状态：管理 Hub 已实现；主页管理沿用现有能力；论坛管理已实现讨论 MVP。
> 状态页（Komari）功能已于 2026-11-17 从本应用剥离，代码移至 `~/Projects/spark-manage-aapp`；本文档不再规划状态页管理。

---

## 0. 本轮已完成

侧栏「管理」不再直接进入内容管理，而是进入新的管理菜单 `AdminHubActivity`：

```text
侧栏「管理」
  └─ 管理菜单
       ├─ 主页        → AdminActivity（已有：新闻 / 联系人 / 开放平台）
       └─ 论坛        → AdminForumActivity（讨论置顶 / 锁定 / 隐藏 / 删除）
```

实现要点：

- `AdminHubActivity`：静态菜单页，两个入口；返回按钮关闭。
- 主页入口打开现有 `AdminActivity`，其标题改为「主页管理」。
- 论坛入口打开 `AdminForumActivity`，使用论坛自己的令牌；未登录时引导到账户页论坛 Tab。
- 侧栏「管理」可见性：主页已登录且具备任一内容编辑权限，或论坛已登录。
- `AdminActivity` 仍会在启动时重新读取实时资料，按权限决定 Tab；Hub 不替代这层校验。

---

## 1. 为什么分服务管理

主页、论坛是两套独立系统（状态页已剥离）：

| 服务 | 系统 | 认证 | 数据 |
| --- | --- | --- | --- |
| 主页 | Spark ORG v2 | `spark_...` 个人令牌 / 会话 | 新闻、联系人、开放平台 |
| 论坛 | Flarum | `/api/token` 论坛令牌 | 讨论、帖子、标签、用户 |

两者权限互不继承。因此管理菜单应分别展示、分别校验，不能用一个“管理员”开关覆盖全部。

---

## 2. 主页管理（已实现）

- 入口：Hub → 主页。
- 权限：`news.edit` / `contact.edit` / `platform.edit`，或 `role == admin`。
- 页面：`AdminActivity`，按权限动态生成新闻 / 联系人 / 开放平台 Tab。
- 编辑：`AdminEditActivity`，语言列表来自 `/api/v2/site.json` 的 `languages`，保存基于 `history.json` 的原始 payload。
- 首页置顶：新闻 Tab 溢出菜单进入 `AdminHomeNewsActivity`。
- 不改动现有行为。

---

## 3. 论坛管理（讨论 MVP 已实现，后续扩展）

### 3.1 目标与当前范围

在 App 内完成常用的 Flarum 管理动作，不要求打开浏览器。

**已实现（MVP）**：

- 讨论：置顶 / 取消置顶、锁定 / 解锁、隐藏 / 恢复、删除；
- 列表：搜索、分页、状态徽标（置顶 / 锁定 / 已隐藏）；
- 操作入口按 Flarum 返回的 `canSticky` / `canLock` / `canHide` / `canDelete` 显示；
- 删除前二次确认；成功后刷新列表。

**后续**：

- 帖子：隐藏 / 恢复、删除；
- 标签：新增、改名、颜色 / 图标、排序、隐藏；
- 用户：查看、启用 / 停用、修改分组；
- 举报 / 审核队列（如果论坛启用了对应扩展）。

### 3.2 认证与权限

- 复用账户页「论坛」Tab 的 Flarum 令牌（`Authorization: Token ...`），**不新增密码存储**。
- 管理权限由 Flarum 用户组决定；App 只根据接口返回的 `can*` 字段 / 管理端点结果展示或拒绝操作。
- 未登录论坛时，管理页显示“请先登录论坛”，按钮跳转账户页论坛 Tab；登录返回后自动加载。
- 若当前论坛账号不是管理员：
  - 列表仍可浏览；
  - 单条没有 `can*` 权限时隐藏「管理」按钮；
  - 服务端 403 时提示无权限。
- 当前 `/api` 里 `canCreateAccessToken` 为 false；不要假设可以创建独立的管理访问令牌。
- 高风险操作（删除讨论、删除用户、批量隐藏）必须二次确认，并显示目标标题 / 用户名。

### 3.3 端点（已用 / 待实测）

Flarum 的写操作与前台共用 JSON:API，管理动作依赖当前账号权限。

**本轮已接入**：

```text
PATCH  /api/discussions/{id}      # attributes: isSticky / isLocked / isHidden
DELETE /api/discussions/{id}
```

**后续（先抓包确认字段）**：

```text
PATCH  /api/posts/{id}
DELETE /api/posts/{id}
GET    /api/tags
POST   /api/tags
PATCH  /api/tags/{id}
DELETE /api/tags/{id}
GET    /api/users
PATCH  /api/users/{id}
DELETE /api/users/{id}
```

注意：

- `isSticky` / `isLocked` 已按 Flarum JSON:API 约定接入，但**仍需用管理员账号在真实论坛验证**；
- `isHidden` 的写字段也需验证，若论坛版本不接受，改为对应隐藏 / 恢复端点；
- Android 的 `HttpURLConnection` 不接受 `PATCH` 方法，`ForumApi` 实际发送
  `POST` + `X-HTTP-Method-Override: PATCH`；已用匿名请求确认论坛会按 PATCH 路由
  （否则会返回 405）；
- 用户停用 / 分组修改、标签 CRUD 的端点与字段必须逐项实测，不要预设；
- 所有请求继续走 `ForumApi` 的同一套：
  - 15 秒超时；
  - 只接受同源 `links.next`；
  - 401 清论坛令牌；
  - 错误 detail 不写日志。
- 分页沿用 `page[limit]` / `page[offset]`。

### 3.4 页面结构（当前）

```text
AdminForumActivity
  ├─ 搜索框
  ├─ 讨论列表（标题 / 作者 / 时间 / 回复数 / 状态徽标）
  └─ 每行「管理」→ 置顶 / 锁定 / 隐藏 / 删除
```

后续再增加 Tab：

```text
AdminForumActivity
  ├─ Tab: 讨论（已实现）
  ├─ Tab: 帖子
  ├─ Tab: 标签
  └─ Tab: 用户
```

- 讨论行：标题、作者、回复数、置顶 / 锁定 / 隐藏状态、最后活动时间。
- 帖子行：所属讨论、作者、楼层、摘要；操作隐藏 / 删除。
- 标签行：名称、slug、主 / 次标签、讨论数、排序；新增 / 编辑对话框。
- 用户行：用户名、显示名、分组、状态；操作需管理员权限。
- 所有成功写操作后：
  - 刷新当前列表；
  - 不触碰主页内容缓存；
  - 论坛前台无缓存，重新进入即可看到变化。

### 3.5 数据层

- `ForumApi` 扩展了讨论管理方法：`updateDiscussion` / `setSticky` / `setLocked` / `setHidden` / `deleteDiscussion`。
- `ForumRepository` 提供对应的写方法，沿用 401 清 token、错误 detail 透传。
- UI 在 `ui/admin/AdminForumActivity.kt` + `AdminForumAdapter.kt`，不把手写 HTTP 放进 Activity。
- 错误映射：
  - 401 → 论坛登录失效，显示登录入口；
  - 403 → 当前论坛账号无管理权限；
  - 400 / 422 → 展示 Flarum detail；
  - 0 → 网络错误 + 重试。

### 3.6 测试清单

- 未登录论坛进入：显示登录提示；登录返回后自动加载。
- 非管理员账号进入：列表可读，无「管理」按钮或操作返回 403。
- 管理员账号：
  - 置顶 / 取消置顶；
  - 锁定 / 解锁；
  - 隐藏 / 恢复；
  - 删除（二次确认）。
- 401 / 403 / 400 / 网络超时的提示。
- 论坛前台能看到管理后的变化。
- 不向主站发送论坛令牌，不把 `spark_...` 发给论坛。

---

## 4. 状态页管理（已移出）

服务器状态（Komari）已从本应用剥离：

- 前台状态页、状态账号、状态地址配置、状态刷新间隔、管理菜单里的状态入口全部移除；
- 相关源码、资源和接入说明放在 `~/Projects/spark-manage-aapp`；
- 后续状态管理作为独立软件开发，不再在本仓库排期。

---

## 5. Hub 后续调整

当前 Hub 只按主页内容权限显示，这是为了保持与旧入口一致。论坛 / 状态管理独立权限真正落地时，需要改为：

```text
canManageHome   = home signed in && has content permission
canManageForum  = forum signed in && forum moderation capability
showManageEntry = canManageHome || forumSignedIn
```

Hub 内每个入口独立判断：

- 无权限的入口隐藏，或显示但进入后提示无权限；
- 不要因为主页无权限就隐藏论坛入口。

论坛管理当前仍从 Hub 进入，但进入后会独立检查论坛登录与 `can*`。

---

## 6. 实施顺序建议

1. 管理 Hub（已完成）。
2. 论坛讨论管理 MVP（已完成）：列表 + 置顶 / 锁定 / 隐藏 / 删除。
3. 用管理员账号在真实论坛验证 PATCH / DELETE 字段；修正隐藏动作。
4. 论坛帖子 / 标签 / 用户管理。
5. 最后把 Hub 可见性改为按服务独立权限。

---

## 7. 约束

- 不修改 `~/Projects/Service-Newsite`；Web / Flarum 侧需要改动时只写需求。
- 不修改、不推送 `main`。
- 不把密码、令牌、Cookie、邮箱写入日志或文档。
- 论坛管理令牌仍只存论坛自己的加密存储；状态管理令牌仍只存状态账户会话。
- 高风险操作必须二次确认。
- 所有管理请求必须在后台线程执行。
