# 开发与发布

## GitHub Actions

构建、自动化测试及发布均通过 GitHub Actions 执行（JDK 21）。

- `Build` 在分支推送或手动触发时运行单元测试、Android Lint，并生成 Debug 和 Release APK。该流程生成的 Release APK 未签名。
- `Release` 通过 `workflow_dispatch` 手动触发。正式版从 `main` 发布，预发布版可选择分支或完整 commit SHA。版本号格式为正式版 `X.Y.Z`、预发布版 `X.Y.Z-rc.N`；发布需要配置 APK 签名 Secrets。每次发布的 `versionCode` 都高于既有正式版和预发布版标签中的最高值。

Release 附件命名为 `ColdFront-<tag>.apk`，例如 `ColdFront-v1.0.1.apk` 或 `ColdFront-v1.0.2-rc.1.apk`。APK 使用 R8 代码优化；Actions 保留对应的 `mapping.txt` 供还原堆栈。

## 蓝奏云同步

`Release` 会先验证[目标文件夹](https://wwamg.lanzoue.com/b00ybgc8mf)，再将同一份已签名 APK 发布到 GitHub 和蓝奏云。发布前在仓库 `Settings → Secrets and variables → Actions` 配置：

- **Secret `LANZOU_COOKIE`**：蓝奏云已登录请求中的 `Cookie` 头的值，不含 `Cookie:`，不要写进仓库。
- **Variable `LANZOU_FOLDER_ID`**：目标文件夹在蓝奏云管理后台的数字 ID，不是分享码 `b00ybgc8mf`。

蓝奏云使用网页接口。发布时只选择可信的源码分支或提交。如果 GitHub 已发布但蓝奏云上传失败，先检查目标目录，再从该 GitHub Release 下载同名 APK 手动补传，不要重跑同一版本的发布。

## 发布更新日志

发布前用本次变更覆盖 [`CHANGELOG.md`](CHANGELOG.md)。发布流程将该文件用作 GitHub Release 说明，缺失或为空时拒绝发布。
