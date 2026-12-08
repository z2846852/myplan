# My Plan：Kit 按需分发
My Plan 是依赖状态与分发管理中心，My Kit 是公共组件维护源。
- 基础组件由 My Plan 自动给受影响且已登记的宿主分发；其他组件仍按需更新。
- Kit 页先只读刷新真实文件 SHA，再选择需要立即分发的仓库；无变化不提交。每个宿主独立提交，随后自动构建并独立验收。
- 手机使用既有 PAT（My Kit Contents Read，宿主 Contents Read/write），不需要 Actions Secret，也不要求 My Kit 仓库运行 CI。核验源私库身份、固定源 SHA 与实际 blob 内容、目标仓库未归档、准确白名单、锁和基线；不覆盖冲突、不强推、不传个人数据或密钥。
- app/src/main/assets/kit-distribution-allowlist.json 固定审核过的路径范围；新增路径/profile/宿主先审核并更新清单。现支持 My Plan/My Think 标准更新器、Table Game/Better Game 模板、AW Android（master）标准更新器、My Work Java/WebView 兼容更新器、Replay DSRPATCH 解码核心，以及其他已登记组件。Replay 宿主更新编排不纳入分发。未登记组件仍需审核。
- 原 Actions 分发仅保留只读预览，禁止双写；直接 Git API 分发及 AI 按需开发遵循 My Kit docs/snapshot-sync.md。成功提交不代表 APK 已发布或安装。

## 编译与验证归属
My Kit 不运行自己的 CI。My Plan 的 `Kit snapshot validation` 手动工作流只编译、测试其已接入的固定 `vendor/mykit` 快照（不读取私有仓库、不需要额外凭据、不发布 APK）；正常 My Plan 和各宿主的构建/quality 同时验证实际编译快照。分发前验证 Git 内容和冲突；分发后核对实际目标 SHA 的构建、质量和发布，不将源码同步误报为测试通过。此流程不为尚未接入任何宿主的 My Kit 全部源码提供独立编译证明。

## 基础组件自动分发（My Plan Android）

对已经配置自用 PAT 的 `z2846852` 帐户，Kit 页可关闭「基础组件自动分发」。
My Plan 用 Android 系统任务约每 30 分钟核对（联网、系统允许时运行，不保证准点），
打开应用后也会安排一次。组件变化时只向使用该组件、白名单映射一致且没有冲突的宿主提交。
检查范围是更新器、日历、需求、存储、上传；没有变化不创建提交。
隐藏仓库、未登记路径和宿主专用编排不自动改。My Kit 不执行 CI、不分发，不保管设备 PAT。

宿主的现有推送工作流负责签名发布。My Plan 记录它自己提交的完整 SHA，
按该 SHA 查出包工作流，并按发布标签对应的提交查已上传 APK，再显示「已发布」。
手机安装版本由本机包管理器提供，不能读取时显示未知，不用源码绿勾推断。
查看当前进度或手动安排一次核对：Kit → 自动分发。
