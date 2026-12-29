# Spark ORG

Spark ORG 社区（`https://sparkorg.dpdns.org`）的 Android 客户端：新闻、论坛、联系人、账号与站点浏览。

## 下载与正式发布源

正式发布只通过自建的 F-Droid 仓库分发，仓库使用自己的签名密钥：

```
https://fdroid.sparkorg.dpdns.org/repo?fingerprint=4f4a990cdce1f658184baba1a92db1396306ce2dc522a620acaffea1c62863cb
```

F-Droid 客户端添加仓库时请核对签名指纹（F-Droid 会校验仓库元数据签名）：

```
4F4A 990C DCE1 F658 184B ABA1 A92D B139
6306 CE2D C522 A620 ACAF FEA1 C628 63CB
```

仓库地址后缀里的 `fingerprint=` 参数用于在添加时自动比对；指纹不匹配时应拒绝添加，避免安装被替换的仓库。

- 从该仓库安装的 APK 使用仓库签名密钥签名，可直接覆盖升级。
- 其他来源（例如 GitHub Releases 上的 CI 产物）**未签名或不使用该密钥**，不能直接覆盖安装，需要重新签名或先卸载。

## 构建

要求：

- JDK 21（Gradle 9.6.1 与 AGP 9 的最低要求是 17，CI 使用 21）
- Android SDK Platform 36（`compileSdk = 36`，`targetSdk = 36`，`minSdk = 23`）

```sh
./gradlew assembleDebug    # debug 版，包名 org.sparkorg.sparkorg.debug
./gradlew assembleRelease  # release 版，没有签名配置时输出未签名 APK
```

release 签名配置**不放在仓库里**。按以下顺序取值（每项都是先文件、再环境变量）：

- 外部属性文件：`SPARK_SIGNING_PROPS` 指向的路径，默认 `/storage/emulated/0/Keys/APK/signing.properties`
- 环境变量：`SPARK_STORE_FILE` / `SPARK_STORE_PASSWORD` / `SPARK_KEY_ALIAS` / `SPARK_KEY_PASSWORD`
- 属性名：`storeFile` / `storePassword` / `keyAlias` / `keyPassword`

缺少任一项时 release 构建跳过签名，产出 `app-release-unsigned.apk`。

## 持续集成

GitHub Actions（`.github/workflows/android.yml`）：

- **每次推送和 PR**（任意分支、任意标签）都执行完整构建验证：`assembleDebug assembleRelease test`。
- **推送 `v*` 标签**时，在验证通过后创建 GitHub Release，附上
  `sparkorg-<tag>-unsigned.apk`（未签名 release）和 `sparkorg-<tag>-debug.apk`（debug 签名）。
  这些只是构建产物，签名需要自行处理后再分发；正式分发仍以 F-Droid 仓库为准。

## 文档

- [`dev-docs/account-login.md`](dev-docs/account-login.md)：账户登录与 v2 个人令牌流程。
- [`dev-docs/unifiedpush.md`](dev-docs/unifiedpush.md)：站内通知推送（UnifiedPush + ntfy）。
- [`dev-docs/translating.md`](dev-docs/translating.md)：界面翻译规范与 Weblate 组件配置。

## 仓库

- 主仓库（Gitea）：<https://git.sparkorg.dpdns.org/Spark-Org/spark-androidapp>
- GitHub 镜像：<https://github.com/Spark-Org-IM/spark-androidapp>
- 主分支：`main`；当前开发分支：`dev-261106`
