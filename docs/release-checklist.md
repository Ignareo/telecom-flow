# 发布检查表

面向「把当前工作区发成 GitHub Release」的执行清单。逐项打钩，每项都给了**命令或证据路径**；
命令里 `<repo>` 指仓库根，`$ANDROID_TOOLCHAIN_HOME` 是本机工具链目录（见 [AGENTS.md](../AGENTS.md) §3）。
证据统一留 `evidence/release-prep/`（gitignore，不入库），**每次发布新建一个子目录**，
当前包取证在 `evidence/release-1.2.0/`（`report.md` + 签名 APK），v1.1.0 历史基线在 `evidence/release-prep/`（01–08 日志 + `00-SUMMARY.md`）。

> 本清单中的「实测值」来自 2026-12-05 的一次完整发布预演，可作为对账基准；
> 版本号、体积、测试数会随代码变化，重跑后以新日志为准。

## A. 版本与代码基线

- [ ] **版本双升**：`versionCode` 与 `versionName` 同时改，且只改一处（唯一来源）。
  ```bash
  grep -nE "versionCode|versionName" android/app/build.gradle.kts
  # 基线：versionCode = 4 / versionName = "1.1.0"
  ```
- [ ] **工作区干净可解释**：`git status --short` 里的每一项都能对上本次发布内容
  （未提交改动已包含在本次出包里；`build/`、`evidence/`、`token_v2.json`、`.env` 不得出现）。
  ```bash
  git status --short
  ```
- [ ] **CHANGELOG 已更新**：本节版本在 [CHANGELOG.md](../CHANGELOG.md) 有对应小节，
  `[Unreleased]` 里只剩下一版内容（或已并入本节）。见「E. CHANGELOG 与 Release notes」。

## B. 构建与体积

- [ ] **全量单测**（必须 `--rerun-tasks`，否则命中缓存等于没跑）：
  ```bash
  $ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks
  # 基线：BUILD SUCCESSFUL，513 tests / 0 failures / 0 errors / 1 skipped
  # skipped 唯一项：RealApiProbeTest#realQuery_matchesHomeFormatting（真实网络探针，设计上跳过）
  # 统计来源：android/app/build/test-results/testDebugUnitTest/*.xml（逐类汇总，不要只看控制台）
  ```
- [ ] **instrumentation 源码可编译**（不跑设备）：
  ```bash
  $ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:compileDebugAndroidTestKotlin
  # 基线：BUILD SUCCESSFUL；真机用例本身见「G. 已知不可测项」
  ```
- [ ] **出 release 包**（R8 + 资源裁剪，产物已签名）：
  ```bash
  $ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:assembleRelease
  # 基线：BUILD SUCCESSFUL；产物 android/app/build/outputs/apk/release/TelecomFlow-v1.1.0-release.apk
  ```
- [ ] **体积门禁**：
  ```bash
  tools/check_size.sh android/app/build/outputs/apk/release/TelecomFlow-v<版本>-release.apk
  # 退出码：0 通过 / 1 超限 / 2 找不到 APK；阈值 6,291,456 字节
  # 基线（v1.1.0 发布包，正式证书签名）：4,909,394 字节（4.68 MiB），余量 1,382,062 字节
  ```
- [ ] **APK 元信息对账**（包名 / 版本 / SDK / ABI / 无 debuggable）：
  ```bash
  $ANDROID_TOOLCHAIN_HOME/sdk/build-tools/37.0.0/aapt2 dump badging <APK>
  # 基线：com.keke.telecomflow versionCode=4 versionName=1.1.0；minSdk 36 / targetSdk 37；
  #       native-code: arm64-v8a（单 ABI）；无 application-debuggable
  ```

## C. 签名

- [ ] **确认用的是哪张证书**（v1.1.0 起发布包是**自签发布证书**，不是调试证书）：
  ```bash
  apksigner verify --print-certs <APK>
  # v1.1.0 实测：DN = CN=telecom-flow, OU=Personal, O=telecom-flow, L=Shanghai, ST=Shanghai, C=CN
  #            SHA-256 = 4a6dc6b21aaf1d5138b155a5b2e5571fdd98eb52630fdfeedb2ba44ac9f17d40
  # 历史基线（0.2.0–1.0.x，仅作对照）：DN = C=US, O=Android, CN=Android Debug
  #                               SHA-256 = 79e2c999ee85ae4380e55aa41bd4c8e8f44a7ae55393e2ce0a6b18e8fe941c84
  # 默认回落成因仍在：android/keystore.properties 不存在 → 本地构建回落 $HOME/.android/debug.keystore
  #                   （所以自己 clone 后 assembleRelease 出来的是 debug 证书，与 Release 包签名不同）
  ```
- [ ] **发布说明里写明签名形态与切换代价**：Release 包是自签证书，自用侧载；
  从旧 debug 包切换（或今后换证）**必须卸载重装、丢 datastore 凭据与历史**，
  详见 [SECURITY.md](../SECURITY.md)「关于签名」一节，Release notes 里写清并链过去。
- [ ] **私钥不入库**：`android/keystore.properties` 与 `*.jks` 必须在 `.gitignore` 内（权限 600）；
  推仓库前跑一次 `gh api repos/<owner>/<repo>/git/trees/main?recursive=1 --jq '.tree[].path' | grep -E "jks|keystore.properties"` 期望 0 命中。

## D. 产物与发布

- [ ] **APK 命名**：`TelecomFlow-v<versionName>-release.apk`（由 `androidComponents.onVariants` 生成，不要手工改名）。
- [ ] **SHA-256 记录并贴进 Release**：
  ```bash
  shasum -a 256 <APK>
  # 基线：2de382030d3376eec8af662c7d7c551f1816b2913ba03e1ddfe6cb7783a03652
  ```
- [ ] **打 tag**（`v` + versionName，annotated tag）：
  ```bash
  git tag -a v1.1.0 -m "v1.1.0" <commit>
  git push origin v1.1.0
  ```
- [ ] **GitHub Release**：以 tag 建 Release，标题 `v1.1.0`，附件挂 release APK，正文用「E. Release notes 模板」。
- [ ] **仓库元数据**：description（≤120 字）、topics（`android` `kotlin` `jetpack-compose` `glance`
  `china-telecom` `traffic-monitor`）；About 右侧的社交预览见下一条。
- [ ] **social preview（1280×640，人工上传）**：GitHub → Settings → Social preview → Upload image。
  素材文件：`docs/media/social-preview.png`（1280×640）；渲染入口 `tools/banner/`，
  README 首屏图同目录（`docs/media/preview-dark.png` / `preview-light.png`）。
  上传动作仍是网页端人工操作，**脚本无法代做**；上传后回看仓库首页右侧预览是否被裁切。
- [ ] **README 同步**：徽章（license / release / API）、版本号、功能段与本版一致；README 与文档属
  其他人的写域，发布前由维护者按 [AGENTS.md](../AGENTS.md) §8 校对。

## E. CHANGELOG 与 Release notes

- [ ] **CHANGELOG 更新**：本节内容并入 [CHANGELOG.md](../CHANGELOG.md) 对应版本小节；
  版本小节里的每条都能追溯到 `git log --oneline` 或 `git status --short`（不写内部施工过程）。
- [ ] **Release notes 模板**（把 `<...>` 换成实际值；素材取自本清单的实测值）：

  ```markdown
  ## 电信流量助手 v1.1.0

  自用侧载版本：定时拉取中国电信套餐数据，桌面小组件 / 常驻通知 / 首页三处展示。

  ### 本次变更
  - 首页与设置页按原型重排（读数优先 + 平面区块 + 行式排版）
  - 本机已用流量卡片、每日用量折线图（当月逐日，可横向滑动、点选看数值）

  ### 安装
  - 系统要求：Android 16 及以上（minSdk 36），仅 arm64-v8a
  - 下载 `TelecomFlow-v1.1.0-release.apk` 后侧载；升级用 `adb install -r` 可保留数据
  - SHA-256：`<sha256>`
  - 签名：自签发布证书 `CN=telecom-flow`（V2 + V3，指纹 4a6dc6b2…c9f17d40，详见 SECURITY.md）

  ### 已知限制
  - 只支持中国电信；不支持负一屏（未验证）
  - 需要用电脑端 `tools/get_token.py` 导出 token 后手动粘贴导入
  ```

## F. 公开前的审计

- [ ] **敏感信息扫描（手机号）**：只允许两类号码，出现其它 11 位号码即 FAIL：
  ```bash
  git grep -nE "1[3-9][0-9]{9}"
  # 允许清单：13800000000（测试/脚本占位符，17 行）
  #           18912345678（ShiftTest.kt 里连续数字合成的输入向量，1 行，非真实号码）
  # 基线：判定口径是「有没有清单外的 11 位号码」，不写死命中行数
  # 注意：本清单与 .github/workflows/checks.yml 里也会出现这两个号码的字面量（允许清单引用），
  #       入库后命中行数会增加，同样落在允许清单内；判定口径是「有没有清单外的 11 位号码」，不是行数
  ```
- [ ] **fixtures 脱敏**：`grep -cE '1[3-9][0-9]{9}' tools/fixtures/*.json` 全部为 0。
- [ ] **本机绝对路径**：`git grep -n '/Users/'` 期望 0 命中（文档用 `$ANDROID_TOOLCHAIN_HOME` / `<repo>`）。
- [ ] **凭据类文件未被跟踪**：
  ```bash
  git check-ignore -v tools/token_v2.json .env tools/.env android/keystore.properties evidence/x.log docs/shots/x.png
  # 每行都应有命中；反向断言：git check-ignore -q docs/media/x.png 必须**不命中**（发布截图要能入库）
  ```
- [ ] **占位符清零**（不能把待填地址带进公开仓库）：
  ```bash
  # 只看发布面文件；协议/脚本里刻意保留的字段占位（如 PLAN.md、docs/protocol.md 的字段名）不算
  git grep -nE '<[A-Z]{5,}[^>]*>' -- SECURITY.md CHANGELOG.md .github/
  # 期望：只命中脱敏示例 <PHONE> / <TOKEN> / <PASSWORD>；邮箱占位与仓库 URL 占位必须为 0
  ```
  邮箱占位与仓库 URL 占位不许进公开仓库：安全报告走 Security Advisories 单一渠道；
  Issue 模板的 `contact_links` 不写绝对 URL（仓库无 remote 时写死会成为死链/占位）。
- [ ] **相对链接可解析**：
  ```bash
  python3 - <<'PY'
  import os, re
  bad = []
  for md in ["README.md","SECURITY.md","CONTRIBUTING.md","CHANGELOG.md","docs/release-checklist.md"]:
      if not os.path.exists(md): continue
      base = os.path.dirname(md)   # 相对链接按文件所在目录解析
      for t in re.findall(r"\]\(([^)\s]+)\)", open(md, encoding="utf-8").read()):
          if t.startswith(("http://","https://","mailto:","#","<")): continue
          p = t.split("#")[0]
          if p and not os.path.exists(os.path.join(base, p)): bad.append(f"{md} -> {t}")
  print("\n".join(bad) or "links OK")
  PY
  # 仓库里没有独立的 check_links.py，直接用上面的内联脚本（与 .github/workflows/checks.yml 同口径）
  ```
- [ ] **docs 索引**：新增的文档必须被 [docs/README.md](README.md) 索引；`docs/release-checklist.md`
  是否已进索引要确认（索引文件属文档他人写域，缺行时提给对应 owner，不自行改）。
- [ ] **提交作者邮箱会随 git 历史公开**：
  ```bash
  git config user.email
  git log --format='%ae' | sort -u
  # 公开前确认邮箱是否愿意暴露；可改用 GitHub noreply 地址（<id>+<user>@users.noreply.github.com）
  # 只影响后续提交；**不要擅自 rewrite 历史**（改写会改变所有 commit hash 与 tag）
  ```
- [ ] **仓库公开内容审计（待用户决策，不在本清单内自行处理）**：
  - `PLAN-2.md`：套餐名 / 结转三字段的**未实施**增量计划（全仓无对应实现），公开会被误读成已发布能力。
  - `PLAN.md`：契约真源，含中国电信接口地址与请求混淆细节。
  - 处理方式（继续公开 / 移入 `docs/archive/` / 私有化或 `git rm --cached` + gitignore）由用户拍板；
    本清单只登记「待决策」，不做删除或改写。

## G. CI / 仓库卫生

- [ ] **checks.yml**（`.github/workflows/checks.yml`，`ubuntu-latest`，不依赖 Android SDK）：
  本机等价命令是上面的 F 段扫描 + 链接检查；**已在 push 触发下实跑成功**（run 47542316313 / 47542777695，
  均 success，`gh run list` 可复查）。
- [ ] **android-ci.yml**（`.github/workflows/android-ci.yml`）：`workflow_dispatch` + 自托管 runner
  （label `android-sdk-37`），跑 `:app:testDebugUnitTest`。**仍未实跑验证**（无自托管 runner 可 dispatch）；
  不能改成 `ubuntu-latest`——托管镜像没有 `platforms;android-37.2`（compileSdk 37 + minor 2），必然失败。
- [ ] 两个 workflow 的成败都**不作为发布门禁**；发布门禁是本清单 B 段的本地命令。

## H. 已知不可测项（发布说明里如实告知，不要写成「已验证」）

- [ ] **真机 instrumentation 未跑**：`connectedDebugAndroidTest` 需要在线设备；本次 `adb devices` 为空，
  只做到 `:app:compileDebugAndroidTestKotlin`（编译通过）。真机用例清单见 [docs/testing.md](testing.md)。
- [ ] **vivo 负一屏（原子组件）未验证**：只做过调研（`tools/research-m5.md`），不做支持承诺。
- [ ] **android-ci.yml 未在 Actions 实跑**（checks.yml 已实跑通过，见 G 段；Android 单测 job 需自托管 runner）。
- [ ] **Android 16（API 36）安装行为未实测**：本机基线设备是 Android 17（API 37）。

## 证据索引

当前包（v1.2.0）在前，历史基线（v1.1.0）在后；全部只指向本地 `evidence/`（gitignore，不入库）。

| 项 | 路径 |
|---|---|
| **v1.2.0 汇总（当前包）** | `evidence/release-1.2.0/report.md`（4,963,455 字节 / 4.73 MiB，余量 1,328,001 字节，513 tests / 0 failures / 0 errors / 1 skipped，37 类） |
| **v1.2.0 正式签名包** | `evidence/release-1.2.0/TelecomFlow-v1.2.0-release.apk`（`CN=telecom-flow`，sha256 `4a6dc6b2…7d40`） |
| v1.1.0 基线 · 汇总（签名前构建） | `evidence/release-prep/build/00-SUMMARY.md` |
| v1.1.0 基线 · 全量单测 | `evidence/release-prep/build/01-unit-tests.log`（v1.1.0 当时的 **413** 例；当前 513 例见上方 v1.2.0 汇总） |
| v1.1.0 基线 · assembleRelease | `evidence/release-prep/build/02-assemble-release.log` |
| v1.1.0 基线 · check_size | `evidence/release-prep/release-signed/05-check-size.log`（4,909,394 字节 / 4.68 MiB，余量 1,382,062，退出 0） |
| v1.1.0 基线 · aapt2 badging | `evidence/release-prep/release-signed/04-aapt2-badging.log` |
| v1.1.0 基线 · 签名证书 | `evidence/release-prep/release-signed/03-apksigner-verify.log`、`07-signature-scheme-matrix.log`（`CN=telecom-flow`，V2 + V3） |
| v1.1.0 基线 · 正式签名包摘要 | `evidence/release-prep/release-signed/00-SIGNED-SUMMARY.md`（4,909,394 B / sha256 0e98af…ade42） |
| v1.1.0 基线 · instrumentation 编译 | `evidence/release-prep/build/06-compile-androidtest.log` |
| v1.1.0 基线 · 体积构成 | `evidence/release-prep/build/07-apk-contents.log` |
| v1.1.0 基线 · SHA-256（签名前构建） | `evidence/release-prep/build/08-apk-sha256.log` |
| v1.1.0 基线 · 发布包文件改动 | `evidence/release-prep/release-pack.log` |
