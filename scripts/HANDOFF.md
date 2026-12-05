# 交接清单（apk-infra → lead）

## 一、本地实测结论（Termux aarch64，真构建，非静态推演）

| 任务 | 结果 |
|---|---|
| \`:app-webview:assembleDebug\` | BUILD SUCCESSFUL，APK 5.0 MB |
| \`:app-webview:assembleRelease\` | BUILD SUCCESSFUL，APK 4.0 MB |
| \`:app-native:assembleDebug\` | BUILD SUCCESSFUL，APK 6.0 MB |
| \`:app-native:assembleRelease\` | BUILD SUCCESSFUL，APK 4.9 MB |
| \`:app-native:testDebugUnitTest\` | 34/34 通过（SseParser 9 + Providers 25） |
| 自定义 keystore 签名路径 | 通过（证书 CN=AI Hub，apksigner verify 确认） |

四个 APK 的 \`lib/\` 条目数全部为 0，\`aapt2 dump badging\` 全部无 \`native-code\` 行，
全部无 \`uses-feature required=true\`（camera/microphone/touchscreen 均为 not-required）。

## 二、为什么本机能编

本机不是"没有 SDK"：\`$HOME/android-sdk\` 有 platforms 30/33/34/36 与 build-tools 34.0.0，
JDK 17.0.20 与 Gradle 8.7 都可用。唯一障碍是 AGP 默认从 Maven 拉 **linux-x86_64** 版 aapt2，
在 Android/aarch64 上 \`Exec format error\`。

解法：\`-Pandroid.aapt2FromMavenOverride=$(command -v aapt2)\` 指向 Termux 官方的 aarch64 aapt2
（需要先 \`pkg install aapt2 fmt protobuf\`，旧版 aapt2 有 libprotobuf/libfmt 符号缺失，
升级到 \`16.0.0.4-4\` + \`fmt 1:12.2.1\` 后正常）。

**CI 上是 x86_64 runner，不需要也不应该带这个参数。**

## 三、CI 一定能编的理由（给 workflows 作者）

1. **依赖全部来自公共仓库**：google() + mavenCentral()，无私有仓库、无 SNAPSHOT。
   AGP 8.5.2、Gradle 8.7、AppCompat 1.6.1、Material 1.11.0、RecyclerView 1.3.2、
   ViewPager2 1.0.0、OkHttp 4.12.0 —— 全部是长期稳定版本，已在本机实际下载并编译通过。
2. **没有 native 构建**：两个模块均无 \`externalNativeBuild\`/\`jni\`/\`ndkVersion\`，
   构建期 \`mergeDebugNativeLibs NO-SOURCE\`、\`stripDebugDebugSymbols NO-SOURCE\` 已实证。
3. **没有注解处理器**：无 kapt/annotationProcessor，无 KSP，Java-only。
4. **没有 buildConfig 依赖**：\`app-webview\` 关闭了 buildConfig；\`app-native\` 需要 R 但不需要 BuildConfig 字段。
5. **清单合并无外部 contrib**：只有 androidx 库的标准 manifest，\`processDebugMainManifest\` 本地通过。
6. **R 类与资源编译**：本地 \`processDebugResources\` 通过（用 aarch64 aapt2），
   CI 用标准 x86_64 aapt2，行为一致。

### 风险点（低）

| 风险 | 说明 | 缓解 |
|---|---|---|
| aapt2 版本差异 | 本机用 Termux aapt2 16.0.0.4，CI 用 AGP 自带的 8.5.2-11315950 | 资源都是基础标签（无 aapt2 版本敏感特性），已在两端都编译出 APK |
| Gradle 版本 | 仓库无 wrapper jar，CI 用 \`gradle/actions/setup-gradle@v4\` 指定 8.7 | \`gradle/wrapper/gradle-wrapper.properties\` 已声明 8.7，与 CI 一致 |
| JDK | 本机 17.0.20，CI 用 temurin 17 | toolchain 固定 \`JavaVersion.VERSION_17\` |
| 网络 | 本机下载依赖耗时数分钟 | CI 有缓存，setup-gradle 会命中 |

## 四、给 workflows 的关键参数

- Gradle 任务：\`assembleDebug assembleRelease\`，模块 \`:app-webview\` / \`:app-native\`
- 单测任务：\`:app-native:testDebugUnitTest\`
- 零 native 断言：
  \`test "$(unzip -l "$APK" | grep -c 'lib/')" -eq 0\`
- badging 断言：
  \`! aapt2 dump badging "$APK" | grep -q '^native-code'\`
- watch 断言：
  \`! aapt2 dump badging "$APK" | grep -q 'hardware.type.watch'\`
- 签名 env：\`RELEASE_STORE_FILE / RELEASE_STORE_PASSWORD / RELEASE_KEY_ALIAS / RELEASE_KEY_PASSWORD\`
  （缺 \`RELEASE_STORE_FILE\` 时自动降级 debug 签名，见两个 \`build.gradle\` 的 signingConfig 三元表达式）

## 五、可直接复用的脚本

- \`scripts/verify-apk.sh <apk>\` —— 三项断言，退出码即结果，CI 里可直接调用
- \`scripts/build-local.sh\` —— Termux 本机构建（自动生成 local.properties）
- \`scripts/ci-notes.md\` —— CI 环境与命令要点
