# 云盘阅读进度同步

2026-11-10：已实现 OneDrive、Google Drive、Dropbox 的官方授权入口、真实 HTTP API 适配和自动同步调度。当前工作区未提供 OAuth 应用登记及用户授权，**真实账号双设备验收尚未完成**。模拟响应测试与真实服务验收分别记录。

## 使用与范围

设置 → 阅读进度同步 → 选择服务 → 连接账号 → 官方页面授权 → 设置本机名称 → 启用自动同步并保存。另一台设备使用相同应用登记和账号，独立导入相同原件。

- 同步阅读位置，复用第二阶段的离线队列、版本向量、主动回读、冲突选择和本机历史恢复。原书、书签、批注和排版继续使用 `.lgrb` 手动备份，全局书源备份独立。
- 一次选择一个主服务。不同服务、账号、应用登记和应用目录使用不同的同步空间；切换后旧空间的队列保留，重新连接原空间后可继续发送。
- 首次连接或换账号默认暂停。断开连接删除本机令牌和服务偏好，保留同步历史与队列；服务端授权需在对应账号的应用权限页面撤销。
- 翻页约 30–60 秒合并上传，阅读时约 30 秒拉取；后台使用 WorkManager，周期检查最短 15 分钟，失败退避。省电或强制停止可延迟，回到前台会再次检查。
- 接收位置只提示，由用户明确接续，不会自动跳页。设备时钟和最远百分比不用于覆盖判断。

## 官方授权与最小目录

| 服务 | 授权 | 目录及权限 |
| --- | --- | --- |
| OneDrive | 系统浏览器，授权码 + PKCE S256，刷新令牌续期 | Graph `approot`，`Files.ReadWrite.AppFolder offline_access` |
| Google Drive | Google Play 服务原生 `AuthorizationClient`；按已选账号静默续取，需要交互时提示 | 隐藏 `appDataFolder`，`https://www.googleapis.com/auth/drive.appdata` |
| Dropbox | 系统浏览器，授权码 + PKCE S256，`token_access_type=offline` | 开发者后台选择 **App folder**，`files.metadata.read files.content.read files.content.write` |

Client ID、App key 是公开应用标识，不使用 Client Secret。授权码、PKCE verifier、访问及刷新令牌使用 AndroidKeyStore AES-GCM 加密保存在 `noBackupFilesDir`，不进入归档、Android 自动备份或请求日志。Google 的续期由 Google Play 服务处理。令牌临近过期会刷新，API 返回 401 后刷新并重试一次；轮换令牌先持久化。网络失败、权限撤销和 429 均保留待传队列。远端位置 JSON 尚未端到端加密。

官方资料：[Microsoft App Folder](https://learn.microsoft.com/en-us/graph/onedrive-sharepoint-appfolder)、[Microsoft PKCE 授权码流程](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-auth-code-flow)、[Google Android 授权](https://developers.google.com/identity/authorization/android)、[Google 应用数据目录](https://developers.google.com/workspace/drive/api/guides/appdata)、[Dropbox OAuth 指南](https://developers.dropbox.com/oauth-guide)。

## 构建前登记

### OneDrive

1. 在 Microsoft Entra 应用注册中创建公共客户端，平台选 Mobile and desktop applications。如需个人和组织账号，受支持账号类型应同时包含两者；组织策略可能需要管理员同意。不要登记为 SPA 或依赖服务端密钥的 Web 应用。
2. 精确登记回调：Debug `io.legado.app.debug:/oauth/onedrive`；Release `io.legado.app:/oauth/onedrive`。
3. 授予 Microsoft Graph 委托权限 `Files.ReadWrite.AppFolder`，应用同时请求 `offline_access`，不申请全盘权限。
4. Application (client) ID 写入本机 `local.properties` 的 `ONEDRIVE_CLIENT_ID` 后重新构建。

### Dropbox

1. 在 Dropbox App Console 创建 Scoped access 应用，访问类型选 **App folder**。该类型由开发者后台决定，客户端 scope 不能将全盘应用变为应用目录应用。
2. 开启 `files.metadata.read`、`files.content.read`、`files.content.write`。
3. 精确登记回调：Debug `io.legado.app.debug:/oauth/dropbox`；Release `io.legado.app:/oauth/dropbox`。
4. App key 写入 `local.properties` 的 `DROPBOX_APP_KEY` 后重新构建。测试账号须符合应用开发模式的允许范围。

公开配置格式如下，不要填写密码或 Client Secret：

```properties
ONEDRIVE_CLIENT_ID=应用注册的公开Client-ID
DROPBOX_APP_KEY=应用注册的公开App-key
```

缺少标识时，设置页提示当前构建未配置，并禁用对应连接入口。

### Google Drive

1. 在同一 Google Cloud 项目启用 Drive API，配置 Google Auth Platform 品牌、受众、测试用户和 `drive.appdata`。
2. 为包名和实际签名证书创建 **Android** OAuth 客户端：Debug `io.legado.app.debug`，Release `io.legado.app`。各客户端放在同一 Cloud 项目，设备间使用同一应用和项目。此流程不手工填写 Web Client Secret 或 Access Token。
3. 用 `./gradlew.bat :app:signingReport` 获取实际 SHA-1。当前 Debug SHA-1：`A4:F7:89:F7:75:40:DB:B7:D4:FA:04:A8:09:FE:FC:C4:6F:A8:A6:20`。更换机器、签名或渠道后以实际安装包为准。
4. 设备须有 Google Play 服务，并能访问 Google 授权和 Drive API。当前 `emulator-5554`、`emulator-5556` 没有 Google Play 服务，不能完成此原生授权。

## 文件协议与重试

三家云盘共用不可变操作文件，名称为 `<book-key>_<installation-id>_<device-counter>_<payload-sha256>.json`。OneDrive 位于 `approot/<book-key>/`，Dropbox 位于应用目录的 `/shenread-progress-v1/<book-key>/`，Google 位于隐藏 `appDataFolder` 并按书籍前缀分页检索。

- 每台设备只创建和清理自己的操作。按数字计数选最新，下载校验摘要、书籍、设备和计数；同计数不同内容时拒绝并保留待传。
- 丢回执时再次列出并核对同名文件。Dropbox 禁止自动改名，冲突时下载核对；Google 同名重复文件按逻辑名称与摘要去重。
- 新操作写入并重新读取验证后，尽力清理本设备旧操作，云端保留最近两个计数；其他设备文件不删除。本机保留最近 100 个已知位置。尚无跨安装身份淘汰和统一云端清理界面。
- OneDrive 分页仅允许官方 Graph HTTPS 地址；预授权内容下载地址不携带 Bearer 令牌。

## 真实服务双设备验收

本次本地验证：Debug 主应用及测试 APK 构建成功，相关文件 Spotless/Detekt 通过，29 项协议/阅读位置单测通过；API 36 和 API 31 两台模拟器各通过 5 项云盘 API 仪器测试、17 项备份回归；原 WebDAV 24 步双设备工作流通过。设置页已实测四服务切换，以及缺少 OneDrive/Dropbox 应用标识时禁用连接入口。

先登记并安装 Debug 主应用及 app AndroidTest APK，再在两台设备分别完成同一服务、同一账号的官方授权。脚本不接收密码或 Token。

```powershell
./gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
./tools/testing/run-cloud-two-device.ps1 -Provider ONEDRIVE
./tools/testing/run-cloud-two-device.ps1 -Provider GOOGLE_DRIVE
./tools/testing/run-cloud-two-device.ps1 -Provider DROPBOX
```

`-First`、`-Second` 指定设备序列号；每次运行前先在两台设备连接本次服务。脚本核对账号空间哈希，验证双向读写、两端只落盘不发送后重启补传、前读/回读冲突、显式选择、旧会话隔离、WorkManager 自动上传及历史恢复。脚本会暂停测试设备的同步配置，保留专用测试书和云端测试记录，建议使用测试设备及账号。

“只落盘不发送”验证持久队列和重启补传，不代表真实断网验收。还需在两台设备关闭网络后分别阅读、结束进程，恢复网络进入应用，确认补传并出现两个候选。第二阶段本机 WebDAV 测试覆盖网络失败和丢回执。

API 仪器测试使用确定性响应检查请求、分页、上传格式和令牌存储，不代表真实账号已通过。只有上述真实服务脚本全部通过，才生成 `tmp/cloud-<PROVIDER>-live-receipt.json`，包含服务、空间哈希、设备和时间。当前尚未生成真实服务通过回执。
