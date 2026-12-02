# 新闻处理体系（News Pipeline）计划

> 状态：计划，未实现  
> 日期：2026-11-14  
> 分支：`dev-261106`  
> 范围：Android 新闻子系统  
> 数据源：站点 v2 新闻 API  
> 明确边界：**新闻和论坛是两套体系。论坛（Flarum）不参与新闻数据、排序、缓存和管理。**
>
> 2026-11-18 更新：本文档中的管理端（`AdminActivity` / `AdminEditActivity` /
> 首页新闻 picker）已迁出到 `~/Projects/spark-manage-aapp`。本应用只剩新闻浏览；
> 下文的管理端章节仅作为历史设计记录。

---

## 1. 目标

把新闻从“能显示的列表”升级为一条完整、可预测的处理链：

1. **单一数据源**：所有新闻数据来自站点 v2 API，不抓论坛、不解析网页。
2. **顺序正确**：首页 picks（最多 5 条）按清单顺序置顶；其余新闻按日期倒序；归档新闻单独分组。
3. **多语言安全**：语言列表来自 `/api/v2/site.json`；App 语言不存在时回退站点默认语言；不硬编码 zh-cn / en-us 作为唯一可能。
4. **离线优先**：列表、置顶清单、详情都有缓存；网络失败时保留旧数据，不显示半截列表。
5. **详情完整**：HTML 正文、日期精度、结束日期、地点/坐标、图片 alt、原站链接都能正确呈现。
6. **管理闭环**：新闻 CRUD + 首页新闻 pick 的增删排序；保存后缓存失效并刷新。
7. **可测试**：排序、合并、picks 解析写成纯函数，能用固定 JSON 做单元测试。

## 2. 非目标（本轮不做）

- 不做论坛/Flarum 的新闻抓取或交叉发布。
- 不改 Web 端新闻编辑器；只消费它产出的 v2 API。
- 不做服务端推送；最多做本地“有新新闻”标记。
- 不做用户管理。
- 不引入新的新闻字段或数据库表；只使用现有 API。

---

## 3. 现状与缺口

| 能力 | 现状 | 缺口 |
| --- | --- | --- |
| API 基地址 | `DEFAULT_HOME_URL = https://sparkorg.dpdns.org` | 该域名的 `/api/v2/site.json` 实测 **404**；可用 API 在 `https://new.sparkorg.dpdns.org` |
| 新闻列表 | `NewsRepository.loadNews()` 拉全量并缓存 | 只取索引字段；没有置顶清单；排序依赖服务端 priority |
| 新闻排序 | 服务端按 `priority` 升序 | 站点新闻页实际是 **picks 置顶 + 其余按日期倒序**；App 未实现 |
| 首页置顶 | 无 | 没有调用 `/api/v2/home-news.json` |
| 首页头条 | `HomeFragment` 取前 3 条 active | 取的是 priority 前 3，不是 picks；空 picks 时行为未定义 |
| 归档新闻 | `active=false` 折叠分组 | 组内仍按 priority；应改为日期倒序 |
| 新闻详情 | 标题/日期/地点/正文/图片 | `date.end` 未显示；`place.geo` 不可点；图片 alt 未使用；原站 `url` 未使用 |
| 语言选择 | `SiteApi.apiLanguage()` 固定 en/zh | 未读取 `site.json.languages`；站点语言变化时会请求不存在的语言 |
| 缓存 | 列表 1 小时；详情按 date.accuracy | 缓存 key 不含基地址；picks 无缓存；无“上次成功刷新”状态 |
| 搜索 | 本地索引，标题 + 正文 | 详情逐条拉取；HTML 去标签较粗糙；不区分置顶 |
| 管理 CRUD | 已有新闻新增/编辑/删除 | 字段基本齐全（priority/active/date/place/images） |
| 管理置顶 | 无 | 没有首页新闻 pick 的增/删/排序 UI |
| 错误状态 | 列表失败回退缓存；详情有重试 | 没有区分 401/403/5xx；没有“离线/数据过期”提示 |
| 测试 | 无测试目录 | 排序/合并/picks 逻辑没有固定用例 |

### 3.1 基地址现状（已确认：暂不改默认值）

`https://sparkorg.dpdns.org/api/v2/site.json` 实测返回 nginx 404；  
`https://new.sparkorg.dpdns.org/api/v2/site.json` 实测 200。

**已确认的决定**：暂不修改默认主站 `DEFAULT_HOME_URL`，也不做 App 内部探测回退。  
等新网站 1.0.0 正式成为主站后，再统一把 `HOME` / 默认主站切到新站。  
因此当前版本的新闻体系必须做到：

- 基地址仍然只读 `InstanceConfigRepository.effectiveMain(context)`；
- v2 API 不可达时，列表/详情/首页都优雅降级（缓存优先，无缓存显示可重试提示）；
- 不在代码里写死 `new.sparkorg.dpdns.org`，也不猜测 API 地址。

这样用户手动把主站地址设为新站时，新闻体系立即可用；默认配置下则等待 1.0.0 切换。

---

## 4. API 契约（已实测）

### 4.1 站点配置

```http
GET /api/v2/site.json
```

```json
{
  "name": "Spark ORG",
  "apiVersion": "v2",
  "defaultLanguage": "zh-cn",
  "languages": ["en-us", "zh-cn"],
  "endpoints": { "...": "..." }
}
```

用途：
- 语言列表和默认语言；
- 判断当前基地址是否真的是 v2 API；
- 管理端语言下拉。

### 4.2 新闻索引

```http
GET /api/v2/{lang}/news.json?limit=100&offset=0
GET /api/v2/{lang}/news.json?active=true
GET /api/v2/{lang}/news.json?active=false
GET /api/v2/{lang}/news.json?q={query}
```

```json
{
  "endpoint": "/api/v2/{lang}/news.json",
  "apiVersion": "v2",
  "lang": "zh-cn",
  "kind": "news",
  "count": 7,
  "total": 7,
  "limit": 100,
  "offset": 0,
  "hasMore": false,
  "items": [
    {
      "slug": "revert-domain",
      "date": { "accuracy": "day", "start": "2026-09-25 00:00:00" },
      "title": "…",
      "url": "/news#news-revert-domain",
      "priority": -1,
      "active": true
    }
  ]
}
```

说明：
- 索引行**没有** `desc` / `images` / `place`；详情再请求单条。
- 服务端按 `priority` 升序；`priority` 越小越靠前。
- `active` 和 `q` 是服务端过滤参数；`q` 模糊匹配标题/描述/名称。
- `hasMore` 决定是否继续翻页；App 现有 `SiteApi.getCollection` 已处理。

### 4.3 新闻详情

```http
GET /api/v2/{lang}/news/{slug}.json
```

```json
{
  "slug": "revert-domain",
  "date": {
    "accuracy": "day",
    "start": "2026-09-25 00:00:00",
    "end": "2026-09-26 00:00:00"
  },
  "title": "…",
  "desc": "HTML 片段，可能含 <br> / <a> / <strong> / <em> / <del>",
  "url": "/news#news-revert-domain",
  "priority": -1,
  "active": true,
  "place": { "desc": "全世界", "geo": "40.82,111.75" },
  "images": [ { "url": "https://…", "alt": "…" } ]
}
```

说明：
- `date.end` 可选；只有 raw payload 里存在时才返回。
- `place.geo` 可选，格式 `lat,long`。
- `images` 是对象数组；旧缓存里可能是字符串，解析要兼容。
- `desc` 是 HTML，不是 Markdown。

### 4.4 首页新闻 picks

```http
GET /api/v2/home-news.json
GET /api/v2/home-news.json?q={query}        # 仅 news.edit，过滤候选
```

匿名 / 普通用户：

```json
{
  "max": 5,
  "picks": ["revert-domain", "spark-conf-26-9"],
  "items": [
    { "slug": "revert-domain", "title": "…" },
    { "slug": "spark-conf-26-9", "title": "…" }
  ]
}
```

持有 `news.edit` 时额外返回：

```json
{
  "candidates": [
    { "slug": "…", "title": "…", "used": false }
  ],
  "query": "…"
}
```

语义：
- `picks` 是库中保存的 slug 顺序；`items` 是能解析到的挑选（悬空 slug 被跳过）。
- 最多 5 条；为空时首页显示空态，**不回退到全部新闻**。
- 置顶完全由 `picks` 决定，**不再受新闻自身的 `active` 影响**：即使条目的 `active=false`，只要在 `picks` 里就照常置顶。
- 首页和新闻页都按 `picks` 顺序置顶这 5 条；新闻页其余条目按日期倒序。

写操作（均需 `news.edit`）：

```http
POST /api/v2/home-news/add
Body: { "slug": "…" }
```

```http
POST /api/v2/home-news/remove
Body: { "slug": "…" }
```

```http
POST /api/v2/home-news/reorder
Body: { "picks": ["…", "…"] }
```

结果：`{ changed, slug?, picks, items, max }`  
错误：
- `400` 参数非法；
- `401` 未登录；
- `403` 无 `news.edit`；
- `404` add 时没有匹配的新闻；
- `409` add 重复/已满 5 条；reorder 提交的不是当前清单的排列。

### 4.5 搜索

```http
GET /api/v2/{lang}/search.json?q={query}&snippet=1
```

返回 `groups.news.items[]`，每条含索引字段 + `snippet`。  
App 当前保留本地索引（离线可搜），本计划不强制切换；可作为“搜索不到本地索引时”的兜底。

### 4.6 管理端（已有）

```http
GET  /api/v2/history.json?entity=news&slug={slug}
POST /api/v2/news/save          { "slug": "…", "data": { …raw… } }
POST /api/v2/news/{slug}/delete
```

权限：
- save / delete / home-news：`news.edit`；
- history：`history.revert`（没有时走公开详情合并，UI 已警告可能丢字段）。

### 4.7 错误模型

- `401` 登录失效；
- `403` 无权限；
- `400` 参数非法；
- `404` 不存在；
- `409` 冲突（重复/已满/reorder 集合变化）；
- `0` / 网络异常：不可达；
- `5xx`：服务端错误。

管理端错误信息优先取服务端 `error.message`。

---

## 5. 数据模型

建议在 `data/` 下新增或扩展：

```kotlin
data class NewsDate(
    val start: String,
    val accuracy: String,
    val end: String? = null
)

data class NewsSummary(
    val slug: String,
    val title: String,
    val date: NewsDate?,
    val displayDate: String,
    val url: String,
    val priority: Int,
    val active: Boolean
)

data class NewsImage(
    val url: String,
    val alt: String
)

data class NewsDetail(
    val slug: String,
    val title: String,
    val descHtml: String,
    val date: NewsDate?,
    val placeDesc: String,
    val placeGeo: String,
    val images: List<NewsImage>,
    val url: String,
    val priority: Int,
    val active: Boolean
)

data class HomeNews(
    val max: Int,
    val picks: List<String>,
    val items: List<HomeNewsItem>,
    val candidates: List<HomeNewsCandidate> = emptyList()
)

data class HomeNewsItem(val slug: String, val title: String)

data class HomeNewsCandidate(
    val slug: String,
    val title: String,
    val used: Boolean
)

/** 新闻页最终要渲染的三段。 */
data class NewsFeed(
    val pinned: List<NewsSummary>,
    val latest: List<NewsSummary>,
    val archived: List<NewsSummary>
)
```

规则：
- `pinned` 只包含 `picks` 里、且能在 `items` 或新闻列表里解析到的条目；顺序严格按 `picks`，不按 `active` 过滤。
- `latest` 是未被 pick 的 active 新闻，按 `date.start` 倒序；`date` 无效的排到最后。
- `archived` 是未被 pick 的 inactive 新闻，同样按日期倒序。
- 同一天/同一时间用 `priority` 升序、再按 `slug` 字典序兜底，保证顺序稳定。
- 如果 pinned 条目本身是 inactive：仍然置顶显示，列表行不加“已归档”标记（置顶由 picks 决定）；详情页仍可显示归档状态。
- 如果 `picks` 为空：`pinned` 为空；首页隐藏新闻块，新闻页仍显示其余新闻。

---

## 6. 处理流水线

### 6.1 取数顺序

```text
1. resolveBaseUrl()          // effectiveMain，必要时校验 /api/v2/site.json
2. resolveLanguage()         // site.json.languages + App 语言 + defaultLanguage
3. 并行请求：
   a. GET /api/v2/{lang}/news.json (limit=100, 跟随 hasMore)
   b. GET /api/v2/home-news.json
4. 校验 + 归一化
5. 合并、去重、排序
6. 写缓存（列表 + picks 分开）
7. 返回 NewsFeed
```

失败策略：
- 列表失败、picks 成功：用缓存的列表 + 新 picks；没有缓存则报错。
- 列表成功、picks 失败：用缓存的 picks；没有缓存则按纯日期排序。
- 两者都失败：用缓存；没有缓存则显示错误 + 重试。
- **任何一页列表失败都不写缓存**（避免缓存截断列表）。
- 不做指数退避重试；只提供手动重试。

### 6.2 排序算法（纯函数，便于测试）

```kotlin
fun buildFeed(
    list: List<NewsSummary>,
    home: HomeNews?
): NewsFeed {
    val bySlug = list.associateBy { it.slug }
    val pinned = home?.picks.orEmpty()
        .mapNotNull { bySlug[it] ?: home?.items?.firstOrNull { i -> i.slug == it }?.toSummary() }
        .distinctBy { it.slug }

    val pinnedSlugs = pinned.map { it.slug }.toSet()
    val rest = list.filter { it.slug !in pinnedSlugs }

    return NewsFeed(
        pinned = pinned,
        active = rest.filter { it.active }.sortedWith(newsDateDesc),
        archived = rest.filterNot { it.active }.sortedWith(newsDateDesc)
    )
}
```

`newsDateDesc`：
1. `date.start` 解析成功且较新在前；
2. 日期缺失/非法排后；
3. 同时间按 `priority` 升序；
4. 再按 `slug` 字典序。

### 6.3 缓存

新增 key：
- `KEY_HOME_NEWS = "home_news"`；
- 列表继续用 `KEY_NEWS_LIST`；
- 详情继续用 `KEY_NEWS_ITEM + slug`。

缓存规则：
- 缓存目录按语言分（沿用 `ContentCache`）。
- **key 需要带基地址**，或至少在基地址变化时 `clearAll()`（现有逻辑已会清）。
- 新闻列表 TTL 建议 15–30 分钟；picks TTL 建议 5–10 分钟（picks 变化比新闻频繁）。
- 详情 TTL 继续按 `date.accuracy`；`date.end` 不改变 TTL。
- 保存/删除/置顶操作成功后：`ContentCache.clearAll()` + 重新拉列表和 picks。
- 缓存读取失败/损坏：删除该 key，回退网络，不崩溃。

### 6.4 语言

新增 `SiteConfigRepository`（或扩展 `SiteApi`）：
- 内存缓存 + 磁盘缓存 `site.json`，TTL 1 天；
- `resolveContentLanguage(context)`：
  1. 读取 App 语言（en / zh / system）；
  2. 映射到 BCP-47（en-us / zh-cn）；
  3. 如果站点 `languages` 包含它，返回它；
  4. 否则返回 `defaultLanguage`；
  5. 再否则返回 `languages.first()`；
  6. 都失败时回退当前硬编码映射，保证旧行为可用。
- 这样站点将来加语言/改默认语言时，新闻不会请求到不存在的语言段。

---

## 7. UI 设计

### 7.1 新闻 Tab（`NewsFragment` + `NewsAdapter`）

结构：

```text
[置顶]
  ★ 新闻 A       2026-09-25
  ★ 新闻 B       2026-09-24
[最新]
  新闻 C         2026-09-20
  新闻 D         2026-08-09
[归档（5）  >]
  （展开后按日期倒序）
```

要求：
- 有 picks 时才显示“置顶”分组；置顶行加星标/“置顶”标签。
- 置顶行不重复出现在“最新”里。
- “最新”和“归档”都按日期倒序，不再按 priority。
- “归档”保留现有折叠交互，默认折叠，展开状态在进程内保留。
- 下拉刷新（`SwipeRefreshLayout`）或现有静默刷新；刷新失败不清空列表。
- 空态：
  - 没有任何新闻：显示 `news_empty`；
  - 只有 picks：只显示置顶；
  - 列表请求失败且无缓存：显示错误 + 重试。
- 顶部可选显示“最后更新：HH:mm”，让用户知道缓存新旧。

### 7.2 首页（`HomeFragment`）

- 改为读取 `HomeNews.picks`，最多显示 `max` 条（当前 5）。
- 顺序严格按 picks。
- picks 为空：隐藏新闻块（站点是空态；App 首页隐藏更干净，见第 13 节）。
- picks 请求失败：使用缓存 picks；没有缓存则回退到 active 新闻前 3 条，并在日志中记录降级（不要在 UI 上制造空白）。
- 首页不再用 `priority` 取前 3。

### 7.3 详情（`NewsDetailFragment`）

- 标题、正文、日期、地点、图片沿用现有原生渲染。
- 日期：
  - 只显示 `date.start` 时：`Published: 2026-09-25 (date)`；
  - 有 `date.end` 时：`2026-09-25 – 2026-09-26 (date)`；
  - `accuracy` 继续裁剪到对应精度。
- 地点：
  - `place.desc` 显示；
  - `place.geo` 存在时整行可点，打开地图 Intent（`geo:lat,long?q=lat,long(label)`），没有地图应用则回退浏览器。
- 图片：
  - 使用 `alt` 作为 contentDescription；
  - 点击图片可选打开全屏/浏览器；本轮至少支持点击打开原图 URL。
- 原站链接：
  - Toolbar 菜单或正文底部提供“在网站打开”，使用 `detail.url` 解析为绝对地址。
- `active=false`：可选显示“已归档”标签；不隐藏详情。
- HTML：
  - 继续 `Html.fromHtml` + 链接绝对化；
  - 增加 `<br>` 换行和实体解码检查；
  - 不执行脚本，不加载远程 HTML 到 WebView。

### 7.4 搜索（`SearchFragment` / `SearchRepository`）

- 保持本地索引；新闻条目包含标题、日期、正文纯文本、地点。
- 归档新闻仍可搜索；结果可加“归档”标记（可选）。
- `toPlainText()` 增加 HTML 实体解码（`&amp;` / `&lt;` / `&gt;` / `&quot;` / `&#39;`）。
- 如果本地索引为空且网络可用，可调用 `/api/v2/{lang}/search.json?q=&snippet=1` 作为兜底（可选）。

### 7.5 字符串

新增/调整：
- `news_pinned`（置顶）
- `news_section_latest`（最新）
- `news_archived_badge`（已归档）
- `news_last_updated`（最后更新：%1$s）
- `news_open_on_site`（在网站打开）
- `news_detail_date_range`（%1$s – %2$s）
- `news_detail_archived`（已归档）
- `news_refresh_failed`（刷新失败，显示缓存）
- 中英文同步；不要只加英文。

---

## 8. 管理端

### 8.1 现有新闻 CRUD（保留）

`AdminEditActivity` 已支持：
- `title` / `desc` 多语言；
- `priority`；
- `active`；
- `date.accuracy` / `date.start` / `date.end`；
- `place.desc` / `place.geo`；
- `images`；
- raw payload 保留未展示字段。

需要补的校验（不改变保存协议）：
- `date.start` 为空时不要创建 `date` 对象（现有逻辑已大致如此，复核）；
- `date.end` 只有在 start 存在时写入；
- `accuracy` 必须是接口允许的值；
- `priority` 非法输入回退 999；
- `active` 默认 true（新建时）；
- slug 仍由服务端校验，App 只做基础提示。

### 8.2 首页新闻 picker（新增）

入口：
- `AdminActivity` 新闻 Tab 的 Toolbar 菜单“首页新闻”；
- 或者新闻列表顶部一行“首页置顶 2/5”，点击进入。

建议新增 `AdminHomeNewsActivity`：

```text
Toolbar: 首页新闻
[当前置顶 2/5]
  1. 新闻 A        [↑] [↓] [移除]
  2. 新闻 B        [↑] [↓] [移除]
[添加新闻]
  搜索框: [________]  （news.edit 时 ?q= 过滤候选）
  候选列表:
    新闻 C   [添加]
    新闻 D   [已添加]
```

行为：
- 读取 `GET /api/v2/home-news.json`；有 `news.edit` 时会带 `candidates`。
- 添加：`POST /home-news/add {slug}`；成功后刷新；409 显示“已在清单/已满 5 条”。
- 移除：`POST /home-news/remove {slug}`；幂等。
- 排序：
  - 简单方案：上/下按钮，每次移动后提交完整 `picks` 到 `/reorder`；
  - 或 `ItemTouchHelper` 拖拽，松手后提交；
  - 409 时提示“清单已在别处变化”，重新拉取。
- 达到 `max` 后禁用“添加”。
- 权限：仅 `news.edit` 或 admin 显示入口；`AdminActivity` 已有权限判断。
- 返回后：`ContentCache.clearAll()`，刷新新闻列表和首页 picks。

### 8.3 操作后的缓存

任何管理写操作成功后：
- 清 `ContentCache`（现有逻辑）；
- 清 picks 的内存/磁盘缓存；
- 重新拉列表；
- 如果首页可见，通知刷新（可以通过 `onResume` + 版本号，或简单的本地广播）。

---

## 9. 错误与状态

统一结果类型（建议）：

```kotlin
sealed class NewsResult<out T> {
    data class Ok<T>(val value: T) : NewsResult<T>()
    data class Cached<T>(val value: T, val reason: String) : NewsResult<T>()
    data class Error(val status: Int, val message: String?) : NewsResult<Nothing>()
}
```

UI 映射：
- `401`：管理端退出登录；公开新闻不涉及。
- `403`：管理端提示无权限；公开新闻按普通失败处理。
- `404`：新闻条目可能被删；详情页显示“已不存在”，返回列表。
- `400`：显示服务端 message。
- `409`：置顶操作冲突，刷新后重试。
- 网络/5xx：显示缓存 + “刷新失败”提示；无缓存显示重试。

日志：
- 不记录 token / cookie / 密码 / 邮箱；
- 只记录 URL path、HTTP status、异常类型；
- `AppLog` 仍受“记录日志”设置控制。

---

## 10. 测试计划

### 10.1 纯函数单测

优先覆盖：
- `buildFeed`：
  - picks 顺序优先；
  - pinned 不重复出现在 active；
  - active/archived 按日期倒序；
  - 缺失日期排后；
  - 同日按 priority/slug 稳定排序；
  - picks 含悬空 slug 时跳过；
  - picks 含 inactive 时仍置顶。
- `parseNewsDate`：
  - year/month/day/hour/minute/second；
  - end 可选；
  - 非法日期不崩溃。
- `parseHomeNews`：
  - 公开响应（无 candidates）；
  - news.edit 响应（有 candidates）；
  - max 缺失/非法时回退 5。
- `toPlainText`：HTML 标签 + 实体。

如果项目暂不引入 JUnit，可先用 `dev-docs` 里的固定 JSON + 手动验证；但建议补 `testImplementation`，纯逻辑测试成本很低。

### 10.2 手工矩阵

| 场景 | 期望 |
| --- | --- |
| picks 2 条、新闻 7 条 | 置顶 2 条 + 最新 5 条（active/inactive 分组） |
| picks 为空 | 首页隐藏新闻块；新闻页正常按日期 |
| picks 含已删除 slug | 跳过，不崩溃 |
| picks 含 inactive | 置顶显示（置顶不受 active 影响） |
| 列表第一页成功、第二页失败 | 不写缓存，保留旧缓存 |
| 无网络、有缓存 | 显示缓存 + 刷新失败提示 |
| 无网络、无缓存 | 错误 + 重试 |
| 切换语言 | 请求对应语言；站点无该语言时回退默认 |
| 切换主站地址 | 旧缓存清除，不串数据 |
| 管理保存/删除 | 缓存清除，列表/首页刷新 |
| 置顶添加第 6 条 | 409 / 按钮禁用 + 提示 |
| 置顶 reorder 集合变化 | 409，重新拉取 |
| 401 / 403 | 正确提示，不崩溃 |

---

## 11. 分阶段实施

### Phase 0：基地址与 API 可用性

- **已确认**：不修改默认主站，等新网站 1.0.0 正式切换。
- 验收调整为：默认地址不可达时不崩溃、不缓存半截数据；用户把主站设置为可用 v2 地址后新闻完整可用。

### Phase 1：数据层（已实现）

文件：
- `data/NewsRepository.kt`：扩展模型、picks、feed、缓存。
- `data/SiteConfigRepository.kt`：按 `site.json.languages` 解析语言。
- `data/ContentCache.kt`：新增 `KEY_HOME_NEWS` / `KEY_SITE_CONFIG` 与显式 TTL。
- `data/AdminApi.kt`：新增 `loadHomeNews` / `addHomeNews` / `removeHomeNews` / `reorderHomeNews`。

验收：
- 固定 JSON 人工验证排序与合并；
- 断网时返回缓存；
- 不出现截断列表写入缓存。

### Phase 2：新闻列表 + 首页（已实现）

文件：
- `ui/news/NewsFragment.kt`、`NewsAdapter.kt`、`NewsViewModel.kt`、布局。
- `ui/home/HomeFragment.kt`、`res/layout/fragment_home.xml`。

验收：
- 置顶分组、最新、归档三段正确；
- 首页使用 picks；picks 为空隐藏标题与列表；
- 空态/错误状态正确；
- 中英文文案一致。

### Phase 3：详情 + 搜索（已实现核心项）

文件：
- `ui/detail/NewsDetailFragment.kt`、`fragment_news_detail.xml`、字符串。
- `data/SearchRepository.kt`（沿用本地索引）。

验收：
- date.end、geo、image alt、原站链接可用；
- HTML 正文显示正常；
- 搜索仍可用。

### Phase 4：管理端首页 picker（已实现）

文件：
- `ui/admin/AdminHomeNewsActivity.kt` + `AdminHomeNewsAdapter.kt` + 布局；
- `AdminActivity` 溢出菜单入口（仅新闻 Tab）；
- `AdminApi` 方法；
- `AndroidManifest.xml`；
- 字符串。

验收：
- 增/删/排序成功；
- 409/403/401 处理正确；
- 保存后缓存和列表刷新。

### Phase 5：打磨（本轮不做）

- “有新新闻”本地标记（记录上次查看的 slug/时间）；
- 新闻页“最后更新”；
- 服务端 search 兜底；
- 单元测试补齐。

---

## 12. 预计文件清单

新增：
- `data/SiteConfigRepository.kt`（可选）
- `ui/admin/AdminHomeNewsActivity.kt`
- `res/layout/activity_admin_home_news.xml`
- `res/layout/item_admin_home_news.xml`
- `dev-docs/news-system-plan.md`（本文件）

修改：
- `data/NewsRepository.kt`
- `data/ContentCache.kt`
- `data/SiteApi.kt`
- `data/AdminApi.kt`
- `ui/news/NewsFragment.kt`
- `ui/news/NewsAdapter.kt`
- `ui/news/NewsViewModel.kt`
- `ui/home/HomeFragment.kt`
- `ui/detail/NewsDetailFragment.kt`
- `ui/admin/AdminActivity.kt`
- `res/values/strings.xml`
- `res/values-zh/strings.xml`
- `AndroidManifest.xml`
- `dev-docs/HANDOVER.md`（实现后更新状态）

---

## 13. 已确认的决定（2026-11-14）

1. **基地址：暂不改默认主站**
   - 保持 `DEFAULT_HOME_URL = https://sparkorg.dpdns.org`；
   - 不写死新站、不做内部探测回退；
   - 等新网站 1.0.0 正式成为主站后再统一切换 `HOME`；
   - 当前版本对 v2 不可达必须优雅降级（缓存 → 可重试提示）。

2. **pinned 与 active 解耦**
   - 置顶完全由 `/api/v2/home-news.json` 的 `picks` 决定；
   - 不再用 `active` 过滤置顶条目；
   - 列表其余条目仍用 `active` 分“最新 / 归档”。

3. **首页 picks 为空**
   - 隐藏首页新闻块（标题和列表一起隐藏）；
   - 不回退到全部新闻。

4. **新闻页归档分组**
   - 保留现有折叠分组，默认折叠；
   - 组内改为日期倒序。

5. **排序**
   - 置顶按 `picks` 顺序；
   - 其余按 `date.start` 倒序；无效日期排后；
   - 时间相同按 `priority` 升序、再按 `slug` 字典序。

6. **Phase 5 打磨**
   - 本轮不做（本地“新新闻”标记、服务端搜索兜底、最后更新时间）；
   - 等核心链路验证后再单独评估。

---

## 14. 验收标准（整体）

- 默认配置下能正常请求 v2 API。
- 新闻页顺序 = picks 置顶（按清单顺序）+ 其余日期倒序 + 归档日期倒序。
- 首页 = picks；picks 为空时不出现错误或空白块。
- 详情能显示 date.end、place.geo、image alt、原站链接。
- 断网时列表/详情/首页都能用缓存；不会缓存截断列表。
- 管理端能增删排序首页新闻；409/403/401 有明确提示。
- 保存/删除/置顶后缓存和列表自动刷新。
- 中英文文案 key 一致。
- 不涉及论坛；论坛不可达不影响新闻。

---

## 15. 参考

- 站点 v2 新闻 API：`https://new.sparkorg.dpdns.org/api/v2/`
- 首页新闻 API：`https://new.sparkorg.dpdns.org/api/v2/home-news.json`
- 站点新闻页：`https://new.sparkorg.dpdns.org/news`
- 现有实现：
  - `data/NewsRepository.kt`
  - `data/SiteApi.kt`
  - `data/ContentCache.kt`
  - `ui/news/NewsFragment.kt`
  - `ui/home/HomeFragment.kt`
  - `ui/detail/NewsDetailFragment.kt`
  - `ui/admin/AdminActivity.kt`
  - `ui/admin/AdminEditActivity.kt`
  - `data/AdminApi.kt`
- 论坛探测报告：`~/Projects/flarum-api.txt`（仅参考，不参与新闻体系）
