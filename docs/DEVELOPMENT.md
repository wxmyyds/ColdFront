# 开发与发布

## GitHub Actions

所有构建、测试和发布均通过 GitHub Actions 执行。

- `Build` 在分支推送或手动触发时运行单元测试、Android Lint，并生成 Debug 和 Release APK。该流程生成的 Release APK 未签名。
- `Release` 通过 `workflow_dispatch` 手动触发。正式版从 `main` 发布，预发布版可选择分支或完整 commit SHA。版本号格式为正式版 `X.Y.Z`、预发布版 `X.Y.Z-rc.N`；发布需要配置 APK 签名 Secrets。每次发布的 `versionCode` 都高于既有正式版和预发布版标签中的最高值。

## 发布更新日志

发布前直接覆盖写入 [`CHANGELOG.md`](CHANGELOG.md)，文件中只保留本次最新版的更新日志，不累积旧版本条目。正式版和预发布版都会将所选源码里的 `docs/CHANGELOG.md` 全文用作 GitHub Release 说明。文件不存在或为空时，发布流程会失败。

## Android Studio

需要 JDK 21。仓库提供 Gradle Wrapper；本地 IDE 可用于源码编辑和代码导航。构建、自动化测试及 APK 打包请使用 GitHub Actions。
