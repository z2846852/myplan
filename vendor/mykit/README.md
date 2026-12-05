# My Kit 0.1.0

个人 Android 项目公共组件库（不是独立 APP）。Java/Kotlin、minSdk 26、compileSdk 35、JDK 17。新项目直接复用；不复制业务逻辑、PAT、签名文件或个人数据。

## 已迁移
- **UpdateManager / UpdateConfig**：源自 Table Game / Game 的更新器；配置仓库、版本前缀、APK 和索引名称，支持公开或私有仓库、差分优先、断点续传、下载速度和进度、SHA256/包名/版本/签名校验、继续安装、系统安装确认。一个 Activity 持有一个实例；更新期间不要创建第二个实例或重入同一下载目录；在主线程调用 menu()。库负责更新权限和安装回调 Manifest，应用无需再声明同名接收器。
- **ApkDeltaPatch + scripts/apk_delta.py**：源自 My Work，BTDPAT01 字节级差分编解码，兼容原索引 schema 1。保留目标 APK 原始签名；生成端必须传入已签名 APK。
- **GitHubClient / GitHubRequestStats**：公共 Release、Actions runs、仓库信息读取、HTTPS 重定向白名单、仅 API 域发送 PAT、请求统计（最多 200 条）；同步调用须放 IO 线程。My Soul 可据此读构建与测试工作流、Release assets 的 download_count；不是 GitHub 流量统计，Actions runs 支持 page 参数；其他列表分页及写入暂未实现。
- **SecureStore**：Android Keystore AES-GCM 凭据存储，每个 APP 沙箱独立；凭据名作为 GCM 附加认证数据，不能互换密文。禁止备份或同步密文、PAT、密钥；宿主应在 dataExtractionRules/fullBackupContent 排除对应 preferences，或禁用备份。密钥丢失后清除凭据并重新录入。
- **DurableJsonFiles**：列举 AtomicFile 已提交 JSON，包括备份文件；不是写入器。
- 独立 quality 与 AAR build 工作流；不使用应用签名、不发布 APK。

## 新项目接入（优先使用固定 commit）
把本仓库 checkout 到新项目的 vendor/mykit（私有仓库使用具备只读权限的凭据；不要把 PAT 写进代码或 Gradle）。
在宿主 settings.gradle 加入：

```groovy
include ':mykit'
project(':mykit').projectDir = file('vendor/mykit/mykit')
```

宿主根项目需要声明兼容的 com.android.library、org.jetbrains.kotlin.android 插件；app/build.gradle：

```groovy
dependencies { implementation project(':mykit') }
```

也可从 AAR build artifact 下载 AAR，使用 implementation files('libs/mykit-release.aar')；手动补齐 AndroidX Core 1.13.1 与 Kotlin 2.0.21 runtime。不要同时引入源码和 AAR。

```kotlin
import com.z2846852.mykit.UpdateConfig
import com.z2846852.mykit.UpdateManager

// Activity 内只创建一次；按钮调用 updater.menu()
val updater = UpdateManager(this, UpdateConfig(
    repository = "z2846852/your-app",
    tagPrefix = "v0.1.",
    apkAsset = "YourApp-release.apk",
    manifestAsset = "YourApp-updates.json",
    requiresToken = true
))
```

版本 tag 后缀须等于 APK versionCode。Release 同时上传完整包、索引和补丁；首次 release 或无合适差分时正常使用完整包。
CI checkout MyKit 后在宿主 repo 环境执行（GH_REPO 指向宿主，不是 MyKit）：

```bash
GH_REPO=z2846852/your-app python3 vendor/mykit/scripts/apk_delta.py \
  --target signed.apk --version 123 --output dist \
  --tag-prefix v0.1. --apk-asset YourApp-release.apk \
  --manifest-asset YourApp-updates.json
```

安装签名必须固定；不能复制其他项目的签名、自动静默安装或跳过校验。更新器适用于单 base APK，不支持 split APK 更新。

## 测试
```bash
bash tests/run-host-tests.sh
gradle :mykit:testDebugUnitTest :mykit:lintDebug
gradle :mykit:assembleRelease
```
质量检查与打包分别运行；首次提交后查看 Actions 状态，不以有 AAR 代替测试通过。

## 移植边界与后续
来源：My Work 的 ApkDeltaPatch、SecureStore、GitHubRequestStats、DurableJsonFiles、apk_delta.py 和测试；Table Game 的 UpdateManager（Game 同源）。包名已改为 com.z2846852.mykit；旧应用不改动，旧 PAT 不自动迁移。现阶段尚无真机安装、私有仓库下载、旋转/进程恢复端到端验证。公共仓库 Release 速率限制提示由 HTTP 状态提供，持久化缓存/退避待补。

优先接入 My Soul 验证 GitHub 读取，再将 Game/Table Game 更新器替换为库；随后抽取通用崩溃日志、设置/导入导出、主题与触觉反馈。各项目独立版本和数据，不强制共享数据库。

RequirementTables.kt 单独同步自 My Kit 8198859217c320140ddb01d2627df99217cab6e4；其他组件固定版本不变。
