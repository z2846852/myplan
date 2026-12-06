# My Plan：Kit 按需分发
My Plan 是依赖状态与分发管理中心，My Kit 是公共组件维护源。
- 默认随下次宿主需求开发同步，不要求所有仓库立即升级。
- Kit 页先只读刷新真实文件 SHA，再选择需要立即分发的仓库；无变化不提交。每个宿主独立提交，随后自动构建并独立验收。
- 手机使用既有 PAT（My Kit Contents Read/Actions Read，宿主 Contents Read/write），不需要 Actions Secret。核验源私库身份、固定源 SHA 同源 quality、目标仓库未归档、准确白名单、锁和基线；不覆盖冲突、不强推、不传个人数据或密钥。
- app/src/main/assets/kit-distribution-allowlist.json 固定审核过的路径范围；新增路径/profile/宿主先审核并更新清单。现支持 My Plan/My Think/My Work 已登记日历/Table Game 已登记模板。其他专用组件继续显示人工审核。
- 原 Actions 分发仅保留只读预览，禁止双写；直接 Git API 分发及 AI 按需开发遵循 My Kit docs/snapshot-sync.md。成功提交不代表 APK 已发布或安装。
