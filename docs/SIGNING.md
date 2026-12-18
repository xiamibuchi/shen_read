# Release 签名

> 本文档记录签名方案的生成方式、参数选择与恢复方法。
> **口令不存在于任何代码或文档中**，只在本机 `local.properties`。

## 一、当前方案

| 项 | 值 |
|---|---|
| keystore 文件 | `legado-release.jks`（项目根目录，已被 `.gitignore` 排除） |
| 别名 | `legado` |
| 算法 | RSA **4096** 位，SHA384withRSA 自签名证书 |
| 有效期 | 2026-11-05 → **2126-10-12**（36,500 天） |
| 签名方案 | **v3**（`APK Signature Scheme v3`） |
| 口令存放 | `local.properties` 的 `RELEASE_*` 四项 |

证书 DN：

```
CN=Legado Arch, OU=Personal, O=Personal, L=, ST=, C=CN
SHA-256: 68b6ea40bffb9619e56ce7f76e15a8cc749ff6d8218931b526923f866cd67a27
```

## 二、为什么只启用 v3

AGP 9.5 实测：`enableV3Signing = true` 会**取代** v2 而非叠加 ——
同时设 `v2=true` 与 `v3=true` 时，`apksigner` 报告产物里只有 v3 块。

| 方案 | 适用的 Android 版本 | 本项目（minSdk 31）是否需要 |
|---|---|---|
| v1 (JAR signing) | API < 24 | ❌ 关 |
| v2 | API 24+ | ❌ 能力被 v3 完全包含 |
| **v3** | **API 28+** | ✅ 启用，且额外支持密钥轮换 |
| v4 | API 30+ | 可选，需 `.idsig` 文件，暂不启用 |

minSdk 31 = Android 12，v3 足够且是其中最新可用的方案。

## 三、重新生成（keystore 丢失时**不要**轻易执行）

```bash
keytool -genkeypair -v \
  -keystore legado-release.jks \
  -alias legado \
  -keyalg RSA -keysize 4096 \
  -validity 36500 \
  -storepass <口令> -keypass <口令> \
  -dname "CN=Legado Arch, OU=Personal, O=Personal, L=, ST=, C=CN"
```

⚠️ **重新生成意味着换了 App 身份。** 已安装的设备无法覆盖升级，
必须先卸载（本地数据全丢）。只有在 keystore 确实丢失时才这样做。

## 四、验证

```bash
apksigner verify --verbose --print-certs \
  app/build/outputs/apk/release/app-release.apk
```

期望输出：

```
Verifies
Verified using v1 scheme (JAR signing): false
Verified using v2 scheme (APK Signature Scheme v2): false
Verified using v3 scheme (APK Signature Scheme v3): true
```

## 五、备份清单（务必照做）

丢失 keystore = 永远无法给已安装的设备升级。

需要备份**两样东西**，缺一不可：

1. `legado-release.jks` 文件
2. `local.properties` 里的 `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_PASSWORD`

建议存放：

- [ ] 本地加密压缩包
- [ ] 私有网盘 / 私有 Git（**不要**放公开仓库）
- [ ] 口令单独记在密码管理器里，与 keystore 分开存放

## 六、CI 场景

CI 上没有 `local.properties`，此时：

- `app/build.gradle.kts` 检测到 keystore 缺失 → **跳过签名配置并打印警告**
- release 构建仍然成功，只是产出 **unsigned APK**（不能安装）

这是刻意设计：让 CI 的编译验证不被密钥阻止，同时用警告提醒产物不可用。
若 CI 需要真签名，把 keystore 以 base64 存为 Secret，构建前还原到项目根目录并生成 `local.properties`。
