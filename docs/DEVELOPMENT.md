# 开发与发布

## GitHub Actions

所有构建、测试和发布均通过 GitHub Actions 执行。

- `Build` 在分支推送或手动触发时运行单元测试、Android Lint，并生成 Debug 和 Release APK。该流程生成的 Release APK 未签名。
- `Release` 通过 `workflow_dispatch` 手动触发。正式版从 `main` 发布，预发布版可选择分支或完整 commit SHA。版本号格式为正式版 `X.Y.Z`、预发布版 `X.Y.Z-rc.N`；发布需要配置 APK 签名 Secrets。每次发布的 `versionCode` 都高于既有正式版和预发布版标签中的最高值。

Release APK 使用 R8 代码优化，不启用资源裁剪；对应的 `mapping.txt` 由 Actions 单独留档，用来还原该次构建的异常堆栈。Debug APK 未启用此优化，不用于判断发布版冷启动耗时。

## 发布更新日志

发布前直接覆盖写入 [`CHANGELOG.md`](CHANGELOG.md)，文件中只保留本次最新版的更新日志，不累积旧版本条目。正式版和预发布版都会将所选源码里的 `docs/CHANGELOG.md` 全文用作 GitHub Release 说明。文件不存在或为空时，发布流程会失败。

## Android Studio

需要 JDK 21。仓库提供 Gradle Wrapper；本地 IDE 可用于源码编辑和代码导航。构建、自动化测试及 APK 打包请使用 GitHub Actions。

## 真机复测：冷启动与首次切页

GitHub Actions 的构建、单测和 Lint 不验证帧耗时。请在同一台真机上对比已签名的非 Debug APK，记录提交、机型、Android 版本和屏幕刷新率。保持相同的应用数据和系统动画设置，不连接散热器。分别记录以下场景，每项建议重复 5 次：

1. **冷启动**：用 ADB 结束应用进程后重新启动，记录 `TotalTime`（初始显示耗时）和 `ActivityTaskManager` 的 `Fully drawn` 日志（主界面绘制完成，不等待权限弹窗或 BLE 自动连接）。首次安装后的第一次启动需单独记录，不和已有数据的冷启动混算。
2. **冷启动后的首次切页**：首页可操作后，重置帧统计，再点击底栏「设置」，等动画结束后导出帧统计。每轮都从冷启动的首页开始。
3. **同进程再次切页**：返回首页，再重置统计、点击「设置」并单独导出。详情页进出或横向拖动也可用相同方法分别采样，不要混在同一份帧统计里。

```bash
pkg=io.github.wxmyyds.coldfront
adb shell am force-stop "$pkg"
adb shell am start -W -n "$pkg/.ui.MainActivity"

# 等到首页可操作后重置，再在手机上做一次待测操作。
adb shell dumpsys gfxinfo "$pkg" reset
# 动画结束后导出；每次采样使用不同文件名。
adb shell dumpsys gfxinfo "$pkg" framestats > first-tab-01.txt
```

帧统计可用来对比同一设备上的掉帧。要定位单个慢帧的主线程、渲染线程或 GPU 开销，再抓取对应操作的系统跟踪。
