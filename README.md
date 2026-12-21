# myplan

Android 开发控制台：仓库、版本、CI/CD、需求看板和 Git 历史。本仓库只发布应用源码和安装包，不包含个人需求、使用记录或凭据。

<!-- latest-release:start -->
**最新正式版本：[v0.1.92](https://github.com/z2846852/myplan/releases/tag/v0.1.92)**

- **[下载完整 APK](https://github.com/z2846852/myplan/releases/download/v0.1.92/MyDev-release.apk)**
- [差分包及更新清单](https://github.com/z2846852/myplan/releases/tag/v0.1.92) · [历史版本](https://github.com/z2846852/myplan/releases)
- 差分包：0 个
<!-- latest-release:end -->

## 发布

- GitHub Actions → **myplan APK build** → Run workflow（main）。标准 runner 跑独立质量检查；应用代码提交到 main 时也会触发签名构建；只改文档不出包。
- 在本仓库的 [Actions Secrets](https://github.com/z2846852/myplan/settings/secrets/actions) 配置 `MYDEV_KEYSTORE_B64`（原 PKCS#12 文件的 Base64）和 `MYDEV_KEY_PASSWORD`（原密码），不要提交到 Git。构建会核对原签名证书，包名不变，版本从旧版 0.1.46 之后接续。
- 新版本从本仓库发现更新；旧版本首次切换需安装从本仓库发布的完整 APK，不支持从旧仓库跨仓生成差分。安装后才会从这里检查更新。

## My Todo 签名

My Plan **设置 → My Todo 签名生成器**。首次点击「生成并保存」，签名加密保存在本机，重开会继续使用同一份。支持截图及分别复制 Name、Value。Base64 和密码不会显示在屏幕。

- [My Todo Actions Secrets](https://github.com/z2846852/mytodo/settings/secrets/actions)：分别新建 `MYTODO_KEYSTORE_B64` 和 `MYTODO_KEY_PASSWORD`。
- [My Todo Actions Variables](https://github.com/z2846852/mytodo/settings/variables/actions)：新建 `MYTODO_SIGNER_SHA256`（公开证书指纹）。

应用数据清除、卸载或换机后，无法从这台手机的存储找回签名。已用于发布的 Base64 和对应密码建议另外保存到可信密码管理器。不要用新签名覆盖已发布版本的旧签名。

## 数据

公开构建不读写实际需求。已安装版本继续使用原来的设备本地设置和私有需求来源；需求唯一数据源为私有 My Diary 的 `data/mydev/requirements/inbox.json`（保留历史目录名用于兼容）。My Dev 已退役，不再作为开发或写入目标。
