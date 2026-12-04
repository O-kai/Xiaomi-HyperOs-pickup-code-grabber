# 工具链版本（2026-12 定版）

## 一、当前组合

| 组件 | 版本 | 位置 / 来源 |
|---|---|---|
| JDK | **Temurin 21.0.13.1+2（LTS）** | `D:\develop\Java\jdk-21.0.13.1+2`，系统 `JAVA_HOME` 与 `PATH` 都指向它 |
| Gradle | 8.6 | `gradle/wrapper/gradle-wrapper.properties` |
| AGP | 8.2.2 | 根 `build.gradle` |
| compileSdk / targetSdk | 34 | `app/build.gradle` |
| minSdk | 28 | 同上 |
| Build Tools | 34.0.0 | Android SDK |
| Xposed API | 82（compileOnly） | `app/build.gradle` |

## 二、为什么是这一套

三个硬约束取交集：

- **AGP 8.2.2** 要求 JDK **≥ 17**；
- **Gradle 8.6** 只能跑在 **JVM 8–21**（22 及以上不支持）；
- 交集 = **17–21**，取 **21**：LTS，Oracle Premier 到 2028-09、Extended 到 2031-09，
  Temurin 免费更新覆盖更久，也是 2026 年的主流版本。

JDK 25 不在交集里，理由见下一节。**JDK 只决定「谁来跑构建器」，不影响 APK 内容**：
`sourceCompatibility` 固定为 11，换 JDK 不会改变产物。

## 三、典型报错（踩过的坑）

```
BUG! exception in phase 'semantic analysis' in source unit '_BuildScript_'
Unsupported class file major version 69
```

含义：Gradle 8.6 内置的 Groovy 编译器读不懂 Java 25 的 class 文件（major 69）。

两个容易误判的点：

1. **不是项目代码的问题**。同一台机器上用 JDK 25 的 `javac` 编译全部源码、跑离线回归都是通过的，
   卡住的只是「编译 `build.gradle` 这一步」。
2. **不改构建脚本时不会报**。Gradle 会缓存编译好的脚本（`$GRADLE_USER_HOME/caches/8.6/scripts/`），
   只要 `build.gradle` 没动就复用缓存，看起来「一直好好的」；一旦改了脚本，缓存失效，当场暴露。

处理：把 `JAVA_HOME` 指回 17–21，不要在 JDK 25 上硬跑。

## 四、环境变量（Machine 级，改完要新开终端）

| 变量 | 值 |
|---|---|
| `JAVA_HOME` | `D:\develop\Java\jdk-21.0.13.1+2` |
| `Path` | 含 `D:\develop\Java\jdk-21.0.13.1+2\bin`（原来的 jdk-25 那条要换掉） |

验证：

```powershell
java -version                                  # 期望 21.0.13.1 ... LTS
cd D:\project\WorkBuddyData\取件码助手\pickup-code-grabber-4.0
.\gradlew.bat :app:assembleDebug
```

## 五、本机其它 JDK（都保留，按需临时切换）

| 目录 | 用途 |
|---|---|
| `jdk-21.0.13.1+2` | **默认** |
| `jdk-17.0.20.1+1` | 备用（AGP 8.2 官方测试版本） |
| `jdk-17.0.21.1+2` | 备用 |
| `jdk-25.0.1` / `jdk-25` | 其它项目用，**不要**设成默认 |
| `jdk1.8.0_281` | 老项目 |

临时切换只影响当前窗口：

```powershell
$env:JAVA_HOME = "D:\develop\Java\jdk-17.0.20.1+1"
```

## 六、什么时候该升级、升到哪

| 触发条件 | 目标组合 |
|---|---|
| 需要 compileSdk 35/36 的新 API | AGP 8.13.2 + Gradle 8.14 + JDK 21 + **Build Tools 35.0.0** + **compileSdk 36** |
| 需要 AGP 9 的新能力 | AGP 9.5 + Gradle 9.6 + JDK 21（新 DSL，全部构建逻辑要重验） |
| 只是「想用更新的 JDK」 | 不值得。JDK 版本不影响 APK 体积、性能或功能 |
| 只是「想用更新的 AGP/Gradle」 | **也不值得**。AGP 只决定怎么打包，产物不变 |

### 升级到 AGP 8.13 的实际步骤（真要做时照这个走）

1. `gradle/wrapper/gradle-wrapper.properties` → `gradle-8.14-bin.zip`；
2. 根 `build.gradle` → `com.android.application` 版本 `8.13.2`；
3. `sdkmanager "build-tools;35.0.0"`（AGP 8.13 的最低要求，当前只有 34.0.0）；
4. 若要 compileSdk 36：`sdkmanager "platforms;android-36"`，同时把
   `tools/run_all_tests.sh` / `run_tests.sh` 里的 `android-34/android.jar` 换掉；
5. 跑 `bash tools/run_all_tests.sh` + 正式签名打包 + 真机安装 + LSPosed 作用域验证；
6. 任何一步过不去，就回退这两个版本号——改动只有两行。

> 已知会碰到的点：`android.overridePathCheck` 在新版可能变成空操作（无害）；
> 自定义源码目录 / 自定义 manifest 路径 / `resources.srcDirs` 打 `META-INF/xposed`
> 这几处是 8.x 的稳定 API，8.13 仍支持，但必须实测确认打包结果里有 `META-INF/xposed/scope.list`。

任何一次升级后必须重跑：`bash tools/run_all_tests.sh` + 正式签名打包 + 真机安装验证。
