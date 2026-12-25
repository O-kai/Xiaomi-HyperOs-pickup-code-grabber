# 4.5.0 发布检查清单

> 当前状态（2026-12-26）：版本已结算为 **4.5.0 / 450**，`release/4.0` 已推送到
> `origin/release/4.0`。**tag、GitHub Release、镜像同步与最终截图统一留到真正发版时再做**；
> 平时只按正常流程推 `release/4.0` 与同步文档。
>
> 顺序不能乱：先保证代码对、文档对，再推送——真正发版时再打 tag / 发 Release / 同步镜像。

---

## 0. 每次推送前（代码层）

```bash
cd D:/project/WorkBuddyData/取件码助手/pickup-code-grabber-4.0

# ① 离线全量回归（以脚本汇总为准，必须全绿）
bash tools/run_all_tests.sh

# ② Gradle 单测 + lint（:app:testDebugUnitTest 0 失败、:app:lintRelease 0 Error）
export JAVA_HOME="D:/develop/Java/jdk-21.0.13.1+2" ANDROID_HOME="D:/develop/android-sdk"
./gradlew :app:testDebugUnitTest :app:lintRelease --offline

# ③ 版本号口径核对（必须是 4.5.0 / 450 两个字段，不要单体系推导）
cat version.properties
git status --short

# ④ 真机冒烟（生产签名包，只 pm install -r，严禁卸载重装）
#    期望：0 崩溃、打开 App 不调 su
#    4.5.0 纪元 450：从 ≤440 升上来提示一次重启，同纪元内不再提示（docs/REBOOT-NOTICE.md）
```

---

## 1. 文档层（推送前改完）

| 文件 | 要做什么 |
|---|---|
| `README.md` | 功能、安装步骤、隐私说明与当前版本号（V4.5.0 / 450）；新用户唯一入口，必须最新 |
| `CHANGELOG.md` | 顶部是 `## [4.5.0]`；发布说明与更新日志口径一致；日期在真正发版日确认 |
| `docs/release-notes-4.5.0.md` | Release 正文的唯一来源；**发版后冻结**，下一版写 `docs/release-notes-next.md` |
| `docs/REBOOT-NOTICE.md` | Hook 纪元 450 口径；发版说明写明「升级后建议重启一次」 |
| `docs/VERSION-MAP.md` | 版本、构建与标签状态 |
| `docs/RELEASE-CHECKLIST-4.0.md` | 本清单 |
| `docs/legacy/` | 4.0 之前的分析文档已归档，**不删、不往主目录搬** |
| `_tmp/` | 审计材料，未跟踪，**不入库、不随推送** |

---

## 2. 平时推送（已采用 SSH，不要用 HTTPS）

HTTPS 走 Windows 凭据管理器，非交互环境取不到密码；SSH 已验证可用
（`ssh -T git@github.com` → `Hi O-kai!`）。

```bash
# 平时只推 release/4.0 分支
git push origin release/4.0
```

**不要用 `--force`**。`main` 的快进（`release/4.0:main`）留到真正发版时再做。

---

## 3. 真正发版时才做的动作（目前全部未做）

- [ ] **按最终版本重拍截图**（首页 / 设置 / 取件记录 / 桌面组件 / 负一屏组件）；旧截图作废
- [ ] 确认 `CHANGELOG.md` 的 `## [4.5.0] - 日期` 并提交
- [ ] 打并推送 tag `v4.5.0`；主仓快进 `main`：
      `git push git@github.com:O-kai/Xiaomi-HyperOs-pickup-code-grabber.git release/4.0:main`
- [ ] 主仓 GitHub Release `v4.5.0`：正文见 §4，附件挂**本地用生产 keystore 签名的 release APK**（CI 只出 debug）
- [ ] **LSPosed 镜像仓库**（`Xposed-Modules-Repo/io.github.okaidev.pickupcode`）：
      - 更新 `SUMMARY` 与 `README.md`（内容见 `docs/mirror/`）
      - tag 必须是 `450-4.5.0`（`versionCode-versionName`），附同一个 APK
      - 用 **classic token**（`github的token/gh-classic.txt`）；fine-grained token 对外部协作者会 403
      - 发完 5~60 分钟内，模块商店页会自动刷新
- [ ] 主仓正文取 tag 的 `docs/release-notes-4.5.0.md`；镜像正文取 tag 的 `docs/mirror/RELEASE-4.5.0.md`（短版，沿用 4.4.0 口径），两边各自与 tag 内文件逐字一致

---

## 4. ⛔ Release 正文只能从 tag 取（4.1.0 事故）

4.1.0 的镜像 Release 把**未发布**的小组件改动（预览背景、预览固定底部）写进了正文。
原因不是抄错，是**取错了版本**：`docs/release-notes-4.1.0.md` 在发版后又跟着
`release/4.0` 往前走了三个提交，发布时读的是工作区文件，不是 tag 里的那份。

发版动作用这条，别用 `cat` / Read 工作区：

```bash
# 主仓与镜像仓的 Release 正文，都从 tag 的树里取
git show v4.5.0:docs/release-notes-4.5.0.md > /tmp/release-body.md
git show v4.5.0:docs/mirror/RELEASE-4.5.0.md > /tmp/mirror-body.md   # 镜像用短版
```

配套两条纪律：

1. **发布后该文件即冻结**，下一版的正文写到 `docs/release-notes-next.md`（发版时再改名），
   CHANGELOG 里也另起 `## [未发布]`，不要往已发版的段落里追加；
2. 发完做一次**逐字比对**：主仓 `body` 必须等于 tag 内 `release-notes-4.5.0.md`，镜像 `body` 必须等于 tag 内 `docs/mirror/RELEASE-4.5.0.md`（4.4.0 起镜像使用短版；关键是都不能混入未发布内容）：
   `GET /repos/{repo}/releases/tags/{tag}` → 比 `body`。差一个段落就是有问题。

---

## 5. 发布时要写进说明的事 + 已知遗留

| 事项 | 说明 |
|---|---|
| **升级后建议重启一次** | `NotiHook` 跑在 `system_server`，LSPosed 只在进程启动时注入；4.5.0 纪元已置 450 |
| **小组件要重加吗** | 负一屏 4×2 布局已升 v9（换资源 ID 强制宿主重建），已添加的组件无需删除重加；更早版本若显示错乱，移除后重加 |
| **权限** | 需要 root（Magisk / KernelSU）+ LSPosed；作用域要勾「系统框架」与「电话/短信」 |
| **App 内包裹提取** | 默认关闭；开启前需勾选菜鸟 / 拼多多作用域，小米设备另需允许「自启动」「被其他应用启动」 |
| **卸载残留** | sqlite3 已搬进应用私有目录，卸载随数据删除；`/data/local/tmp/pickup_sqlite` 会留 3 个配置文本（约 5KB） |
| **ColorOS** | 代码已适配，但维护者无实机，属「未验证」状态 |
| **真机 Hook 闭环** | 重启后真实短信/通知 → 本地库 → 通知/组件 → 已取件 的完整链路尚未走查（不阻塞推送） |
| **4.4.0 漏识别短信** | 仍等一条真实漏识别样本；诊断已补齐持久化事件与短信库对账 |
| **审计 P2** | targetSdk、导出组件、ReDoS 等放到 4.5.0 发版后单独立项 |

---

## 6. 回滚方案（万一）

```bash
# 推送前的 main 位置先在本地留个记号
git branch backup/main-before-4.5.0 origin/main

# 万一要回滚（需要 force，慎用）
# git push --force-with-lease git@github.com:... origin/backup/main-before-4.5.0:main
```
