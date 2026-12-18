# 网址加书与远程书库

入口位于书架右上角更多菜单：**网址加书**、**远程书库**。离开页面后任务继续执行，结果也显示在下载管理中。

## 网址加书

- 每行一个网址，一批最多 200 项；同批重复网址及仍在处理的重复任务去重。
- 自动识别综合响应类型、下载文件名和文件头；详情页交给书源解析，文件下载后走已有本地导入。
- 可手动选择“详情网址”或“文件直链”。详情解析与搜索页、书源加书预览共用 `FindBookByUrlUseCase` 的书源匹配规则：显式指定、详情正则、同域书源；普通自动匹配只使用启用的书源。
- 使用 `AddSearchHitToShelfUseCase` 保存网络书；复用仓库返回的稳定图书身份，避免换源后再次添加当前网址产生重复书。
- 逐条保留成功、失败原因、取消及待确认状态；支持暂停、继续，失败项可重试。
- TXT 等待编码预览确认。书籍压缩包等待选择包内图书，分别建立任务；EPUB、阅读备份与图片漫画包继续使用原有导入器。

支持格式以本地解析器为准：TXT、EPUB、PDF、受支持的无 DRM Kindle 图书、ZIP／RAR／7z 图片包及其中受支持的书籍文件。不因参考项目识别某个扩展名就宣称具备对应阅读引擎。

## WebDAV 与 NAS

- NAS 通过其 WebDAV 服务接入；支持端口、反向代理子路径、域名及 IPv6 地址，Basic／Digest 认证。SMB、NFS 和厂商专属接口未实现。
- 可复用阅读同步的 WebDAV 账号，并单独填写相对目录；无需启用自动进度同步。同步账号或地址改变后，须编辑书库并保存，明确确认关联。
- 独立服务器保存稳定 ID；修改内外网地址时保留此 ID，远端关联使用根目录下的相对路径。
- 账号密码保存在设备 `noBackupFilesDir` 的加密文件中，使用 Android Keystore。空密码输入保留已存密码，可显式清除。
- HTTP 和无效／自签名证书分别由每个书库显式选择；设置不影响其他书库或书源网络。
- 浏览使用 `PROPFIND Depth:1`，不自动创建目录，支持只读账号。目录限制为 20000 项／16 MiB 响应；搜索作用于当前目录，可按名称、修改时间、大小排序。
- 显示已导入状态，支持多选下载；相同内容沿用本地内容哈希去重，可关联多个服务器、路径或压缩包成员。同名不同内容可作为不同图书存在。
- 单文件最多 2 GiB；下载过程中检查空间与取消，强 ETag 可用于续传。无可靠验证器时重试重新下载。
- 本地图书可上传原件到当前目录。同名默认冲突，明确选择覆盖时要求强 ETag，并使用条件请求避免覆盖期间的远端变更。

## 远程更新与一致性

远端关联单独保存服务器 ID、相对路径、压缩包成员、图书 ID、ETag、修改时间和大小。删除本地图书会级联删除其关联；移除服务器不删除本地原件与阅读记录。

“检查并更新原件”比较远端版本，下载前后再次检查文件是否变化。新原件完整下载并解析后才替换，图书 ID、用户书名、分组、封面设置、书签与标注保留。失败保留旧原件和位置。

更新通过阅读位置写入器隔离旧阅读会话。TXT 原位置保留内容锚点，由原有解析器重新定位；EPUB 优先匹配资源与章节标题，固定页面优先匹配页面身份。无法精确匹配的阅读位置需要核对，标注保留原锚点，不静默删除。

图书、关联与公共下载任务成功结果在同一事务提交。网址加书和书库任务进入现有 `download_tasks`，
由 `AssetDownloadRunner` 与现有 Android 下载调度器执行，复用断点、限速、有限重试及暂停取消。
进程重启恢复排队／中断任务，保留暂停、失败、取消和待确认状态。下载管理使用同一列表筛选、排序和批量操作。
具体公共层和协议边界见 [下载管理](DOWNLOAD_MANAGEMENT.md)。

## 代码入口与验收

- `feature/bookshelf/.../library/`：网址、目录、服务器表单、编码／压缩包选择及任务结果。
- `core/data/.../remotelibrary/`：独立账号、认证、HTTP 和 WebDAV 目录解析。
- `core/data/.../repository/RemoteLibraryRepository.kt`：导入阶段、上传及远程关联；公共下载记录为状态来源。
- `core/data/.../download/`：公共执行器、文件下载器、并发席位和持久文件布局。
- `sync/work/.../LibraryImportWorker.kt`：书源加书适配、公共队列入口、旧 Worker 转交与启动恢复。
- `core/database/`：v20 → v21 新增业务表；v21 → v22 将书库传输迁入公共下载表。

在仓库根目录通过本机存储运行器执行，日志及设备产物写入任务 artifacts：

```powershell
pwsh -NoProfile -File ~/.config/dev-storage/run.ps1 remote-library pwsh -NoProfile -File tools/testing/run-library-checks.ps1 Unit
pwsh -NoProfile -File ~/.config/dev-storage/run.ps1 remote-library pwsh -NoProfile -File tools/testing/run-library-checks.ps1 Quality
pwsh -NoProfile -File ~/.config/dev-storage/run.ps1 remote-library pwsh -NoProfile -File tools/testing/run-library-checks.ps1 Build
pwsh -NoProfile -File ~/.config/dev-storage/run.ps1 remote-library pwsh -NoProfile -File tools/testing/run-library-checks.ps1 Device
pwsh -NoProfile -File ~/.config/dev-storage/run.ps1 remote-library pwsh -NoProfile -File tools/testing/run-library-checks.ps1 Migration
```

`Quality`／`Format` 限定本专题相关文件，不处理其他进行中的改动。网络单测使用本地 WebDAV fixture；设备测试验证实际书架入口、编码确认、明暗主题、重名与去重、更新回滚、上传冲突及包内选择。模拟服务不能代替真实 NAS 的厂商兼容验收，也不代表大文件、低空间、实际证书和所有断网时序已实测。

### 2026-11-20 验收

| 检查 | 结果 |
| --- | --- |
| WebDAV／HTTP、网址匹配及统一加书单测 | 19/19 通过；包含停滞响应取消与稳定图书身份 |
| 架构测试 | 22/22 通过 |
| `legado_api31` 专项设备流程 | 3/3 通过 |
| v20 → v21 数据库升级及关联级联删除 | 1/1 通过 |
| 既有 Maestro TXT 导入、翻页与续读流程 | 1/1 通过 |
| 相关文件 Spotless／detekt、Debug 与测试 APK 构建 | 通过 |
| 实际界面 | 已查看网址逐项结果及书库明暗主题截图 |
| Studio 运行会话 | 在 `emulator-5554` 运行 Debug 应用，Live Edit 自动模式；实际进入新增远程书库入口 |

真实 NAS、实际自签名证书、2 GiB 边界及低空间场景未实机验证。

### 2026-11-21 下载公共层收敛验收

| 检查 | 结果 |
| --- | --- |
| 文件下载、公共并发、WebDAV、网址匹配、加书及下载列表单测 | 54/54 通过 |
| 架构测试 | 22/22 通过 |
| `legado_api31` 书库、章节、普通文件及媒体设备回归 | 12 项通过；API 34 调度补位专属测试 1 项跳过 |
| v21 → v22 升级 | 1/1 通过；原任务、暂停／待确认状态、阅读位置和重复迁移均保留正确 |
| 既有 Maestro TXT 导入、翻页、进程重启续读 | 1/1 通过 |
| 相关文件 Spotless／detekt、Debug 与测试 APK | 通过 |
| 实际界面与运行 | 已查看统一列表的待确认卡片、筛选和批量取消；Studio Run 建立自动 Live Edit 会话，并实际进入下载管理 |

设备回归包含书库暂停后的 Range 续传、共享重试预算在中断后保留、手动重试重置预算、旧临时文件名恢复、
HLS／DASH 下载后断网播放，以及原有导入、更新回滚和关联流程。回归还修复了章节任务的旧暂停快照覆盖
新取消意图的问题；被动观察不能再覆盖显式暂停／取消。

最终验收产物位于本机 `DEV_STORAGE_ROOT/artifacts/shen_read-f381e9985f/download-consolidation/`：
`20261121T004121-d4f4f188`（设备）、`20261121T004233-5df8d14f`（升级）、
`20261121T004253-faf094aa`（单测）、`20261121T004308-0f097bca`（代码检查）、
`20261121T004323-e8a22058`（构建、架构与 Studio 回执）、`20261121T004344-72db555c`（Maestro）。

本轮未增加真实 NAS、自签名证书、超大文件／低空间及 API 34 真设备后台调度的验收结论。
