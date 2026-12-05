## 改了什么

<!-- 一句话：改哪个界面/哪条链路，用户能感知到什么差异 -->

## 为什么

<!-- 对应 issue 或需求；契约相关请链到 PLAN.md 的章节号 -->

## 验证

- [ ] `$ANDROID_TOOLCHAIN_HOME/gw <repo>/android :app:testDebugUnitTest --rerun-tasks` 全绿（贴退出码与用例统计）
- [ ] 按 AGENTS.md §7 验证矩阵补跑了相关测试类
- [ ] 改了显示口径 / 闸门 / 写序时，`FormatTest` / `RefreshGateTest` / `CoordinatorFlowTest` 同批更新
- [ ] `git status --short` 里没有 `build/`、`evidence/`、`token_v2.json`、`.env`
- [ ] 契约有变 → `PLAN.md` 与 `docs/` 同批更新
- [ ] 截图/日志已脱敏（无 token、手机号、服务密码、设备序列号、他人通知与桌面浮窗）

## 备注

<!-- 体积影响、已知不可测项（真机用例、vivo 负一屏）、需要 reviewer 特别注意的点 -->
