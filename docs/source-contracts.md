# 源码提交检查

公共组件以 `mykit-components.lock.json` 固定来源、提交及 Git blob。新增公共组件必须与其来源记录一起提交；旧分组锁的 commit 可比未变动文件的逐项 pin 更新；跨锁按来源路径和 Git blob 比较，不要求这两个来源提交相同。不要把个人数据、设备配置或应用的需求看板迁入组件库。暂存改动后，运行：

    python3 quality/mykit/check_snapshot.py --require-legacy update
    python3 privacy/privacy_gate.py --staged

隐私检查器与三个钩子都是 MyKit 固定快照，亦与 My Body 公开使用的版本一致。在没有其他钩子的克隆中运行 `git config --local core.hooksPath .githooks` 启用提交、提交说明及推送前检查。已有钩子时先合并，勿覆盖。通过 API 提交前也须对同一补丁作本地检查。CI 检查提交范围是事后保障，不等于能撤回已经上传的内容；不可在 CI 接入私人健康或日记仓。检查器不会输出命中的值，属于启发式检查，并非安全证明。没有新增签名例外，没有全历史重扫或密钥轮换。

My Plan 自己的 Activity 和业务线程、仓库巡检、需求/分发流程仍由 My Plan 维护，不进入公共 Kit。
