# 开发与发布

## GitHub Actions

所有构建、测试和发布均通过 GitHub Actions 执行。

- `Build` 在任意分支推送或手动触发时运行单元测试、Android Lint、模拟器页面回归测试，并生成 Debug 和 Release APK；Pull Request 事件不触发构建。模拟器还会安装启用 R8 和资源压缩的 Release 副本，验证启动、Tab 切换、详情页及旋转恢复。分页回归由 `app` 模块的进程内 Compose 测试执行；Release 导航用例由独立的 `ui-smoke` 模块在应用进程外执行，测试运行时不依赖应用中被 R8 优化的类。该测试副本只使用 CI 临时调试密钥，上传的 Release APK 仍未签名。
- `Release` 通过 `workflow_dispatch` 手动触发。正式版从 `main` 发布，预发布版可选择分支或完整 commit SHA。版本号格式为正式版 `X.Y.Z`、预发布版 `X.Y.Z-rc.N`；发布需要配置 APK 签名 Secrets。

## 发布更新日志

发布前直接覆盖写入 [`CHANGELOG.md`](CHANGELOG.md)，文件中只保留本次最新版的更新日志，不累积旧版本条目。正式版和预发布版都会将所选源码里的 `docs/CHANGELOG.md` 全文用作 GitHub Release 说明。文件不存在或为空时，发布流程会失败。

## 性能验证

Release 启用 R8 代码优化和资源压缩，Debug 保留调试能力。性能对比应使用 Release，固定设备、刷新率、连接状态和操作序列，分别测量冷启动、Tab 切换、纵向滚动及滑块拖动；模拟器功能测试不能代替实机帧耗时测量。BLE 写入、遥测和后台服务仍需连接真实设备验证。

`Build` 和 `Release` 均保存对应 Release 的 `mapping.txt` 为 Actions 产物，用于还原混淆后的异常堆栈。

## Android Studio

需要 JDK 21。仓库提供 Gradle Wrapper；本地 IDE 可用于源码编辑和代码导航。构建、自动化测试及 APK 打包请使用 GitHub Actions。
