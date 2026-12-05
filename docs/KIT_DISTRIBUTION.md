# Kit 快照分发

My Kit 是组件源；myplan 承载分发执行。此工作流只处理经审核的 `tools/kit-distribution/allowlist.json` 路径，默认预览；未开启写入开关前无法应用。My Kit 的签名、真实需求、未登记素材与 Git 历史都不写入目标仓库。不会执行 My Kit 拉来的脚本，也不会把私库 checkout 上传为构建产物。此流程检查路径、组件内容、版本锁及目标冲突；宿主仍需各自构建和验收。

1. 配置 myplan Actions Secret `MYKIT_READ_TOKEN`：只选 My Kit，Contents Read。
2. 配置 `MYKIT_HOST_TOKEN`：只选 myplan、mywork、tablegame，Contents Read and write。不加入 My Kit、个人数据仓库或未登记仓库。
3. 在 My Kit component distribution 上手动运行 `preview`，核对预览和冲突；可先限定 myplan。
4. 核对后停旧分发，才在 myplan 的 Actions Variables 设 `KIT_DISTRIBUTION_ENABLED=true` 并使用 `apply`。这是一项切换，不能让两个分发器同时写。
5. myplan 复用旧 My Dev 的组件登记兼容别名；不会写入旧 My Dev。人工审核项继续跳过。出现宿主改动或并发更新时，不强制覆盖或重试。

检查只提交实际变化的公开组件和锁。代码路径、模板和宿主范围的变化须先人工审核；预览不产生仓库提交。
