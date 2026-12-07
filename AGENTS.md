# My Plan

This repository is the public source and release channel. Never commit personal requirement records, PATs, signing keys, private exports, or local configuration. Preserve Android package ID, signing identity and monotonically increasing versions. Keep tests and release validation separate. Source changes use main unless the user asks for a PR. Private feedback storage is not migrated by the build.

## 2026-12-06 正式切换
My Dev → My Plan（z2846852/myplan）；My Soul → My Think（z2846852/mythink）。旧仓库仅供历史追溯，禁止向其提交新业务代码或写入个人数据。新仓库直接提交 main（除非明确授权 PR），自动出包和独立测试分别检查同源 SHA，保留原包名、签名、版本及差分升级。遵循 [MyKit AGENTS](https://github.com/z2846852/mykit/blob/main/AGENTS.md)、[发布规范](https://github.com/z2846852/mykit/blob/main/docs/android-release.md)、[需求协议](https://github.com/z2846852/mykit/blob/main/docs/requirements.md)。中央反馈唯一源为私有 [My Diary](https://github.com/z2846852/mydiary/blob/master/data/mydev/requirements/inbox.json)，target_repo 使用新仓库名；保留原 FB ID、历史证据、认领规则。先 CAS 认领，再开发；main 合入即待审核并释放认领，CI 另记，禁止未验证即宣称完成。个人数据及凭据禁止提交公开仓。公共组件登记按 MyKit 快照规范处理。

## Kit 管理（当前规则）
My Plan 为管理和分发中心，My Kit 为组件维护源。基础组件按白名单由 My Plan 设备自动分发给受影响宿主，其他组件仍按需更新；不为无变化仓库空触发。用户在 My Plan Kit 页选定宿主时，使用设备已有 PAT 直接经 Git API 安全分发，不调用旧 My Kit 写入 workflow。见 docs/KIT_DISTRIBUTION.md 与 My Kit docs/snapshot-sync.md。

## Kit 编译归属（最新约定）
My Kit 只存组件和快照，不自行运行 CI；My Plan 管理分发、编译验证和验收。不得要求 My Kit quality workflow 成功才允许同步。My Plan 可手动运行 Kit snapshot validation，验证自身固定快照；其余宿主按实际接入快照独立测试和出包。默认下次需求开发随业务同步，未选目标不发版。未编译的快照不得显示为已测试。
