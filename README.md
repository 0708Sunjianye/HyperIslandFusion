# 超级岛 Fusion 0.1 alpha

目标设备：小米 14 Pro，澎湃 OS 4.0.2.0，Android 17（用户提供，未真机核验）。

这是**未编译的 Android 源码原型**，不是 APK。它将 HyperIsland 的通知转换思路与 Xiaomi-SuperIsland-Playground 的公开 SDK 接口结合；没有复制 HyperIsland 的 Hook 代码。无 Root、LSPosed、Shizuku、悬浮窗依赖。Android 17 上能否调用原生岛尚未验证。

## 目前实现

- 手动发布 65% 测试岛，显示 SDK 返回信息。
- Android 通知监听服务，默认不转换；白名单初始为空。
- 根据最近出现的应用包名选择白名单，或手动填写包名。
- 默认只显示来源应用及进度，用户可主动打开标题/摘要。
- 标准 Android 通知进度百分比提取、关键词过滤疑似验证码、排除自身及部分系统来源、全局 15 秒限流、短期去重。
- SDK 串行发布；如果超过 30 秒未返回，停止发起新请求，避免重复提交。
- 原通知不删除、不修改；不保存消息正文、不调用云端 AI。上游 SDK 有自身权限和实现，尚未安全审计，不能据此保证完全不联网或没有系统副作用。

## 电脑编译（Windows / macOS / Linux）

1. 安装 Git、Python 3、Android Studio（支持 AGP 9.0.1）和 JDK 17 或兼容版本。在 SDK Manager 选择 Android SDK Platform 36.1、Build Tools 36.0.0。确保 `JAVA_HOME` 和 `ANDROID_HOME` 设置正确，或通过 Android Studio 设置 SDK 路径。
2. 解压本项目，打开终端到含 `prepare.py` 的目录。执行：
   ```text
   python prepare.py
   ```
   macOS/Linux 若 `python` 不存在，请用 `python3`。脚本克隆上游 README 推荐的 `v1` 标签，自动检测 SDK 类的真实包名，复制独立 `fusion` 模块到上游项目，添加模块配置。保留原 SDK 和许可证。打印上游 commit，便于审计。若标签不可用，先核对上游仓库，再考虑 `--ref main`；不要默认假定新版 API 兼容。已有可信的本地 Git checkout 可通过 `--upstream <目录>` 指定（脚本会修改该 checkout 的 settings.gradle.kts，并添加 fusion 模块）。
3. Windows PowerShell：
   ```powershell
   cd upstream
   .\gradlew.bat :fusion:assembleDebug --stacktrace
   ```
   macOS/Linux：
   ```bash
   cd upstream
   bash gradlew :fusion:assembleDebug --stacktrace
   ```
   或用 Android Studio 打开 `upstream` 并选择 `fusion` 模块。
4. 编译成功后，预期 APK 路径为 `upstream/fusion/build/outputs/apk/debug/fusion-debug.apk`。这是调试签名，不是正式发行签名。

## 可选：GitHub Actions 编译

将本压缩包解压后的内容（包括隐藏目录 `.github`）放入自己新建的 GitHub 仓库根目录，进入 Actions → Build Fusion alpha → Run workflow。成功后在该次运行的 Artifacts 下载 Fusion-alpha-debug。无需将手机数据或密钥上传到仓库。工作流尚未实际执行，可能需要根据上游标签或 SDK 安装情况调整。建议先审查依赖来源再运行。

## 真机测试顺序

1. 安装自己构建的 APK。不要解锁 BL 或授予 Root。先不要开启通知使用权，也不要选择真实私密应用。
2. 打开 Fusion，授予发送通知权限，点击「发送原生超级岛测试（65%）」。看摄像头旁是否出现**系统原生岛**，而不是只有通知栏通知。SDK 返回不一定意味着成功。建议记录屏幕截图与界面 SDK 返回信息（无需提供私人通知内容）。
3. 仅在上一步成功后，打开通知使用权设置并授权。选择一个非敏感测试应用（让该应用新发一条通知，刷新列表），加入白名单，开启自动转换。先保持通知标题/摘要关闭。
4. 发送新通知；比较是否出现新的系统原生岛。相邻测试至少间隔 15 秒。必要时测试带进度通知。
5. 若无岛、闪退、异常耗电或小米推送异常，关闭自动转换、撤销通知使用权，并停止或卸载本应用。不要通过修改系统安全策略强行继续。若通知使用权被系统限制，可先用 Android Studio 的 debug 安装方式进行本机测试；无法授权则停止该阶段。

## 调试（可选，不是运行依赖）

如本机已安装 Android SDK Platform Tools 并由你授权 USB 调试，可仅查看本应用的日志：

```text
adb shell pidof com.example.islandfusion
adb logcat --pid=<上一步输出的进程号>
```

分享日志之前删除通知正文、账户信息及其他个人数据。Shizuku 没有集成，不需要安装；未来仅按具体兼容问题评估是否有必要。当前未实施任何系统级调试或权限修改。

## 未完成 / 不保证

- 尚未获取上游完整源码到当前运行环境，也未实际执行 Android Gradle 编译。SDK 的导入自动生成与构建流程需要联网验证；SDK 可能变更或失败。
- 不保证 Android 17 / OS 4.0.2.0 能成功上岛。官方超级岛通常需场景和签名授权；上游使用非公开实现，并提供普通通知回退。可另行评估官方开发者设备白名单调试路线。
- 未实现原通知与岛 ID 的映射、实时更新同一岛、自动下岛、按钮复用、AI 摘要、常驻岛、系统材质或 Toast Hook。进度转换只发布快照，不是实时同步。限流期间会丢弃通知，不排队。
- 敏感词规则仅为启发式，不能过滤所有私人信息。SDK 可能带来额外风险。不要在银行、验证码、医疗等敏感应用上使用本原型。
- Android 17 兼容性、通知授权、后台保活、权限、上游 SDK 对 XMSF 的影响均需真机检查。

## 验证记录

本地仅使用 Kotlin/JVM 执行了 17 项纯逻辑检查（包名筛选、敏感词、进度、清洗、去重、限流）。它们不代表 APK 可编译或可运行。

## 上游与参考

- https://github.com/HuberHaYu/Xiaomi-SuperIsland-Playground — SDK，Apache-2.0；由 prepare.py 单独获取，本压缩包不含其源码。
- https://github.com/Xposed-Modules-Repo/io.github.hyperisland — 功能参考，未复制模块代码。
- https://hyperisland.1812z.top/getting-started.html — 原模块需要 Root / LSPosed。
- https://dev.mi.com/xiaomihyperos/documentation/detail?pId=2132 — 官方设备白名单和接入流程。
