# myplan

Android 开发控制台：仓库、版本、CI/CD、需求看板和 Git 历史。本仓库只发布应用源码和安装包，不包含个人需求、使用记录或凭据。

<!-- latest-release:start -->
**最新正式版本：[v0.1.90](https://github.com/z2846852/myplan/releases/tag/v0.1.90)**

- **[下载完整 APK](https://github.com/z2846852/myplan/releases/download/v0.1.90/MyDev-release.apk)**
- [差分包及更新清单](https://github.com/z2846852/myplan/releases/tag/v0.1.90) · [历史版本](https://github.com/z2846852/myplan/releases)
- 差分包：0 个
<!-- latest-release:end -->

## 发布

- GitHub Actions → **myplan APK build** → Run workflow（main）。标准 runner 跑独立质量检查；应用代码提交到 main 时也会触发签名构建；只改文档不出包。
- 在本仓库的 [Actions Secrets](https://github.com/z2846852/myplan/settings/secrets/actions) 配置 `MYDEV_KEYSTORE_B64`（原 PKCS#12 文件的 Base64）和 `MYDEV_KEY_PASSWORD`（原密码），不要提交到 Git。构建会核对原签名证书，包名不变，版本从旧版 0.1.46 之后接续。
- 新版本从本仓库发现更新；旧版本首次切换需安装从本仓库发布的完整 APK，不支持从旧仓库跨仓生成差分。安装后才会从这里检查更新。

## 数据

公开构建不读写实际需求。已安装版本继续使用原来的设备本地设置和私有需求来源；需求唯一数据源为私有 My Diary 的 `data/mydev/requirements/inbox.json`（保留历史目录名用于兼容）。My Dev 已退役，不再作为开发或写入目标。
