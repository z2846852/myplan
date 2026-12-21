# myplan

Android 开发控制台：仓库、版本、CI/CD、需求看板和 Git 历史。本仓库只发布应用源码和安装包，不包含个人需求、使用记录或凭据。

<!-- latest-release:start -->
**最新正式版本：[v0.1.91](https://github.com/z2846852/myplan/releases/tag/v0.1.91)**

- **[下载完整 APK](https://github.com/z2846852/myplan/releases/download/v0.1.91/MyDev-release.apk)**
- [差分包及更新清单](https://github.com/z2846852/myplan/releases/tag/v0.1.91) · [历史版本](https://github.com/z2846852/myplan/releases)
- 差分包：0 个
<!-- latest-release:end -->

## 发布

- GitHub Actions → **myplan APK build** → Run workflow（main）。标准 runner 跑独立质量检查；应用代码提交到 main 时也会触发签名构建；只改文档不出包。
- 在本仓库的 [Actions Secrets](https://github.com/z2846852/myplan/settings/secrets/actions) 配置 `MYDEV_KEYSTORE_B64`（原 PKCS#12 文件的 Base64）和 `MYDEV_KEY_PASSWORD`（原密码），不要提交到 Git。构建会核对原签名证书，包名不变，版本从旧版 0.1.46 之后接续。
- 新版本从本仓库发现更新；旧版本首次切换需安装从本仓库发布的完整 APK，不支持从旧仓库跨仓生成差分。安装后才会从这里检查更新。

## My Todo 首次签名

My Plan **设置 → My Todo 签名生成器**，确认只给还没有正式签名的 My Todo 使用。先把生成的 Base64 和对应密码分别存入可信密码管理器的加密备注；生成器不写文件，不上传，关闭页面后不能找回。

- 在 [My Todo Actions Secrets](https://github.com/z2846852/mytodo/settings/secrets/actions) 分别配置 `MYTODO_KEYSTORE_B64`（单行 Base64）与 `MYTODO_KEY_PASSWORD`（同一套签名库的密码）。
- 在 [My Todo Actions Variables](https://github.com/z2846852/mytodo/settings/variables/actions) 配置 `MYTODO_SIGNER_SHA256`（公开证书指纹）。
- 这些值不用于 My Plan 或 My Think。已经用某套密钥发布过 My Todo，则必须找回并继续使用那套；新签名不能覆盖升级旧签名的安装包。

## 数据

公开构建不读写实际需求。已安装版本继续使用原来的设备本地设置和私有需求来源；需求唯一数据源为私有 My Diary 的 `data/mydev/requirements/inbox.json`（保留历史目录名用于兼容）。My Dev 已退役，不再作为开发或写入目标。
