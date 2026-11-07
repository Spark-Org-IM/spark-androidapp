# 内容 API：新闻 / 联系人（v2）

App 的新闻、联系人、搜索索引全部使用站点 **v2** JSON API，不再使用 `/api/v1`。

## 端点

| 用途 | 端点 |
| --- | --- |
| 新闻列表 | `GET /api/v2/{lang}/news.json` |
| 新闻详情 | `GET /api/v2/{lang}/news/{slug}.json` |
| 联系人列表 | `GET /api/v2/{lang}/contact.json` |
| 联系人详情 | `GET /api/v2/{lang}/contact/{slug}.json` |

`{lang}` 为 `zh-cn` / `en-us`，由 App 语言设置决定。

## 分页

v2 集合默认只返回 20 条，最大 `limit=100`。`SiteApi.getCollection()` 固定请求
`limit=100` 并跟随响应里的 `hasMore` / `offset`，把所有页合并成一个 `items`
数组后再缓存；任何一页失败就返回 null，避免把截断的列表写进缓存。

## 基础地址

`SiteApi.buildUrl(context, path)` 使用 `HomeUrlRepository.getHomeUrl(context)`：

1. 用户长按设置的自定义地址；
2. 自动同步的域名；
3. 内置默认地址。

因此新闻 / 联系人也会跟随自定义/自部署地址，不再固定用 `DEFAULT_HOME_URL`。

## 字段差异（相对 v1）

- 索引行新增 `url`、`priority`；App 保留服务端排序，不使用 `url`（详情是原生页面）。
- 新闻详情 `images` 是对象数组 `[{ "url": "...", "alt": "..." }]`，App 读取 `url`
  并兼容旧缓存里的纯字符串。
- `date.accuracy` 新增 `minute` / `second`；列表显示会裁掉多余的秒，缓存 TTL
  按分钟处理。
- 详情端点返回裸对象（就是索引行的超集），没有外层 envelope。

## 缓存

`ContentCache` 仍按语言分目录，键不变：

- `news_list` / `contact_list`：合并后的列表，默认 1 小时；
- `news_item_{slug}` / `contact_item_{slug}`：按 `date.accuracy` 计算 TTL。

旧 v1 缓存仍能解析：列表字段兼容，详情图片解析同时接受字符串和对象。

## 搜索

App 的搜索仍是本地索引（`SearchRepository`），但索引来源已经是 v2 列表和详情。
v2 也提供 `/api/v2/{lang}/search.json`；保留本地索引是为了让缓存内容离线可搜，
并避免每次输入都请求服务端。
