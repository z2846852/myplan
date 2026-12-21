# My Todo 首次签名：本机一键准备

My Plan → 设置 → My Todo 签名生成器 → **检查并准备签名**。仅通过当前 My Plan 已保存在手机里的 GitHub 凭据读取固定仓库 `z2846852/mytodo` 的发布列表、两项 Actions Secrets 的元数据和公开证书变量。不会读出 Secret 内容、发送本机密码、写入 GitHub 或触发发布。不会请求扩大全仓权限；已有细粒度凭据若覆盖这个仓库，只需 Secrets/Variables 读取权限供核对。

- 两项 Secret、公开指纹均不存在且未发现发布：一键生成并加密保存；已有本机签名则复用。按屏幕打开这一个仓库的 GitHub Actions 设置，使用 **New** 新建 `MYTODO_KEYSTORE_B64`、`MYTODO_KEY_PASSWORD` 和公开变量 `MYTODO_SIGNER_SHA256`。不改已有名字，不把密钥或口令发到聊天。
- 公开指纹与本机一致但有缺项：只提供缺项。两项都出现后，只能确认所需条目存在、公开指纹相符；由发布构建实际验证证书。
- 已有其他签名、公开指纹不符、已有发布但配置缺失、仓库身份不符：不自动生成，不尝试替换。
- 现有凭据不足或暂时无法联网：通过屏幕里的仓库链接亲自核对发布记录和三项设置；只有确认从未发布且三项均不存在，才选择离线准备。本机保存不等于异地恢复；不要依赖卸载应用后的安卓本地记录。已有本机签名时，不论 GitHub 状态或是否联网，都能用「备份本机签名」分别复制到自己的加密密码管理器。用完清除剪贴板，不用于替换已有配置。

[GitHub Secrets 官方 API](https://docs.github.com/en/rest/actions/secrets#create-or-update-a-repository-secret) 只提供 create-or-update，不能对固定密钥名强制“不存在才创建”；先查后写不能安全解决不同操作方并发。故上述手动配置路径不调用任何 Secrets 或 Variables 写入 API。这里只针对 My Todo，不改变 My Plan、My Think 或现有发布配置。


## V2 一键首次配置（默认关闭，仅单独 QA）

此隔离分支的构建要求 JDK 21（Lazysodium Android 5.2.0 的发布 AAR 类版本为 65）；应用本身保留当前兼容配置。将来合入前需同时验证及升级正式构建的 JDK，不要先启用 V2。启用 QA 构建参数 `-PtodoSigningV2Qa=true` 才显示一键配置。App 仍要求固定仓库 ID 1505253177 的 canonical main 有精确的 V2 能力标记。带真实 PAT 的 QA APK 不要用于试写；自动测试只能用合成密钥和替身服务。真机开启前先核对两仓同源 Android/工作流验收、真机 arm64 原生库、发布轮次和用户授权。

1. 仅复用该设备已有的 My Plan GitHub 凭据。必要时使用**只覆盖 My Todo**的细粒度 `Secrets: Read and write`、`Variables: Read and write` 授权；不会要求全仓权限。先核对仓库、发布、旧签名名、变量和 capabilities。不覆盖 V1，不用 V2 覆盖已登记的其他签名。
2. 生成的签名只保存在本机 Android Keystore 保护的记录中；重试不会换掉同一设备已经保存的签名。用官方 GitHub Actions 公钥、LibSodium sealed box 加密一个 JSON 值。HTTP 采用官方固定地址，不重定向、不透传、不记载请求和响应内容。
3. 新的 Secret 名 256 位随机，不出现在首次上传前的请求里；只有确认 GitHub 以 201 新建且读回元数据后才尝试登记。上传情况不明则下次选新名字；不会重写上次的项，不自动删未知或失活项。GitHub 的 Secret PUT 仍不是原子 create-only，即使随机未公开名使第三方碰撞极不可能，不能对独立操作者承诺原子无覆盖。
4. 只用 create-only Variables POST 激活，最终读回该变量与 Secret 元数据。局部成功保留本机回执；重新点击时若回执仍匹配，只补激活，不再上传。若别人先登记、末端元数据变化或正式版已存在，保留旧配置并停止。公开指纹吻合及 Secret 存在不代表内容正确；最终只认 GitHub 构建签名和前一版证书检查。应用不会触发发布。
