# 工具链版本（2026-12-30 更新）

## 当前组合

| 组件 | 版本 | 位置 / 来源 |
|---|---|---|
| JDK | **Temurin 21.0.13.1+2（LTS）** | `D:\develop\Java\jdk-21.0.13.1+2`；本机构建使用该 JDK |
| Gradle | 9.3.1 | `gradle/wrapper/gradle-wrapper.properties` |
| AGP | 9.1.1 | 根 `build.gradle` |
| compileSdk / targetSdk | 37 / 35 | `app/build.gradle`（targetSdk 于 4.5.0.dev 从 34 升到 35） |
| minSdk | 28 | `app/build.gradle` |
| Build Tools | 37.0.0 | `app/build.gradle` |
| Java 源码/目标 | 17 | `app/build.gradle` |
| libxposed API / service | 102.0.0 | `app/build.gradle`（API 仅 compileOnly） |
| Robolectric | 4.17 | `app/build.gradle`（Gradle 单测） |
| Room | 2.6.1 | `app/build.gradle`（仅 App 进程） |

## 关键约束

- **AGP 9.1.1 + Gradle 9.3.1** 支撑 `compileSdk 37` 与 libxposed API 102 的构建；
  不要退回 AGP 8.x / Gradle 8.x 的旧组合（与当前 Android 37 类路径不匹配）。
- JDK 用 **21**（LTS，落在 Gradle 9.x 的支持区间）；升级 JDK 前先跑完整回归与
  `:app:testDebugUnitTest :app:lintRelease :app:assembleRelease`。
- `sourceCompatibility / targetCompatibility = 17`，JDK 只决定构建器，不改 APK 字节码级别。

## 非 ASCII 检出目录

项目路径含中文时，根 `build.gradle` 会把构建目录重定向到**与检出目录同盘的 ASCII 目录**
（当前为 `D:\_pickup-build-<hash>`），也可用 `-PpickupBuildDir=...` 或
`PICKUP_BUILD_DIR` 覆盖。`tools/run_all_tests.sh` 通过 `:app:printBuildDir` 读取同一目录，
不会读到旧类。

## 常用命令

```bash
# 全量离线回归（规则、通知、小组件、后端、数据、诊断）
bash tools/run_all_tests.sh

# Gradle 单测 + lint + 生产签名构建
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease --offline \
  -PPICKUP_KEYSTORE="<keystore>" -PPICKUP_KEYSTORE_PASS="<pass>" -PPICKUP_KEY_ALIAS=pickupcode
```

## 真机与 ABI 注意

- `assets/sqlite3/sqlite3` 与 `assets/sqlite3/lib/*.so` 均为 **16KB LOAD 对齐**（已用 ELF
  program header 检查）；targetSdk 35 在 16KB 页设备上可用。
- targetSdk 35 当前在主题里设置 `android:windowOptOutEdgeToEdgeEnforcement=true` 保持既有
  自绘布局；若未来完全迁移到 edge-to-edge / targetSdk 36+，需逐页补 WindowInsets 处理并
  在 K90 上重拍关键页面。
- 构建环境：Android SDK Platform 37.0、Build Tools 37.0.0；Windows 上签名与真机安装走
  `tools/install_release.sh` 的 `pm install -r` 约定，**禁止卸载重装**。
