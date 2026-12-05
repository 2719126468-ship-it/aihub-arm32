# CI 侧构建要点（给 workflows 作者）

## 环境
- runner: `ubuntu-latest`
- JDK: `temurin 17`（`actions/setup-java@v4`）
- Android SDK: 预装在 runner 里，无需另装；只要 `compileSdk 34`（platform 34 已随镜像提供）
- Gradle: `gradle/actions/setup-gradle@v4`，版本 8.7（**不用 ./gradlew**，仓库里没有 wrapper jar）

## 关键命令

```bash
# 构建
gradle :app-webview:assembleDebug :app-webview:assembleRelease \
       :app-native:assembleDebug :app-native:assembleRelease

# 单元测试（app-native 的 SSE 解析，9 个用例）
gradle :app-native:testDebugUnitTest

# 零 native 断言（必须为 0）
unzip -l app-webview/build/outputs/apk/debug/app-webview-debug.apk | grep -c 'lib/'

# badging 断言（不能出现 native-code 行）
aapt2 dump badging app-webview/build/outputs/apk/debug/app-webview-debug.apk | grep -c '^native-code'
```

## 签名降级
`app-webview/build.gradle` 与 `app-native/build.gradle` 里：

```groovy
signingConfig System.getenv('RELEASE_STORE_FILE') != null ? signingConfigs.release : signingConfigs.debug
```

即：secrets 存在 → 用 secrets 里的 keystore；缺失 → 自动降级 debug 签名，仍然产出可安装 APK。
签名块本身也包在 `if (System.getenv('RELEASE_STORE_FILE') != null)` 里，
避免 AGP 报 "SigningConfig 缺少 storeFile"。

需要注入的四个环境变量：

```
RELEASE_STORE_FILE        keystore 文件路径（CI 里先 base64 解码落地到 runner 临时目录）
RELEASE_STORE_PASSWORD    仓库密码
RELEASE_KEY_ALIAS         别名
RELEASE_KEY_PASSWORD      别名密码
```

## 本地已实测通过（Termux aarch64）
- `:app-webview:assembleDebug` → BUILD SUCCESSFUL，APK 5.0 MB
- `:app-webview:assembleRelease` → BUILD SUCCESSFUL，APK 4.0 MB
- `:app-native:assembleDebug` + `:app-native:testDebugUnitTest` → BUILD SUCCESSFUL，9/9 用例通过
- `:app-native:assembleRelease` → BUILD SUCCESSFUL，APK 4.8 MB
- 四个 APK 的 `lib/` 条目数全部为 0；`aapt2 dump badging` 全部无 `native-code` 行
- 自定义 keystore 签名路径已跑通（证书 CN=AI Hub）

## Termux 特有的坑（CI 上不会遇到）
- AGP 默认从 Maven 拉 `aapt2-8.5.2-*-linux`（x86_64 ELF），在 Android/aarch64 上
  `Exec format error`。本机通过
  `-Pandroid.aapt2FromMavenOverride=/data/data/com.termux/files/usr/bin/aapt2`
  指向 Termux 的 aarch64 aapt2 解决；CI 上是 x86_64，**不需要**这个参数。
- 同理不用 `./gradlew`：仓库里没有 `gradle-wrapper.jar`，CI 用 setup-gradle 提供的 `gradle` 命令。
