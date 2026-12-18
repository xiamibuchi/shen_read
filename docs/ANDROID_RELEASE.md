# Android 手动发版

## 在 GitHub 配置签名

在仓库的 **Settings → Environments** 新建 `android-release`，将可部署分支限制为 `main`。在该环境的 **Environment secrets** 新建四项。

| Secret | 值 |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | 现有 release JKS 的单行 Base64 |
| `ANDROID_KEYSTORE_PASSWORD` | 现有 keystore 的口令 |
| `ANDROID_KEY_ALIAS` | 现有签名条目的别名 |
| `ANDROID_KEY_PASSWORD` | 现有签名条目的口令 |

Windows 可把现有 JKS 编码后直接放入剪贴板，再粘贴到 Secret 输入框。

```powershell
$keystore = Resolve-Path -LiteralPath '<现有 JKS 文件路径>'
[Convert]::ToBase64String([IO.File]::ReadAllBytes($keystore.Path)) | Set-Clipboard
# 粘贴并保存 Secret 后清空剪贴板
Set-Clipboard -Value ''
```

在同一环境的 **Environment variables** 添加 `ANDROID_SIGNING_CERT_SHA256`，填 [Release 签名](SIGNING.md#一当前方案)中现有应用签名证书的 SHA-256。用同一把 JKS 给三个 APK 签名，已安装版本才能覆盖升级。保留密钥的离线备份。

GitHub 只在签名步骤注入这些 Secrets。签名脚本把 JKS 写到 runner 的临时目录，签名结束后清除。Base64 是编码，JKS 的 Base64 和口令都应通过 Environment secrets 保存。

## 版本

发版版本取自根目录 `gradle.properties` 中的两个值，三个 APK 使用相同的包名、版本名和版本码。

| 设置 | 规则 |
| --- | --- |
| `shenreadVersionName` | 用户可见版本。用 `主版本.次版本.修订号`，例如 `1.0.1`，对应 Git 标签 `v1.0.1` |
| `shenreadVersionCode` | Android 用来比较升级顺序的正整数，每次发布都递增，例如从 `1` 到 `2` |

通过 PR 更新版本值并合并到 `main`，再从 `main` 手动运行发版。流程会拒绝重复的标签、同名 Release 草稿和低于已发版本的应用版本。遇到未完成的草稿时，先核对草稿中的资产，确认要重跑后再从 GitHub 删除该草稿。

## 从构建到发布

1. 在 GitHub **Actions → Prepare Android release → Run workflow** 选择 `main` 运行。工作流一次生成三个 APK，使用同一证书签名，校验包名、版本、ABI 和 APK v3 签名，并给每份 APK 生成 SHA-256。
2. 工作流通过后，打开 **Releases** 中的对应草稿，核对提交、发布说明、三个 APK 和 `SHA256SUMS.txt`。可先下载适配的包做一次安装或覆盖升级验收。
3. 点击 **Publish release**。用户从同一个版本页面选择适合自己设备的 APK。词典继续通过独立的手动工作流发布。

| 产物 | 适用设备 |
| --- | --- |
| `ShenRead-v1.0.0-arm64-v8a.apk` | ARM64 Android 手机和平板 |
| `ShenRead-v1.0.0-x86_64.apk` | x86_64 模拟器及 Intel/AMD Android 设备 |
| `ShenRead-v1.0.0-universal.apk` | 同时包含 ARM64 和 x86_64，适合分发给架构未知的设备 |
