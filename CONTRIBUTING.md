# 贡献指引

本仓库是单设备自用的 Android 应用（Kotlin / Compose / Glance），约定比通用开源模板更紧：
没有依赖注入框架、没有多模块、没有后端，所有约束都在 [AGENTS.md](AGENTS.md) 与契约 [PLAN.md](PLAN.md) 里。
提交前请先读完 [AGENTS.md](AGENTS.md) §0（提交自检）、§5（不变量）、§6（敏感信息）、§8（检查清单）。

## 1. 命令入口只有一个

本机**没有** `gradle` 命令，也不要直接敲 `./gradlew`。所有 Gradle 操作走工具链入口：

```bash
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android <task>
```

它自己 source `env.sh`，钉好 JDK 21 / `ANDROID_HOME` / `GRADLE_USER_HOME`。常用 task：

```bash
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleDebug
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --tests "com.keke.telecomflow.plan.PlanCalculatorTest"
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleRelease
```

仓库里的 GitHub Actions workflow（`.github/workflows/android-ci.yml`）是另一条路径（runner 上直接用
`android/gradlew`），它只跑 JVM 单测，**不代表本机工具链的等价验证**。

## 2. 改哪跑哪

验证矩阵见 [AGENTS.md](AGENTS.md) §7 的表格（闸门 / 协调器、alarm、解析、凭据、快照、计算与格式化、
通知与设置跳转、缓存开关、构建与体积）。按改动范围挑必跑项，**不要只跑自己新加的那个类**。
改格式/文案口径要同时改 `ui.FormatTest`；改闸门要同时覆盖 `RefreshGateTest` 与 `CoordinatorFlowTest`。

提交前最小集：

```bash
$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks   # 全绿
git status --short   # 不应出现 build/、evidence/、token_v2.json、.env
```

## 3. 写域

| 路径 | 归属 | 规则 |
|---|---|---|
| `android/app/src/main/java/com/keke/telecomflow/**` | 产品代码 | 跟随既有风格；不新增依赖 |
| `android/app/src/test/**`、`androidTest/**` | 测试 | 断言落在**状态**上，不落在打印文案上 |
| `android/app/build.gradle.kts`、`gradle/libs.versions.toml` | 构建 | 改版本/依赖要说明对 APK 体积的影响 |
| `tools/**` | 电脑端脚本与 fixtures | fixtures 入库前必须脱敏 |
| `PLAN.md` | 契约真源 | **契约变更先改这里**，再改代码与文档 |
| `docs/**`、`README.md`、`AGENTS.md` | 文档 | 与代码同步；不写绝对路径与真实凭据 |
| `IMPLEMENTATION.md` | 施工记录 | 只读，不做「顺手更新」 |
| `evidence/`、`docs/shots/` | 本地证据 | gitignore，不入库 |

多人并行时只改自己的写域；要跨域先同步，不要「先改了再说」。

## 4. 不新增依赖

`android/gradle/libs.versions.toml` 里的依赖是刻意收敛的结果：13 条 `implementation`，全部是
androidx / OkHttp / kotlinx.serialization，APK 已经贴着 6 MiB 体积门禁（阈值 6,291,456 字节）。
新增运行时依赖需要先说明：为什么现有实现做不到、会给 APK 增加多少字节（`assembleRelease` 前后
对比 + `tools/check_size.sh`）、有没有更小的替代。测试依赖同理——JVM 单测不要引入需要真机或网络的库。

## 5. 敏感信息

- 手机号 / 序列号 / UDID：代码与文档只出现占位符 `<PHONE>`；真机序列号只留后 6 位。
- token：只允许出现在 `tools/token_v2.json`（600，已 gitignore）与设备上的 `datastore/auth.preferences_pb`（密文）；
  文档里写 `<TOKEN>`。
- 服务密码：只从环境变量 / `tools/.env` / `getpass` 读，禁止命令行参数、日志、仓库文件。
- fixtures：入库前脱敏，自检 `grep -c "1[3-9][0-9]\{9\}" tools/fixtures/*.json` 必须全为 0。
- `evidence/`、`docs/shots/`、`*.log`、`logcat*.txt` 不入库（可能含设备序列号与桌面浮窗）。
- 提交前明确跑一次：`git grep -nE "1[3-9][0-9]{9}"` 与 `git grep -n "/Users/"`，命中要能解释成占位符。

## 6. 安全与许可

- 漏洞请走私密渠道，见 [SECURITY.md](SECURITY.md)；不要开公开 issue 复述 token/手机号。
- 代码以 [MIT](LICENSE) 发布。
- 当前 release 产物用**调试证书**签名，属已知限制，详见 SECURITY.md「关于 debug 证书签名」。

## 7. 提 PR

改动保持单一主题，PR 描述里写：改了什么、为什么、跑了哪些验证命令（贴命令与退出码），
界面/行为变化附脱敏截图。PR 模板会提示这几项。
