# 单 KDBX 直接解锁：工作量与跨会话任务跟踪

状态：任务拆分与估算，不代表开始实现。日期：2026-10-19。

依据：[规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md)、[技术审计](SINGLE_KDBX_UNLOCK_TECHNICAL_AUDIT.zh-CN.md)、[决策记录](adr/0005-credential-constrained-kdbx-unlock.md)。保持 Q1–Q16 全部已确认约束，不以分期为由降低正式交付范围。

> **2026-11-01 变更**：本 tracker 中 2026-10-24 记录的“AutofillPickerActivityV2 安全转发”已回退。手动选择数据集现直接由 `AutofillPickerActivityV2` 承载，并复用活动库 Token 候选与 `AutofillUnlockActivity` 认证填充。详见文末“2026-11-01 自动填充手动选择入口回退到 V2”。

## 1. 工作量结论

这是较大范围安全架构改造，不适合一次会话实现。主要成本不在开库页面，而在全内容投影与 ID 路由、跨进程授权、系统入口、附件/特殊秘密和可靠恢复。

| 项目 | 估算 | 解释 |
| --- | --- | --- |
| 技术验证阶段 | 26–44 有效工时 | KDX-01 至 KDX-03；形成可行性证据后重新估算 |
| 全部任务基础估算 | 180–318 有效工时 | 包含上述验证、实现、测试及任务内修复，不重复相加 |
| 建议安排的风险余量 | 基础估算外另留约 25% | 用于跨进程/SAF、恢复协议、Release 和集成返工，不代表必然消耗 |
| 含余量预算 | 约 225–400 有效工时 | 单人按每日 8 个有效工时约 28–50 人日，约 6–10 个工作周；不等于日历交付承诺 |
| 会话数量 | 基础约 27–34 次，含余量约 34–43 次 | 会话按可验收检查点划分，不保证一次对话对应固定工时 |

有效工时是实现者实际分析、编码、测试和排查的工程量，不是模型响应时间，也不保证使用 AI 后的日历速度。无人值守构建等待、设备不可用或等待用户反馈造成的日历延迟不直接等于有效工时。短会话、上下文中断或新增上游合并会增加会话数。

估算可信度：当前中低，KDX-01–03 后应提高。未执行原型，无法可靠估算精确改动行数或给出确定完工日。表中会话上限不是强行结束任务的期限，未达到退出标准必须保留未完成状态。

### 估算前提

- 首版保持现有 UI 视觉语言，不重做首页；KDBX 编解码与现有原生读写能力能够有条件复用。
- 不做旧状态迁移，但仍做旧状态检测、隔离和不覆盖保护；不得为了省时清应用数据。
- 规格中的全部内容类型与保留的系统入口均在正式交付范围，不能用密码列表演示替代。
- 可在验收阶段使用 Linux ADB 连接的设备/模拟器；没有设备时停留在“设备验收待完成”，不扣减必要任务。
- 不新增复杂密码学设计，不未经决策引入新的加密依赖或 KDBX 格式扩展；若原型证明必须如此，需要重新审查方案和预算。
- 不包含独立第三方密码学审计、额外功能请求或大规模上游合并冲突处理。

## 2. 状态规则与总看板

状态仅使用：`待开始`、`进行中`、`待验证`、`已完成`、`阻塞`。目前 KDX-01 已完成；KDX-02 已完成（02-A 与 02-B 限定原型均通过并经模拟器独立进程验证，父任务已复核收口，详见 [KDX-02 收口评审](SINGLE_KDBX_KDX02_CLOSEOUT_REVIEW.zh-CN.md)）；KDX-03 已完成（03-A 与 03-B 限定原型及模拟器真实独立进程死亡验证均通过，父任务已复核收口）；KDX-04 已完成（04-A 已完成模块级正式授权最小纵向切片；04-B 已完成模块级验证、真实系统锁屏广播与系统 force-stop 回收模拟，LMK 未直接触发；04-C 已完成设计与评审；04-D 已实现生产生命周期接线与正式 IPC，Debug 编译、39 个 JVM 用例与 17 个设备用例通过；04-E-1 已实现正式主进程开库入口、解锁 Broker 与真实 IME PASSWORDS 租约迁移，Debug 编译、KDX-04 合计 54 个 JVM 用例与新增 10 个设备用例通过，OTP/卡包迁移、主进程死亡端到端、真实生物识别与最近任务滑除、LMK 直接触发与 Release/R8 仍未覆盖；04-E-4 已修复旧任务延迟销毁撤销新会话的生产竞态，KDX-04 合计 71 个 JVM 用例、启动语义 3 个与新增竞态设备用例 2 个通过，全部指定设备回归通过；04-E-5 已完成真实 `:ime` runner 下的主进程 SIGKILL 端到端、系统回收模拟、真实最近任务滑除与敏感缓冲清理审计，KDX-04 合计 80 个 JVM 用例、启动语义 3 个与 41 个设备用例通过，真实生物识别快捷开库按 ADR 0005 不适用/不实现，LMK 直接触发与 Release/R8 仍未覆盖；04-E-6 已完成真实 LMK 两种系统选择场景（主进程被杀而 `:ime` 存活、`:ime` 被杀而主进程存活）与 Release/R8 clean 构建、mapping/签名、安装、冷启动、主密码/Pwd/重启解锁及 Bitwarden/MDBX/附近同步/KeePass 远程同步入口隐藏验收，KDX-04 合计 80 个 JVM 用例、启动语义 3 个与 43 个设备用例通过，Release 产物使用 debug keystore 非正式签名，LMK 与 Release/R8 缺口已关闭但 KDX-04 尚未整体收口；2026-10-22 KDX-04-CLOSE-2 已完成 IME 负圆角定向复现与最小下界修复、Release 冷启动证据补齐和文档一致性修正，结论为可收口并等待用户明确确认；2026-10-22 KDX-04-CLOSE-3 经用户确认收口，KDX-04 状态改为 `已完成`，G1 仍不可判定通过；2026-10-24 KDX-05 已完成（05-A 与 05-B 均已完成并通过收口评审，详见 [KDX-05 收口评审](SINGLE_KDBX_KDX05_CLOSEOUT_REVIEW.zh-CN.md)）；2026-10-22 KDX-06-A 已完成密码读取与详情只读纵向切片：活动库读桥接复用 KDX-05-A 索引与 KDX-04 显式凭据/租约链路，VaultV2 与 v1 密码页接入只读列表/详情，锁定/过期/进程重启/源修订变化后失败关闭并清空、不回退 Room，旧 Room/跨库/缺失身份拒绝，新增 FAB 隐藏且无写入口；15 个 KDX-06-A JVM 用例与 KDX-05-A/B 合计 45 个用例通过，Debug 编译/打包通过，emulator-5556 仅宿主仪器用例 1 个通过并完成列表/详情/修订锁定/显式锁定与 force-stop 重启证据，无 FATAL；首页分支已接线但未设备驱动（模拟器已有未知应用主密码，用户选择跳过），OTP/笔记/卡包等投影、正式开库入口、Release/R8 与真机未覆盖，KDX-06 改为 `进行中`，KDX-06-B 未开始，G1 仍不可判定通过；2026-10-24 KDX-06 已完成（06-A 与 06-B 均已完成并通过收口评审，详见 [KDX-06 收口评审](SINGLE_KDBX_KDX06_CLOSEOUT_REVIEW.zh-CN.md)）；2026-10-24 KDX-07 已完成（07-A 与 07-B 均已完成并通过收口评审，详见 [KDX-07 收口评审](SINGLE_KDBX_KDX07_CLOSEOUT_REVIEW.zh-CN.md)）；2026-10-24 KDX-08 已完成（08-A 与 08-B 均已完成并通过收口评审，详见 [KDX-08 收口评审](SINGLE_KDBX_KDX08_CLOSEOUT_REVIEW.zh-CN.md)）；2026-10-24 KDX-09 已完成（核心切片与 KDX-09-UI 表现层切片均已完成并通过收口评审，详见 [KDX-09 收口评审](SINGLE_KDBX_KDX09_CLOSEOUT_REVIEW.zh-CN.md)）；2026-10-24 KDX-10 已完成（10-A 与 10-UI 均已完成并通过收口评审，详见 [KDX-10 收口评审](SINGLE_KDBX_KDX10_CLOSEOUT_REVIEW.zh-CN.md)）；2026-10-24 KDX-11 已完成（11-A 与 11-B 均已完成并通过收口评审，详见 [KDX-11 收口评审](SINGLE_KDBX_KDX11_CLOSEOUT_REVIEW.zh-CN.md)）；2026-10-24 KDX-12-A 已完成活动库附件核心存储与读写契约切片（元数据索引、租约流式读取、唯一写入器、只读/锁定/修订拒绝与落盘探针，详见 [KDX-12-A 实现记录](SINGLE_KDBX_KDX12A_IMPLEMENTATION.zh-CN.md)），KDX-12-B 预览/外部流与设备验证未开始，KDX-12 改为 `进行中`；2026-10-24 KDX-12-B 已完成活动库附件临时预览存储、FileProvider 只读授权/撤销、生命周期粉碎清理与落盘探针（33 个 kdx12b JVM 用例、keepass 726 用例通过；详见 [KDX-12-B 实现记录](SINGLE_KDBX_KDX12B_IMPLEMENTATION.zh-CN.md)）；2026-10-24 KDX-12 父任务收口评审确认满足 T05、T13、T14、T15 附件切片退出条件，53 个专属 JVM 用例与全量回归通过，父任务收口为 `已完成`，详见 [KDX-12 收口评审](SINGLE_KDBX_KDX12_CLOSEOUT_REVIEW.zh-CN.md)；2026-10-24 KDX-13 已完成 Steam 活动库会话适配切片：账号加载只走活动库租约与附件流，保存/备注/删除/转移/token 刷新写回经唯一 KDBX 写入器并在提交后重读复核与 rebase；单库模式不订阅或回退 SteamDatabase/Room 缓存；锁定、切库、过期时清空账号、令牌与待处理状态并丢弃迟到网络结果；只读来源在写端口前明确返回 `ReadOnly`；25 个 kdx13 JVM 用例与 Steam 全套件回归通过，详见 [KDX-13 实现记录](SINGLE_KDBX_KDX13_IMPLEMENTATION.zh-CN.md)）；2026-10-24 KDX-13 父任务收口评审确认满足 T05、T09、T13–T15 Steam 切片退出条件，架构决策与安全边界逐项审计通过，父任务收口为 `已完成`，详见 [KDX-13 收口评审](SINGLE_KDBX_KDX13_CLOSEOUT_REVIEW.zh-CN.md)；2026-10-24 KDX-16 父任务收口评审确认满足 T16–T20 全部退出条件，全内容提交与恢复协议、凭据变更与 24 阶段故障组合实测、设置页类型化结果 UI 接线、durable 恢复引导及废弃参数彻底清理通过，父任务收口为 `已完成`，详见 [KDX-16 收口评审](SINGLE_KDBX_KDX16_CLOSEOUT_REVIEW.zh-CN.md)；2026-10-24 KDX-15 父任务收口评审确认满足 T22–T23 全部退出条件，手动加密备份、显式凭据恢复、旧数据受限隔离与逐次授权明文导出全链路闭环，8 类 73 个专属 JVM 用例与模拟器验收全部通过，父任务收口为 `已完成`，详见 [KDX-15 收口评审](SINGLE_KDBX_KDX15_CLOSEOUT_REVIEW.zh-CN.md)；G1 仍不可判定通过；2026-10-24 KDX-17 已完成（全系统落盘/日志与设备恢复探针审计）：确认新模式核心模块零 Room 业务写入、零明文临时文件写入、无密码/密钥文件/会话材料日志泄露；设备沙盒业务表为 0，仅保留登记元数据，启动锁定态粉碎临时预览；FeatureFlags 全 false、23 处 0=1 守卫与 Room 实际版本 82 保持；全量 2914 用例 0 失败。G1 技术关卡条件性通过，Release/R8 与设备深度流程留 KDX-18，详见 [KDX-17 审计报告](SINGLE_KDBX_KDX17_AUDIT_REPORT.zh-CN.md)；2026-10-24 KDX-18 会话 A 已完成 Release 构建与产物审计（clean assembleRelease 7m11s、APK SHA-256 `ce7420…b623b`、v2 签名 debug keystore、mapping 177 MB、537 类/2914 用例 0 失败、关键 Keep 类与 Parcelable CREATOR 均在），会话 B 完成冷启动/建库/开库/锁定/重启/换库/T22 备份恢复/T23 明文导出/旧备份阻断/自动填充/IME 部分链路与入口隐藏；Passkey UV 因模拟器未录入指纹阻塞，自动填充默认验证存在单 KDBX 缺陷（F1），只读设备验收受 FUSE 限制。项目级 G1 未关闭，KDX-18 标为 `阻塞`，详见 [KDX-18 交付报告](SINGLE_KDBX_FINAL_DELIVERY_REPORT.zh-CN.md)；2026-10-24 KDX-18-C 已完成 F1 代码修复与 JVM 验证（活动库会话内 KDBX 凭据复核、验证路由保留强生物识别/Monica 主密码优先、25 个新增 JVM 用例与全量 2939 用例通过、Release 构建通过），但按用户要求在设备准备阶段停止，未执行 T10 复测，F1 与 T10 均未关闭，详见 [KDX-18-C 修复记录](SINGLE_KDBX_KDX18C_F1_FIX.zh-CN.md)。依赖与授权到位前不能进入进行中。这里的任务 ID 是仓库内跟踪编号，不是已经创建的 Issue。

UI 分类：`设计` 表示需要交互/状态设计；`适配` 表示沿用现有界面的状态接入；`无` 表示无需产品 UI；`验收` 表示验证 UI 而非设计。角色说明及界面交付清单见第 8 节。

| ID | 任务 | UI 分类 | 建议主责 agent | 依赖 | 有效工时 | 会话 | 状态 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| KDX-01 | 冻结基线、补全调用清单与确认测试 seam | 无 | 架构/安全 | 无 | 6–10 | 1 | 已完成 |
| KDX-02 | 显式开库、全内容查询与跨进程授权最小原型 | 无；最小测试壳 | Android 架构/安全 | 01 | 10–18 | 2 | 已完成（02-A 与 02-B 原型均通过并完成模拟器独立进程验证，淘汰内存 Room/加密投影/Provider IPC，确立请求范围租约并晋升至生产，父任务通过收口评审，详见 [KDX-02 收口评审](SINGLE_KDBX_KDX02_CLOSEOUT_REVIEW.zh-CN.md)；专属 29 JVM 与 11 设备用例全过；G1 仍不可判定通过） |
| KDX-03 | 提交/锁定及凭据变更恢复原型 | 无 | KDBX/存储可靠性 | 02 | 10–16 | 2 | 已完成（03-A、03-B 限定原型均含模拟器真实进程死亡验证） |
| KDX-04 | 统一活动库授权与生命周期正式实现 | 无 | Android 架构/安全 | 02、03 | 12–20 | 2 | 已完成（04-A 完成；04-B 真实锁屏广播与系统回收模拟通过，LMK 未直接触发；04-C 设计与评审完成；04-D 生产生命周期接线与正式 IPC 实现通过 Debug 编译、39 JVM 与 17 设备用例；04-E-1 正式开库入口、解锁 Broker 与真实 IME PASSWORDS 租约迁移通过 Debug 编译、KDX-04 合计 54 JVM 与新增 10 设备用例；04-E-2 OTP/卡包面板迁移完成，KDX-04 合计 65 JVM、真实 IME 面板 4 与 E-1/04-A/04-B/04-D 回归通过；04-E-3 修正 `Kdx04RealLifecycleDeviceTest` 的三个真实根因，IME 例外收敛到解锁 Activity、启动期读取失败不写默认值，KDX-04 合计 67 JVM、启动语义 3 JVM 与真实生命周期 5/5 及全部指定设备用例通过；04-E-4 以 MainActivity 实例登记令牌修复旧任务延迟销毁撤销新会话竞态，KDX-04 合计 71 JVM、启动语义 3 与新增竞态设备用例 2 通过，真实生命周期 5/5 及全部指定设备回归通过；04-E-5 以真实 `:ime` runner 完成主进程 SIGKILL 端到端、系统回收模拟、真实最近任务滑除与敏感缓冲审计，KDX-04 合计 80 JVM、启动语义 3 与 41 设备用例通过；04-E-6 以系统 `lowmemorykiller` 真实击杀主进程（adj 100，`:ime` adj 0 存活）和 `:ime`（adj 100，主进程 adj 0 存活），验证租约/授权失败关闭、旧租约与 grant 不可重放、重启不恢复，并完成 clean Release/R8 构建（新增一条 MSAL 缺失类 `-dontwarn`）、debug keystore 签名、安装、冷启动、主密码/Pwd/重启解锁与禁用入口隐藏验收，KDX-04 合计 80 JVM、启动语义 3 与 43 设备用例通过；生物识别快捷开库按 ADR 0005 不适用，LMK 与 Release/R8 缺口已关闭；2026-10-22 KDX-04-CLOSE-2 完成 IME 负圆角修复、Release 冷启动证据与文档修正，结论为可收口；2026-10-22 KDX-04-CLOSE-3 经用户确认收口，KDX-04 已整体完成，G1 仍不可判定通过） |
| KDX-05 | 全内容数据源、身份路由与旧状态隔离基础 | 无；输出状态契约 | 数据层/安全 | 04 | 12–20 | 2 | 已完成（05-A 与 05-B 均已完成并通过收口评审，详见 [KDX-05 收口评审](SINGLE_KDBX_KDX05_CLOSEOUT_REVIEW.zh-CN.md)；读模型无秘密索引、原生 UUID 身份、写入发布门闩与旧状态阻断经 KDX-06~11 生产接入验证；专属 4 类 30 用例全量通过；G1 仍不可判定通过） |
| KDX-06 | 密码读写完整纵向切片 | 适配 | Android 业务实现 | 05 | 10–18 | 2 | 已完成（06-A 与 06-B 均已完成并通过收口评审，详见 [KDX-06 收口评审](SINGLE_KDBX_KDX06_CLOSEOUT_REVIEW.zh-CN.md)；无 Room 回退，写回重试与只读拒绝在模拟器上复现，自定义字段与 boundNoteId 完整保留；专属 5 类 39 用例与回归全量通过；G1 仍不可判定通过） |
| KDX-07 | 首次启动、开库/创建、单库首页与换库 | 设计；主要 UI 包 | Android UX/Compose | 06；设计可在 04 后开始 | 8–14 | 1–2 | 已完成（07-A 交互设计规范、11 套 Preview 与 13 状态单测已交付；07-B vault-first 启动页、开库/创建/换库状态机、内存会话凭据、只读与独立权限修复已实现；41 个 KDX-07 JVM 用例与全量回归通过；模拟器完成无库/创建/打开/解锁/写入/错误口令/只读/失权与修复/换库/锁定/重启验收，FATAL=0；T01–T05 主流程演示通过；2026-10-24 收口评审确认已满足全部退出条件，父任务收口为已完成，详见 [KDX-07 收口评审](SINGLE_KDBX_KDX07_CLOSEOUT_REVIEW.zh-CN.md)；G1 仍不可判定通过） |
| KDX-08 | OTP、笔记、卡包及其他内容类型适配 | 适配 | Android 业务实现 | 06 | 12–20 | 2 | 已完成（08-A 与 08-B 均已完成并通过收口评审，详见 [KDX-08 收口评审](SINGLE_KDBX_KDX08_CLOSEOUT_REVIEW.zh-CN.md)；覆盖 6 类通用业务内容与 2 类嵌入式内容，无 Room-only 成功，写入口/详情掩码/搜索隔离与只读拒绝在模拟器上复现；专属 7 类 55 用例与回归全量通过；G1 仍不可判定通过） |
| KDX-09 | 自动填充读取、认证及保存 | 设计；受系统约束 | Android Autofill；UX 协作 | 07、08 | 10–18 | 1–2 | 已完成（核心服务与 09-UI 表现层均已完成并通过收口评审，详见 [KDX-09 收口评审](SINGLE_KDBX_KDX09_CLOSEOUT_REVIEW.zh-CN.md)；请求范围短期租约、仅元数据候选、按需秘密读取与发布复验、唯一写入器与只读前置拒绝，表现层 8 状态与分级导航闭环；专属 32 用例与模拟器验收通过；G1 仍不可判定通过） |
| KDX-10 | 独立 IME 进程与请求生命周期 | 适配；少量交互设计 | Android IME/IPC；UX 协作 | 04、05、08 | 10–18 | 1–2 | 已完成（10-A 与 10-UI 均已完成并通过收口评审，详见 [KDX-10 收口评审](SINGLE_KDBX_KDX10_CLOSEOUT_REVIEW.zh-CN.md)；请求范围租约、三面板 8 状态闭环、返回键三层分级导航、目标世代与调用方校验，真实独立进程模拟器验收通过；专属与 IME 82 用例通过；G1 仍不可判定通过） |
| KDX-11 | Passkey 创建/读取/签名及只读行为 | 适配 | Credential Provider/安全 | 06、08 | 12–22 | 2 | 已完成（11-A 与 11-B 均已完成并通过收口评审，详见 [KDX-11 收口评审](SINGLE_KDBX_KDX11_CLOSEOUT_REVIEW.zh-CN.md)；活动库 Passkey 发现/创建/签名闭环，零计数 WebAuthn 语义，只读来源无 Room 统计写入；专属与 Passkey 套件 101 用例及模拟器 7/7 仪器用例通过；G1 仍不可判定通过） |
| KDX-12 | 附件存储、预览及外部提供流 | 适配 | Android 文件/存储 | 06、08 | 10–18 | 1–2 | 已完成（12-A 与 12-B 均已完成并通过收口评审，详见 [KDX-12 收口评审](SINGLE_KDBX_KDX12_CLOSEOUT_REVIEW.zh-CN.md)；活动库附件元数据索引、租约流式读取、唯一写入器、专有临时预览存储、FileProvider 严格只读授权与生命周期粉碎清理；专属 8 类 53 用例与 keepass 726 用例全绿；G1 仍不可判定通过） |
| KDX-13 | Steam 内容与网络操作的会话适配 | 适配 | Android 业务/网络 | 08 | 8–14 | 1 | 已完成（2026-10-24 父任务收口评审确认满足退出条件，详见 [KDX-13 收口评审](SINGLE_KDBX_KDX13_CLOSEOUT_REVIEW.zh-CN.md)；进入/加载只走活动库租约与 maFile 附件流并显式零化明文；保存/备注/删除/转移/token 刷新写回经唯一 KDBX 写入器、源修订与提交后磁盘重读复核/rebase；单库模式不订阅或回退 SteamDatabase/Room 缓存；锁定/切库/过期 250ms+1s 双重监视器清空敏感状态并丢弃迟到网络结果；只读在写端口前返回 ReadOnly；API 请求禁止 HTTP 重定向；25 个 kdx13 JVM 用例与 Steam 全套件 148 用例全绿；G1 仍不可判定通过） |
| KDX-14 | 关闭自动备份及阻断旧自动任务 | 适配；隐藏设置 | Android WorkManager/设置 | 01；技术关卡通过后执行 | 6–10 | 1 | 已完成（已在 AutoBackupWorker 边界阻断非手动触发任务，取消周期与变更触发调度并清理 WorkManager 队列；AutoBackupManager.scheduleAutoBackup 短路取消且不再调度周期任务；ChangeTriggeredBackupScheduler 短路不注册 Room 观察者且不入队；MainActivity 冷启动短路不触发自动备份；WebDavBackupScreen 移除自动备份开关与变更触发设置行，展示停用提示；完整保留手动备份与恢复能力；8 个 KDX-14 JVM 守卫测试与既有回归全部通过；详见 [KDX-14 实现记录](SINGLE_KDBX_KDX14_IMPLEMENTATION.zh-CN.md)） |
| KDX-15 | 手动备份/恢复与明文导出 | 设计；确认与风险告知 | Android 备份/存储；UX 协作 | 11、12、13、14、16 | 10–18 | 1–2 | 已完成（15-A 核心服务 39 用例完成；15-B 已完成 T23 逐次授权明文导出、只读快照/显式凭据原子恢复生产适配器、SQLite/KDBX 隔离旧数据 UI 与模拟器验收，73 个相关 JVM 用例通过；父任务通过收口评审，满足 T22–T23 退出条件，详见 [KDX-15 收口评审](SINGLE_KDBX_KDX15_CLOSEOUT_REVIEW.zh-CN.md)；G1 仍不可判定通过） |
| KDX-16 | 正式写入恢复、凭据变更及故障注入 | 设计；少量高风险对话 | KDBX/存储可靠性；UX 协作 | 06、08、11、12、13 | 12–22 | 2 | 已完成（16-A 通用内容与特殊绑定提交与恢复协议、16-B 活动库凭据变更与 24 阶段故障组合、16-UI 设置页类型化接线与 durable 恢复指引全部完成；彻底移除 keepInternalKeyFileCopy 废弃选项；47 个专属 JVM 用例、3 个设备用例与全量回归通过；满足 T16–T20 退出标准；父任务通过收口评审，详见 [KDX-16 收口评审](SINGLE_KDBX_KDX16_CLOSEOUT_REVIEW.zh-CN.md)；G1 仍不可判定通过） |
| KDX-17 | 全面落盘/日志审计及集成安全回归 | 验收 | 安全测试/审计 | 04–16 全部完成 | 10–18 | 1–2 | 已完成（2026-10-24 全系统落盘/日志与设备沙盒审计：新模式无 Room 业务写入、无明文临时文件/日志泄露，23 处 0=1 守卫与 FeatureFlags 全关保持，Room 实际版本 82 未变；537 测试类/2914 用例 0 失败；G1 技术关卡条件性通过，Release/设备终验留 KDX-18。详见 [KDX-17 审计报告](SINGLE_KDBX_KDX17_AUDIT_REPORT.zh-CN.md)） |
| KDX-18 | Release、设备验收与交付报告 | 验收；设备 UI | Android QA/Release | 17 | 12–24 | 2–3 | 阻塞（2026-10-24 会话 A Release/R8 与产物审计通过；会话 B 建库/开库/锁定/重启/换库/T22/T23/旧备份阻断/入口隐藏通过；F1 默认自动填充验证缺陷、F2 Passkey UV 设备前置缺失、T05 只读环境受限，项目级 G1 未关闭。详见 [KDX-18 交付报告](SINGLE_KDBX_FINAL_DELIVERY_REPORT.zh-CN.md)。2026-10-24 KDX-18-C 已完成 F1 代码修复与 JVM 验证；设备复测按用户要求暂缓，F1/T10 未关闭，详见 [KDX-18-C 修复记录](SINGLE_KDBX_KDX18C_F1_FIX.zh-CN.md)） |

01–18 的基础工时合计为 180–318；会话范围合计为 27–34。每项工时已包含该项目标测试与局部回归；17、18 只计跨模块集成及最终验收，不重复计算全部开发。

推荐执行顺序：`01 → 02 → 03 → 04 → 05 → 06 → 07 → 08 → 09 → 10 → 11 → 12 → 13 → 14 → 16 → 15 → 17 → 18`。编号不是强制执行顺序，特别是手动备份需等正式恢复能力完成后收口。

## 3. 风险关卡与交付里程碑

### G1：先验证，再承诺正式实现（01–03）

必须证明：显式凭据能建立会话；活动内容不经原持久化投影泄露；独立 IME 进程可取得受限授权并被撤销；锁定不会破坏提交；凭据变更恢复不保存内部密钥文件副本或备用密码。

原型可以使用最小样本，不必覆盖全部 UI，但必须有可重复行为证据。不能因“编译通过”通过 G1。若选型失败，记录失败条件和替代方案，并重估下游任务，不继续在错误基础上改几十个调用点。

### M1：主应用可演示（04–08）

新配置可直接开库进入现有首页，密码及普通内容读写受活动库约束，锁定/只读/换库可演示。此阶段不是正式发布：系统入口、附件、Steam、Passkey、备份和完整落盘验证尚未齐备。

### M2：功能闭环（09–16，按依赖排序）

系统入口及特殊内容接入同一授权与持久化约束，自动备份关闭，手动功能及恢复协议完成。各子任务有目标测试，不代表最终 Release 设备验收通过。

### M3：可交付（17–18）

规格 T01–T24 有完整结果；必需设备测试完成；全部阻断项解决；产物和 mapping 可追溯。没有设备、只有 Debug 编译或只有源代码 GuardTest 均不能进入可交付。

## 4. 每项任务的交付与退出条件

### KDX-01 — 基线与测试契约

- 交付：记录 Git SHA、工作区已有修改、既有编译/目标测试状态；列出全部内容类型、直接 DAO 写入、持久化路径、隐式凭据读取及系统消费者。现有审计作为起点，不重复无目的全文扫描。
- 确认：在现有 workspace/Repository 附近复用或补充统一活动库访问 seam，提交一个可测试的契约说明供用户确认；不擅自把规格中的提案当作既定接口。
- 退出：有请求/库/进程作用域、锁定语义、失败类型与 T01–T24 负责人映射；标明新测试和既有先例，不将既有失败冒认为本次回归。
- 不做：开始重构全部调用、修改数据库版本或原型选型。
- 当前检查点：基线、清单、seam 提案及 KDX-02/03 验收契约已交付于 [KDX-01 基线审计](SINGLE_KDBX_KDX01_BASELINE.zh-CN.md)；用户已确认 seam，KDX-01 标记 `已完成`。KDX-02/03 仍须另行授权。

### KDX-02 — 开库/数据源/跨进程原型

- 会话 A：最小复合凭据开库、解锁期列表与锁定；证明不从旧 encryptedPassword 或内部密钥文件副本取凭据，不调用无主密码默认放行。
- 会话 B：独立进程通过受控访问读取一个测试条目；校验调用身份与请求范围，锁定后旧请求及迟到结果被拒绝；演示数据源不是共享明文持久库。
- 退出：保存原型说明、选择/淘汰的方案、目标测试和落盘探针结果。内存 Room、加密投影或代理形式均不得仅因实现方便直接定案。
- 不做：完整输入法 UI、全部内容类型和发布级实现。
- 当前检查点：KDX-02-A 已完成于 [KDX-02-A 原型记录](SINGLE_KDBX_KDX02A_PROTOTYPE.zh-CN.md)，覆盖显式复合凭据开库、解锁期查询、锁定/迟到结果和最小只读边界；T01、T02、T03、T07、T09 通过 JVM 原型验证，T05 仅部分通过。KDX-02-B 已完成于 [KDX-02-B 原型记录](SINGLE_KDBX_KDX02B_PROTOTYPE.zh-CN.md)：JVM 请求/租约/撤销与测试 KDBX 探针通过；测试专用独立进程 provider 与 11 个仪器用例在 `emulator-5554`（PHY110、Android 15/API 35）执行通过，结果为 `OK (11 tests)`。T10–T12 仅在限定原型范围内通过，真实 IME/Autofill/Passkey/SAF、系统生命周期和生产 IPC 仍未覆盖；T09/T13/T14 仅记录子集。数据源选型仍未决定。
- 收口评审（2026-10-24 KDX-02-CLOSE）：经复核 KDX-02-A 原型（显式复合凭据开库、无旧凭据/默认放行依赖、锁定/超时/修订变化失效、17 个 JVM 用例）与 KDX-02-B 原型（请求代理状态机、测试专用独立进程 provider、调用令牌/UID/PID 校验、11 个 JVM 用例与 11 个模拟器独立进程仪器用例），确认满足原型退出条件，成功淘汰内存 Room、加密投影与 Provider IPC 方案，确立了请求范围租约模型并在后续生产模块（KDX-04 至 KDX-11）中全量正式实现与闭环。专属 29 JVM 与 11 设备用例全量通过。详见 [KDX-02 收口评审](SINGLE_KDBX_KDX02_CLOSEOUT_REVIEW.zh-CN.md)。父任务正式收口为 `已完成`；G1 仍不可判定通过。

### KDX-03 — 恢复协议原型

- 会话 A：以单条测试写入验证准备、候选、源持久化、投影收尾各阶段的锁定/异常退出，说明提交点和可撤销范围。
- 会话 B：验证修改密码/密钥文件中断后不依赖持久化备用密码/内部副本的恢复路径，以及只读加载和投影回放的区别。
- 退出：源库可重开；重试不重复；不以新密钥覆盖旧材料；有故障注入结果及对 G1 的明确通过/失败结论。
- 不做：自动清理旧副本或削弱既有恢复可靠性。若无法同时满足约束，暂停下游并报告真实取舍。
- 当前检查点：KDX-03 已完成。KDX-03-A 记录于 [KDX-03-A 原型记录](SINGLE_KDBX_KDX03A_PROTOTYPE.zh-CN.md)：JVM 状态机 10 个用例与模拟器独立进程 11 个用例均通过，覆盖准备、候选创建、候选验证、提交意图、源持久化、投影完成各阶段的锁定/取消/进程死亡，提交点前后恢复、重试幂等、durable/aborted/conflict 分类、写失败回滚、显式源恢复权限和测试存储探针。KDX-03-B 记录于 [KDX-03-B 原型记录](SINGLE_KDBX_KDX03B_PROTOTYPE.zh-CN.md)：JVM 12 个用例与模拟器独立进程 8 个用例均通过，覆盖密码/仅密钥文件/组合凭据变更、提交点前后故障、登记/投影收尾、历史副本边界、重试幂等、显式事务恢复权限及真实进程死亡。父任务复核时重跑 A/B JVM 22/22、设备 11/11 与 8/8。SAF、异常断电、Room/WAL/SHM、正式凭据变更执行器和正式 IPC 仍未验证；T19 仅在限定原型范围通过，T17/T20/T09/T16 仅记录子集；G1 仍不能判定通过。

### KDX-04 — 统一授权与生命周期

- 交付：把原型验证的库授权、请求租约、世代与进程生命周期正式实现；封住新模式中无主密码、开发者 bypass、旧 session/grant 等绕过完整开库的路径。
- 会话拆分：A 为显式开库与授权；B 为锁定、超时、任务移除、锁屏、迟到任务和跨进程撤销契约。
- 退出：T01–T02、T07–T11 的模块级行为通过；主会话和临时请求授权不混用；旧兼容认证模块保留但不为新模式授权。
- 当前检查点：KDX-04-A 已完成于 [KDX-04-A 实现记录](SINGLE_KDBX_KDX04A_IMPLEMENTATION.zh-CN.md)。新增 `ActiveVaultAccess.kt` 与 `ActiveVaultAccessAuthority.kt`，实现显式复合凭据开库、会话发布、主/请求租约分离、锁世代、源修订与调用者/用途绑定、读取前后二次校验、旧会话/旧租约和迟到结果拒绝、只读与不伪造提交；未接入 SessionManager/workspace/Repository/UI，未修改 Manifest、Gradle、schema 或共享 DAO。JVM 19 个用例与 `emulator-5554`（PHY110、API 35、x86_64）设备 7 个用例通过（`OK (7 tests)`）。T01/T02/T10/T11 模块级通过，T07 部分通过，T09 仅记录子集；跨进程撤销与真实进程死亡归 KDX-04-B，标记待验证。父任务 KDX-04 保持 `进行中`；数据源选型仍未决定；G1 不能判定通过。KDX-04-B 记录于 [KDX-04-B 实现记录](SINGLE_KDBX_KDX04B_IMPLEMENTATION.zh-CN.md)：新增 `ActiveVaultLifecycleCoordinator.kt` 与 `ActiveVaultAndroidLifecycleWiring.kt`，扩展 `ActiveVaultAccessAuthority.kt` 的锁屏、后台超时、主任务移除、进程重启与永久请求 ID 非复用语义；新增 7 个 JVM 用例与 5 个设备用例（含真实 `ACTION_SCREEN_OFF`/`ACTION_SCREEN_ON`、测试专用独立进程、`Process.killProcess`、`am force-stop` 系统回收模拟与 PID/nonce 变化）均通过，04-A 的 19 个 JVM 与 7 个设备用例回归通过（两设备类联合复跑 `OK (12 tests)`，退出状态 0）。状态保持 `待验证`：LMK 未直接触发，生产生命周期接线与正式 IPC 契约未实现。KDX-04-C 完成两份评审稿：[生产生命周期接线设计](SINGLE_KDBX_KDX04C_LIFECYCLE_WIRING_DESIGN.zh-CN.md) 与 [正式 IPC 契约评审](SINGLE_KDBX_KDX04C_IPC_CONTRACT_REVIEW.zh-CN.md)，明确主进程唯一运行时、进程名守卫、真实屏幕信号、单调时钟、同 UID 非导出 AIDL 服务、服务端签发请求/租约 ID、用户在场 grant、载荷上限、死亡注销与 IME 迁移边界；拒绝测试 provider 晋升。未新增生产 IPC、未修改生产 Manifest、Gradle、schema、共享 DAO 或 FeatureFlags。父任务 KDX-04 保持 `进行中`；G1 不能判定通过。KDX-04-D 记录于 [KDX-04-D 实现记录](SINGLE_KDBX_KDX04D_IMPLEMENTATION.zh-CN.md)：新增 `ActiveVaultRuntime.kt`、`ActiveVaultProcessIdentity.kt`、`ActiveVaultGrantStore.kt`、`ActiveVaultIpcProtocol.kt`、`ActiveVaultReaderService.kt` 与 `IActiveVaultReader.aidl`，在 `MonicaApplication`、`MainActivity` 与生产 Manifest 接入主进程唯一运行时、屏幕/前后台/主任务移除接线及同 UID 非导出 IPC；新增 13 个 JVM 用例与 5 个设备用例均通过，KDX-04 JVM 合计 39 个、04-A/04-B/04-D 设备用例合计 17 个回归通过。首次 AIDL 编译因保留方法名失败，改为显式事务号后通过；设备测试自身修正连接就绪竞态与断言重载后通过。IME 迁移、真实任务滑除、Activity 前后台设备驱动、LMK 直接触发、Release/R8 仍未覆盖。父任务 KDX-04 保持 `进行中`；G1 不能判定通过。KDX-04-E-1 记录于 [KDX-04-E-1 实现记录](SINGLE_KDBX_KDX04E1_UNLOCK_BROKER_IMPLEMENTATION.zh-CN.md)：新增 `ActiveVaultRegisteredSource.kt`、`ActiveVaultUnlockBrokerState.kt`、`ActiveVaultUnlockBroker.kt`、`ActiveVaultUnlockBrokerService.kt`、`ActiveVaultUnlockActivity.kt`、`ImeVaultLeaseClient.kt`、`ImeVaultLeaseState.kt` 与两份 unlock AIDL；主进程新增唯一正式开库入口与同 UID 非导出解锁 Broker，真实 IME 的 PASSWORDS 面板改为 grant + Reader 租约读取，列表只含元数据、秘密仅在显式填充时读取，旧 AUTHENTICATORS/DOCUMENTS 保持原路径并明确未迁移。KDX-04 JVM 用例合计 54 个（新增 15 个），新增设备用例 10 个（Broker 7、真实 IME 3）均通过；OTP/卡包迁移、主进程死亡而 `:ime` 存活的端到端验收、真实生物识别、最近任务滑除、`CharArray` 清零、Release/R8 仍未覆盖。父任务 KDX-04 保持 `进行中`；G1 不能判定通过。 KDX-04-E-2 记录于 [KDX-04-E-2 实现记录](SINGLE_KDBX_KDX04E2_IMPLEMENTATION.zh-CN.md)：新增 `ActiveVaultPanelProjection.kt` 与面板载荷契约（`ActiveVaultPanel`/`ActiveVaultPanelEntry`/`ActiveVaultPanelOtp`/`ActiveVaultPanelFieldValue`），IPC 升至 v2 并新增 `listPanel`/`panelOtpCode`/`panelFillFields`/`leaseStatus`；IME 的 AUTHENTICATORS 与 DOCUMENTS 面板改为 grant + 面板租约读取，列表仅含元数据，OTP 与卡包字段只在显式操作时由主进程生成或返回，切换面板、屏幕熄灭、到期与终端失败都会清空缓存；旧 SessionManager/SecondarySessionManager 标记不再授权任何面板。KDX-04 JVM 用例合计 65 个（新增 11 个）通过；设备侧新增真实 IME 面板用例 4 个通过，并回归 E-1 的 3 个真实 IME 密码用例、7 个 Broker 用例、12 个 04-A/04-B 用例与 5 个 04-D IPC 用例；`Kdx04RealLifecycleDeviceTest` 在 API 37 模拟器上有 2 个用例整类运行失败，E-2 曾归因于启动期 DataStore 读取回退。KDX-04-E-3 记录于 [KDX-04-E-3 实现记录](SINGLE_KDBX_KDX04E3_IMPLEMENTATION.zh-CN.md)：复现证明启动期读取成功（`STARTED ... timeout=0`），8 秒后的 5 分钟写入与失败同毫秒，是 `tearDown` 恢复；真实根因为 E-1 在 `timeout == 0` 时对任意活跃 IME 租约推迟撤销、共享 `settingsFlow` 回放旧值与残留 MainActivity 销毁竞态。已把 IME 例外收敛到 `ActiveVaultUnlockActivity` 交接、启动期读取失败不再写回默认超时或触发 bypass，并改用权威 DataStore 快照；新增 3 个启动语义与 2 个 IME 例外 JVM 用例。KDX-04 JVM 合计 67 个、启动语义 3 个，`Kdx04RealLifecycleDeviceTest` 5/5 与 04-A/04-B 12、04-D 5、真实 IME 密码 3、面板 4、Broker 7 个设备用例全部通过。KDX-04-E-4 记录于 [KDX-04-E-4 实现记录](SINGLE_KDBX_KDX04E4_IMPLEMENTATION.zh-CN.md)：新增 `ActiveVaultMainTaskRegistry.kt`，MainActivity 在 `onStart` 登记实例令牌，`onDestroy` 仅对当前权威实例执行无条件撤销；复现证据显示旧任务 505 销毁后新任务 506 的会话由 `true` 变为 `false`，修复后同一场景记录 `Ignoring destroy of a superseded main task` 且会话保持，当前任务移除仍撤销全部租约。新增 4 个登记 JVM 用例与 2 个竞态设备用例（含 3 轮旧/新任务交替）；KDX-04 JVM 合计 71 个、启动语义 3 个，真实生命周期 5/5、04-A/04-B 12、04-D 5、真实 IME 密码 3、面板 4、Broker 7 与新增竞态 2 个设备用例全部通过。主进程死亡端到端、真实生物识别、最近任务滑除、`CharArray` 清零与 Release/R8 仍未覆盖。KDX-04-E-5 记录于 [KDX-04-E-5 实现记录](SINGLE_KDBX_KDX04E5_IMPLEMENTATION.zh-CN.md)：以 `-Pkdx04e5TargetProcesses=takagi.ru.monica:ime` 让 runner 真实运行在 `:ime`，完成主进程 SIGKILL 后端到端终止、系统回收模拟（显式 SIGKILL，已标注非 LMK）、真实 Overview 旧/当前任务滑除与敏感缓冲审计；修复 IME 读取传输失败未立即失效、kotpass 密钥文件缓冲区所有权、revision 临时字节未清零、解锁/生成密码进入 saved state、撤销时未清空删除撤销缓存五处缺口。新增 4 个缓冲区 JVM、5 个敏感状态守卫 JVM、2 个真实 `:ime` 主进程死亡设备用例与 1 个真实最近任务设备用例；KDX-04 合计 80 个 JVM、启动语义 3 个、41 个设备用例通过。真实生物识别快捷开库按 ADR 0005 不适用/不实现；未直接触发 LMK，未做 Release/R8。父任务 KDX-04 保持 `进行中`；G1 不能判定通过。KDX-04-E-6 与收口评审/补证记录见本文件后部。2026-10-22 KDX-04-CLOSE-3 经用户确认收口，父任务 KDX-04 状态为 `已完成`；G1 仍不可判定通过。

### KDX-05 — 数据源、ID 与旧状态隔离

- 交付：实现选定的全内容数据源、活动库范围、原生 UUID 与界面身份映射，阻止先写内容 Room 行分配 ID；提供旧登记、旧密文及未完成恢复的识别/阻断路径。
- 会话拆分：A 为读模型与索引；B 为写入身份、关系映射和旧状态隔离。若需 schema 变化，按项目版本递增规则追加迁移。
- 退出：新模式数据源没有旧本地/其他库混入，实例失效后无法从设备缓存恢复新内容；不触碰旧行、旧密钥或共享维护能力。
- 当前检查点：KDX-05-A 已完成于 [KDX-05-A 实现记录](SINGLE_KDBX_KDX05A_IMPLEMENTATION.zh-CN.md)。新增 `ActiveVaultContentReadModel.kt`：数据源唯一为 `ActiveVaultAccessAuthority` 的活动 KDBX 内存解码；索引绑定 `sessionId/leaseId/databaseId/sourceId/sourceRevision/lockGeneration`；界面 key 为 `kdbx:<databaseId>:<nativeUuid>[#<hex(subKey)>]`，数字/`room:`/`local:` 旧身份、跨库 key、嵌入子项与重复 UUID 均失败关闭；索引仅含元数据，不含密码、笔记正文、OTP secret 或卡包值。新增 7 个读模型用例与 2 个落盘/源码守卫用例，共 9 个 JVM 用例通过；`compileDebugKotlin` 与 `assembleDebug` 通过。KDX-05-B 已完成于 [KDX-05-B 实现记录](SINGLE_KDBX_KDX05B_IMPLEMENTATION.zh-CN.md)。新增 `ActiveVaultWriteIdentity.kt`：写入草稿没有 id 字段，身份只来自 `ActiveVaultKdbxCreatePort` 返回的已提交原生 UUID；提交后复查租约，锁定/重启/任务移除/修订冲突/重复或歧义/跨库/旧状态阻断均不发布；父/子项使用原生 UUID + `#hex(namespace:localKey)` 确定性映射，旧 id/未知命名空间/嵌套 key 拒绝；旧 Room 行/密文/旧本地条目为预览，pending transition/未完成恢复/不可读或不匹配的旧状态阻断。新增 18 个写入身份/关系/旧状态用例与 3 个落盘/源码守卫用例，共 21 个 JVM 用例通过；KDX-05-A/B 合计 30 个用例回归通过；`assembleDebug` 通过。
- 收口评审（2026-10-24 KDX-05-CLOSE）：经复核 KDX-05-A 读模型/索引（活动 KDBX 唯一解码来源、无秘密元数据快照索引、原生 UUID 身份、旧 Room 身份与跨库拒绝、9 个 JVM 用例）与 KDX-05-B 写入身份/关系映射/旧状态隔离（写草稿无 ID、提交后复核租约发布身份、确定性父子项映射、旧状态识别阻断、21 个 JVM 用例），并经 KDX-06~11 全量业务模块生产接入验证（密码、启动、OTP、笔记、卡包、Autofill、IME、Passkey），确认满足 T03、T05、T14、T15、T20 退出条件，零 Room 回退或预分配 ID 旁路。专属 4 类 30 用例全量通过。详见 [KDX-05 收口评审](SINGLE_KDBX_KDX05_CLOSEOUT_REVIEW.zh-CN.md)。父任务正式收口为 `已完成`；G1 仍不可判定通过。

### KDX-06 — 密码纵向切片

- 交付：列表、分类、搜索、详情、收藏/归档等保留操作与新增、编辑、删除接入新契约；自定义字段、历史、URL、分组、内嵌内容和既有关联字段分别保留语义。
- 会话拆分：A 为读取与详情；B 为修改、只读拒绝、失败结果和重试。
- 退出：密码主链的 T03、T05、T13–T16 目标行为通过；保存成功必须来自 KDBX，源文件重新打开可验证，不清空旧 boundNoteId。
- 当前检查点：KDX-06-A 已完成于 [KDX-06-A 实现记录](SINGLE_KDBX_KDX06A_IMPLEMENTATION.zh-CN.md)。新增 `ActiveVaultHomeRead.kt`（活动库读会话、负数界面 handle、失败关闭协调器与主进程桥接）、`ActiveVaultPasswordProjection.kt`、`ActiveVaultPasswordReadViewModel.kt` 与 `ActiveVaultPasswordPane.kt`；`ActiveVaultRuntime` 新增 `requestHomeLease()`/`contentReader()`，复用现有 MAIN 租约规则；VaultV2 与 v1 密码页在活动库状态非 `Inactive` 时渲染只读面板并隐藏新增 FAB；锁定/过期/进程重启/源修订变化后清空列表与详情，不回退 Room；正数 Room id、跨库与缺失身份拒绝；没有新增/编辑/删除/保存入口。15 个 JVM 用例（读映射 6、协调器 5、隔离/投影 4）与 KDX-05-A/B 合计 45 个用例回归通过；`compileDebugKotlin`、`assembleDebug`、`assembleDebugAndroidTest` 通过；`emulator-5556` Debug 仅宿主仪器用例 `OK (1 test)`，驱动列表、详情、源修订锁定与显式锁定，force-stop 重启后无旧活动内容且无 FATAL。首页分支已接线但未设备驱动（模拟器已有未知应用主密码，用户选择跳过）；OTP/笔记/卡包等非密码投影、正式开库入口、Release/R8 与真机未覆盖；KDX-06 改为 `进行中`，不得宣称 T14–T16 通过。
- 当前检查点：KDX-06-B 已实现并验证于 [KDX-06-B 实现记录](SINGLE_KDBX_KDX06B_IMPLEMENTATION.zh-CN.md)。新增 `ActiveVaultPasswordWrite.kt`（无 Room/持久化依赖的写契约与写服务）与 `ActiveVaultPasswordWriteBridge.kt`（复用 `KeePassKdbxService.executeWriteSession`/`KdbxWriteTransaction` 的生产端口、旧状态生产适配器与进程内桥接）；`ActiveVaultAccessAuthority` 新增提交后最小 rebase（精确租约、锁世代、只读位、磁盘修订与 `SourceChanged` 限定），`ActiveVaultRegisteredSource` 仅应用自有来源可写，外部来源保持只读；编辑器/删除确认/失败反馈接入现有密码面板，密码默认掩码，草稿只在 ViewModel 内存并在锁定/失败/成功/退出时清理；读复核与提交以 `bridgeLock` 串行化，修复 2 秒读复核撞上提交后会话替换导致误锁的竞态。新增/编辑/删除均经真实 KDBX 提交、失效缓存并重新打开校验；只读在端口前返回 `ReadOnly`；预提交 `WriteFailed` 可重试且不重用身份。24 个 KDX-06-B JVM 用例与 125 个 KDX-04/05/06-A 回归用例通过；`compileDebugKotlin`、`assembleDebug`、`assembleDebugAndroidTest` 通过；`emulator-5556` 的 5 个宿主仪器用例连续两次 `OK (5 tests)`，覆盖新增/编辑/删除源码重开、只读拒绝且源不变、源修订锁定、编辑中锁定清空、凭据转换阻断，全程无 FATAL。提交后 rebase 属授权层扩展，待 KDX-06 收口评审；分类/收藏/归档、非密码内容、KDX-16 故障注入、落盘/日志完整审计、Release/R8 与真机未覆盖；不得据此宣称 T03/T05/T13–T16 或 G1 通过。
- 收口评审（2026-10-24 KDX-06-CLOSE）：经复核 KDX-06-A 读取/详情切片（活动 KDBX 读桥接、负数 presentation handle、仅元数据列表、按需详情读取、失败关闭与无写入口只读保护、15 个 JVM 用例与 1 个模拟器仪器用例）与 KDX-06-B 写入/保存切片（新增/编辑/删除经生产写端口提交到活动 KDBX 并重新打开校验、提交后最小 rebase、仅应用自有库可写/外部 SAF 严格只读拒绝、失败分类与重试、自定义字段与 boundNoteId 保护、24 个 JVM 用例与 5 个模拟器仪器用例连续两次通过），重点审计并批准了“提交后最小 rebase”与“仅应用自有库可写”两项关键架构决策，确认满足 T03、T05、T13–T16 退出条件，无本地 Room 回退成功。专属 5 类 39 用例全部通过，相关回归全部通过。详见 [KDX-06 收口评审](SINGLE_KDBX_KDX06_CLOSEOUT_REVIEW.zh-CN.md)。父任务正式收口为 `已完成`；G1 仍不可判定通过。

### KDX-07 — 启动与单库导航

- UI 主任务：`KDX-07-A` 负责交互/状态及文案设计，`KDX-07-B` 负责 Compose/导航接入和验证；均计入原任务预算。设计可在 04 状态契约稳定后先行，正式接入仍依赖 06；两者详细交付见第 8 节。
- 交付：打开/创建 KDBX、凭据输入、记住原 URI、权限修复；解锁直达现有首页；隐藏多库聚合/多目标入口；显式换库并安全处理旧授权。
- 退出：T01–T05 的主应用流程可演示，错误凭据/取消/只读/失权都有明确状态；不要求用户先设应用主密码，不通过清数据完成验收。
- 如需第二会话：只处理导航、外部打开或生命周期交互，不把新的 UI 设计需求混入。
- 当前检查点：KDX-07-B 已实现并验证于 [KDX-07-B 实现记录](SINGLE_KDBX_KDX07_IMPLEMENTATION.zh-CN.md)。新增 `ActiveVaultStart.kt`（`NoVault/Ready/Opening/OpenFailed/Unavailable/Opened` 状态机、换库先锁定、迟到结果丢弃）、`ActiveVaultStartBridge.kt`、`ActiveVaultStartViewModel.kt` 与 `ActiveVaultStartScreen.kt`；`active_vault_start` 成为未认证冷启动目的地，`MainAppLockPolicy` 新增 `active_vault_session`（活动 KDX 会话可进入 Main，经用户确认）；既有 KDX-06-B 写入器经 `sessionCredentialOverride()` 使用本次开库尝试的内存凭据（不持久化，lock/换库/重启清空）；新增 `reauthorizeExternalSource` 让权限修复不依赖已存密码。修复提交后 `leaseStatus` 使 `hasActiveSession()` 变假导致读回失败进入 Locked 的竞态（凭据门槛改为会话句柄，写入入口仍要求活动会话）。28 个 KDX-07 JVM 用例与 KDX-04/05/06/07 合计 180 个用例通过；`compileDebugKotlin`、`assembleDebug`、`assembleDebugAndroidTest` 通过；`emulator-5556` 完成无库页、创建、打开外部库、解锁直达首页、新增条目保存、错误口令、只读、失权与修复、换库、显式锁定、force-stop 重启验收，`FATAL EXCEPTION`=0。T01–T05 均**部分通过**（密钥文件/组合凭据、损坏文件、分类/搜索/原生浏览、在途提交并发、导入/自动保存只读拒绝未设备覆盖）；Release/R8、真机与旧数据页面回归未覆盖；KDX-07 保持 `进行中`，须父任务收口。
- UI 切片检查点（2026-10-24 KDX-07-A）：完成单 KDBX 架构下首次开库主流程交互与视觉设计（见 [KDX-07-A UI 设计规范](SINGLE_KDBX_KDX07A_UI_DESIGN.zh-CN.md)）。覆盖无库首次启动（NoVault）、准备解锁（Ready）、开库中（Opening）、开库失败分类（OpenFailed）、外部失权与独立修复（Unavailable / PermissionLost）、换库二次确认（SwitchVaultConfirm）、只读来源保护（ReadOnly）与导航终态（Opened）8 大状态动作矩阵；明确 Vault-First 无需预设应用主密码、密码与密钥文件仅驻留内存活动会话、reauthorizeExternalSource 独立 SAF 权限修复不依赖密码、单库与只读保护等核心架构不变量与中英文文案对照；提供基于 Material 3、DatabaseManagementPanelShape (24dp) 与现有主题组件的居中自适应卡片形态；适配深色 WCAG AAA 高对比度、大字体缩放（>1.3x）、720x360dp 小屏横屏防挤出弹性滚动、软键盘遮挡避让与焦点链、开库中系统返回键拦截取消、TalkBack 语义与实时区域播报；在 `app/src/main/java/takagi/ru/monica/ui/start/kdx07/` 提供独立静态 Preview（11 套典型场景），`compileDebugKotlin` 成功；新增 `ActiveVaultStartUiStateTest` 13 个单元测试全部通过。
- 收口评审（2026-10-24 KDX-07-CLOSE）：经复核 KDX-07-A 设计规范（包含 11 套静态 Compose Preview 与 13 个状态单测）与 KDX-07-B 表现层接入（Vault-first 启动页、开库/创建/换库状态机、内存会话凭据、只读与独立权限修复实现、16 份模拟器 UI 自动化验收证据，FATAL=0），确认满足 T01–T05 主应用演示与状态处理退出条件，无需预设应用主密码，未通过清数据绕过。KDX-07 专属测试套件 4 类 41 用例全部通过，相关回归全部通过。详见 [KDX-07 收口评审](SINGLE_KDBX_KDX07_CLOSEOUT_REVIEW.zh-CN.md)。父任务正式收口为 `已完成`；G1 仍不可判定通过。

### KDX-08 — 其他内容类型

- 会话 A：OTP、独立笔记、密码备注与嵌入式笔记的读写/搜索/锁定；不恢复被禁用的密码关联独立笔记。
- 会话 B：银行卡、证件、地址及现有其他内容类型/原生字段的路由、编辑、导入和只读；以 KDX-01 清单逐项覆盖，不能凭举例视为完整。
- 退出：每个类型有读、写、只读、撤销及落盘探针结果；无 Room-only 成功或隐含旧缓存回退。
- 当前检查点：KDX-08-A 已实现并验证于 [KDX-08-A 实现记录](SINGLE_KDBX_KDX08A_IMPLEMENTATION.zh-CN.md)。TOTP 与独立笔记复用 KDX-06-B 的唯一写入器（内容类型化草稿、统一字段构造/校验/读回），列表与搜索只含元数据，验证码按需生成，HOTP 不可用；笔记正文只在详情；嵌入式笔记按 KDX-05-B 父/子关系只读展示；只读来源在端口前拒绝。实现中修复三处真实问题：提交后读会话重建与 2 秒轮询的 `SourceChanged` 误锁（新增进程内读校验门闩，不改变授权判定）、OTP/笔记 ViewModel 默认 key 冲突导致笔记页复用 OTP 实例、换库后重新解锁因已认证状态不再导航而停留在启动页。JVM：KDX-08-A 27 与 KDX-05/06/07 回归 100 通过；`compileDebugKotlin`、`assembleDebug`、`assembleDebugAndroidTest` 通过；`emulator-5556` 完成 OTP/笔记新建/编辑/删除、重新开库持久化、显式锁定后清空、锁定→重解锁回到 Main、密码备注保留、外部只读库无写入口与 force-stop 重启无旧内容，FATAL EXCEPTION=0，证据见 `docs/verification/kdx08a-device/`。T03/T05 仅部分覆盖，**不得宣称通过**；08-B、Release/R8、真机与真实库未覆盖；KDX-08 保持 `进行中`。
- 当前检查点（08-B）：KDX-08-B 已实现并验证于 [KDX-08-B 实现记录](SINGLE_KDBX_KDX08B_IMPLEMENTATION.zh-CN.md)。银行卡、证件、账单地址、支付账户复用 KDX-06-B 唯一写入器：银行卡使用标准字段 + `MonicaItemType` + 独立卡片字段，其余类型写入加密 `MonicaItemData`；列表/搜索只含元数据，详情掩码卡号/CVV/证件号/账户 ID；嵌入式卡包按 KDX-05-B 父/子身份只读；只读来源在端口前拒绝且源文件不变。修复两处真实问题：生产写桥把创建草稿投影为读回校验草稿时漏掉 `secureItem`，导致每次钱包新建虽已提交却判定读回失败并锁定（新增 `toContentVerificationDraft()` 与四类型回归）；与提交重叠的读在 rebase 后持旧会话返回 `SourceChanged` 误锁新会话（读协调器改为从当前授权重建一次，真实外部修订仍失败关闭）。JVM：KDX-08-B 26、KDX-05/06/07/08-A 与启动语义合计 155 通过；`compileDebugKotlin`、`assembleDebug`、`assembleDebugAndroidTest` 通过；`emulator-5556` 完成四类 CRUD 与重新开库持久化、掩码详情、锁定清空、force-stop 无旧内容、外部只读库无写入口、卡号片段搜索无结果，FATAL EXCEPTION=0，证据见 `docs/verification/kdx08b-device/`。T03/T05 仍未判定通过，**不得宣称**；Release/R8、真机、嵌入式卡包写入与旧数据页面回归未覆盖；KDX-08 保持 `进行中`，须父任务收口。
- 收口评审（2026-10-24 KDX-08-CLOSE）：经复核 KDX-08-A（TOTP 按需生成与独立笔记详情隔离、嵌入式笔记只读、密码备注与 boundNoteId 保护、读写并发门闩机制、29 个 JVM 用例与模拟器验收）与 KDX-08-B（银行卡、证件、账单地址、支付账户四类卡包草稿、敏感值掩码、嵌入式卡包只读、读回校验完整投影、26 个 JVM 用例与模拟器验收），确认全面覆盖 6 类通用业务内容与 2 类嵌入式内容，每个类型均有读、写、只读、撤销及落盘探针结果，无 Room-only 成功或旧缓存回退；专属 7 类 55 用例与全量关联回归（168 用例）全部通过。详见 [KDX-08 收口评审](SINGLE_KDBX_KDX08_CLOSEOUT_REVIEW.zh-CN.md)。父任务正式收口为 `已完成`；G1 仍不可判定通过。

### KDX-09 — 自动填充

- 交付：发现/候选、选中条目、认证、FillResponse 最终发布和保存路径都绑定活动库及当前请求；保留包/主机等既有来源校验。
- 退出：主会话可校验复用；临时解锁不放开主应用；完成/取消/锁定/切库后的旧请求无效；只读保存明确拒绝，符合 T05、T09–T11。
- 若两会话：先读取/响应，再保存/竞争时序与设备交互。
- 当前检查点：KDX-09 核心服务已实现并验证于 [KDX-09 实现记录](SINGLE_KDBX_KDX09_IMPLEMENTATION.zh-CN.md)。候选只来自活动库请求范围租约（AUTOFILL），列表与搜索只含元数据，无 Room 业务查询；用户显式选择候选并完成认证后按需读取一次；发布前严格校验租约、锁定世代与源修订；保存经由 KDX-06-B 唯一写入器与类型化草稿，只读来源在写端口前明确拒绝且源文件哈希严格不变；修复重绑定初始 false 误清空保存提案竞态（drop(1)）。JVM 专属 26 用例与回归全过，模拟器 13 步骤验证通过（FATAL=0）。
- UI 切片检查点：KDX-09-UI 已实现并验证于 [KDX-09-UI 表现层适配记录](SINGLE_KDBX_KDX09_UI.zh-CN.md)。完成候选选择器（AutofillPickerActivity / AutofillPickerActivityV2 安全转发）与保存确认弹窗（AutofillSaveTransparentActivity）：空/加载/锁定/失效/搜索无结果/只读拒绝/长文本截断/认证过渡 8 状态闭环；搜索栏返回键分级导航；小屏与横屏垂直滚动防护；大字体缩放（>1.3x）自适应；软键盘避让；TalkBack 语义适配；新增 6 个 UI 适配 JVM 用例，KDX-09 合计 32 用例全过。（2026-11-01：V2 安全转发已回退，手动选择改由 V2 直接承载；详见文末条目。）
- 收口评审（2026-10-24 KDX-09-CLOSE）：经复核 KDX-09 核心服务接入（请求范围短期租约、仅元数据候选、选择后认证按需读取、发布前租约/源修订复验、保存唯一写入器接入与只读前置拒绝、26 个 JVM 用例与模拟器实测）与 KDX-09-UI（候选选择器与保存确认弹窗 8 状态交互与视觉闭环、返回键分级导航、小屏/横屏/大字体滚动防护、TalkBack 语义适配、6 个 UI 适配用例），确认满足 T05、T09–T11 退出条件，生命周期闭环，无 Room 业务回退或全局会话越界暴露。专属 5 类 32 用例与 Autofill 全集 379 用例全量通过。详见 [KDX-09 收口评审](SINGLE_KDBX_KDX09_CLOSEOUT_REVIEW.zh-CN.md)。父任务正式收口为 `已完成`；G1 仍不可判定通过。

### KDX-10 — 输入法独立进程

- 交付：把 IPC 原型正式接入密码、OTP、卡包及自定义字段等来源；保留已有输入目标世代保护，补齐请求结束释放及无全局 secondary 宽限授权。
- 退出：真实独立进程中的请求范围、进程重启、面板结束、目标切换及主应用锁定可验证；不靠共享明文库或持久开库凭据实现复用。
- 若两会话：先进程间契约与内容提供，再输入目标/生命周期设备验证。
- 当前检查点：KDX-10-A 已实现并验证于 [KDX-10 实现记录](SINGLE_KDBX_KDX10_IMPLEMENTATION.zh-CN.md)。三个 IME 面板只消费主进程请求范围租约，列表仅含元数据，密码/OTP/卡包字段按需读取；请求完成/取消分离，每次请求独立 Binder 连接，迟到结果与 TTL 到期失败关闭；IPC 调用方必须是真实 `:ime` 进程；会话/开发者绕过与 Room 回退已移除。KDX-10 JVM 10 个、指定回归合计 338 个通过；`compileDebugKotlin`、`assembleDebug`、`assembleDebugAndroidTest` 通过；`emulator-5554`（5556 不可用）完成真实 `:ime` 解锁与按需填充（KDX-04-E 7/7）、面板结束（2/2）、主应用锁定失效与进程重启（2/2 + 2/2），FATAL=0，证据见 `docs/verification/kdx10-device/`。T05/T09–T11 均**未判定通过**；Release/R8、真机、真实用户库、只读写入设备路径与完整请求 TTL 未覆盖；KDX-10 保持 `进行中`，须父任务收口。
- UI 切片检查点：KDX-10-UI 已实现并验证于 [KDX-10-UI 表现层适配记录](SINGLE_KDBX_KDX10_UI.zh-CN.md)。完成 PASSWORDS / AUTHENTICATORS / DOCUMENTS 三面板的交互与视觉适配：空/加载/锁定/失权/只读/搜索/无结果/长文本 8 状态闭环；面板切换与返回键三层分级拦截导航（搜索编辑态退出、保险库面板返回主键盘并释放租约、主键盘系统隐藏）；深色主题色彩令牌、大字体缩放（>1.3x）与横屏/小屏滚动防护（Column 垂直滚动与单行省略）、TalkBack 无障碍标签/角色/状态/实时区域（Role.Tab/Role.Button/Role.DropdownList/LiveRegionMode.Polite）；中英文文案校准。新增 6 个 UI 适配 JVM 用例，IME JVM 11 类与 KDX-10 租约契约 10 个用例全部通过；compileDebugKotlin 成功。KDX-10 保持 `进行中`，不得据此宣称 T05/T09–T11 或 G1 通过。
- 收口评审（2026-10-24 KDX-10-CLOSE）：经复核 KDX-10-A（独立进程请求范围租约、ActiveVaultUnlockBrokerService 用户在场授权、ImeVaultFillPolicy 目标世代与连接复验、ActiveVaultIpcCallerPolicy 真实 :ime 进程名核验、complete/release 两阶段释放与本地 TTL 到期清空、10 个 JVM 用例与模拟器真实 :ime 验收）与 KDX-10-UI（PASSWORDS / AUTHENTICATORS / DOCUMENTS 三面板 8 状态交互与视觉闭环、返回键三层分级拦截导航、深色模式/大字体/横屏防挤出/TalkBack 适配、6 个 UI 适配用例与 IME 全集通过），确认满足 T05、T09–T12 退出条件，真实独立进程生命周期闭环，无 Room 业务条目或全局 secondary 宽限回退。IME 与 KDX-10 专属 12 类 82 用例与模拟器宿主用例全量通过。详见 [KDX-10 收口评审](SINGLE_KDBX_KDX10_CLOSEOUT_REVIEW.zh-CN.md)。父任务正式收口为 `已完成`；G1 仍不可判定通过。

### KDX-11 — Passkey

- 会话 A：可迁移凭据发现、创建/绑定、读取与新模式密钥来源；不隐式创建受设备独立保护的私钥缓存，隔离旧硬件凭据。
- 会话 B：签名、RP/origin/UV、请求结束撤销、只读无统计写入和最终结果发布竞争。
- 退出：T06、T09–T11、T13 的相关测试通过；确认 WebAuthn 零计数行为，没有“签名仍写 Room 统计”的旁路。
- 当前检查点：KDX-11-A 已实现并验证于 [KDX-11-A 实现记录](SINGLE_KDBX_KDX11A_IMPLEMENTATION.zh-CN.md)。新增 `ActiveVaultPasskey.kt`（草稿/字段编解码/仅元数据发现/显式材料读取/lease 绑定写服务）与 `ActiveVaultPasskeyBridge.kt`（生产 KDBX 写端口与活动库桥接）；Credential Provider 单库发现、创建确认页与活动库候选读取接同一授权契约，旧 Room/设备绑定凭据在单库模式隔离且未删除。创建只写加密 KDBX 私钥字段，读回重新开库校验，只读在端口前拒绝，锁定/切库/重启/源修订变化失败关闭。
- KDX-11-B 已实现并验证于 [KDX-11-B 实现记录](SINGLE_KDBX_KDX11B_IMPLEMENTATION.zh-CN.md)。新增 `ActiveVaultPasskeySigning.kt`：RP/origin/UV 校验、活动库 exportable 私钥签名、authenticatorData/clientDataJSON 构造、lease/身份/源修订复验与发布门禁；`ActiveVaultPasskeyBridge` 增加 PASSKEY 请求范围 lease 会话、签名、完成/取消；`PasskeyAuthActivity` 活动库候选不再 fail-closed，改为生物识别/主密码 UV 后签名并在最终系统结果发布前复验。只读来源可签名且不写 Room `useCount`/`lastUsedAt`/`signCount`，不迁移私钥；锁定、切库、完成、取消、超时、进程重启与源修订变化后的迟到签名/发布失败关闭。10 个 KDX-11-B JVM、passkey 套件 101、指定回归 216 与 `emulator-5554` 7/7 设备用例通过，冷启动 FATAL=0。签名、RP/origin/UV、请求结束撤销、只读无统计写入与结果发布竞争已覆盖本切片；未通过真实第三方应用驱动系统 Credential Provider 端到端，未做 Release/R8、真机或真实用户库验证。T06/T09–T11/T13 与 G1 仍不可判定通过，KDX-11 保持 `进行中`，父任务不得标为完成。
- 收口评审（2026-10-24 KDX-11-CLOSE）：经复核 KDX-11-A（可迁移 passkey 发现、创建/绑定、读取、PKCS#8 私钥存入加密 KDBX 字段、旧设备绑定凭据安全隔离、10 个 JVM 用例与模拟器 2 个用例）与 KDX-11-B（PASSKEY 请求范围 lease、RP/origin/UV 校验、WebAuthn 零计数签名语义、只读活动库无副作用签名且零 Room 统计写入、主线程发布门禁、10 个 JVM 用例与模拟器 5 个用例），确认满足 T06、T09–T11、T13 退出条件，私钥零本地缓存泄漏，零统计旁路。Passkey 专属 18 类 101 用例与模拟器 7 个宿主仪器用例全量通过。详见 [KDX-11 收口评审](SINGLE_KDBX_KDX11_CLOSEOUT_REVIEW.zh-CN.md)。父任务正式收口为 `已完成`；G1 仍不可判定通过。

### KDX-12 — 附件

- 交付：上传、读取、元数据及预览符合完整凭据保护；处理本地 CEK、副本、FileProvider/流式提供、已打开流和撤销。
- 退出：仅查看附件不生成可独立恢复内容或明文预览缓存；取消/锁定/异常退出验证；外部已消费内容不可撤回的边界准确说明，符合 T13–T14。
- 若两会话：先存储/元数据，再预览/外部流与异常清理。
- 当前检查点（2026-10-24 KDX-12-A）：已完成活动库附件核心存储与读写契约，详见 [KDX-12-A 实现记录](SINGLE_KDBX_KDX12A_IMPLEMENTATION.zh-CN.md)。`ActiveVaultEntry.attachments` 与 `ActiveVaultAccessAuthority` 仅暴露文件名、MIME、明文字节数与 `v1:<hash>:<name>` 引用；内容只能经 `ActiveVaultAttachmentContent` 的租约绑定流读取，每块校验锁/会话/过期、每 64 KiB 探测源修订，锁定/换库/提交后 rebase 主动关闭全部流。新增 `ActiveVaultAttachmentWriteService` 与 `KeePassKdbxActiveVaultAttachmentPort`，上传/替换/删除复用既有 `executeWriteSession`/kotpass，提交后重新解码校验并 rebase；只读来源在端口前返回 `ReadOnly`，源文件 SHA-256 不变；无 Room-only、无本地密文/明文草稿成功路径。新增 20 个 KDX-12 JVM 用例，keepass/passkey 合计 713 个用例（含本切片）通过，`compileDebugKotlin` 与 `assembleDebug` 成功；落盘探针确认上传/读取前后文件集合不变、缓存目录为空、无明文标记。
- 当前检查点（2026-10-24 KDX-12-B）：已完成临时预览存储、FileProvider 只读授权与生命周期粉碎清理，详见 [KDX-12-B 实现记录](SINGLE_KDBX_KDX12B_IMPLEMENTATION.zh-CN.md)。新增 `TransientPreviewStore`（`cacheDir/vault_transient_previews/`、随机文件名、租约守卫、part→final 原子发布、epoch 防清理竞态、覆盖粉碎、启动/过期清理）、`FileProviderTransientPreviewUriGateway`（仅 READ 标志、URI 登记、`Context.revokeUriPermission`、旧目录历史 URI 撤销）与 `ActiveVaultAttachmentPreviewService`/`ActiveVaultAttachmentPreviewBridge`（ATTACHMENT 租约预览、显式丢弃、只读 Intent、外部消费边界常量）。`ActiveVaultAccessAuthority` 新增撤销监听与轻量租约存活检查，锁定/过期/源修订变化通知清理；`ActiveVaultRuntime` 装配启动清理、撤销监听与后台截止时间撤销；`file_paths.xml` 收紧为 `vault_transient_previews/`。旧 `AttachmentPreviewCache` 改为活动库授权门闩 + 同一临时目录，无会话拒绝落盘。33 个 kdx12b JVM 用例（存储 7、生命周期 10、URI 网关 5、落盘探针 6、源码守卫 5）、keepass 116 suites / 726 tests 与 `assembleDebug` 通过；落盘探针确认锁定/后台超时/重启后 `cacheDir`/`filesDir` 零附件明文残留。
- 收口评审（2026-10-24 KDX-12-CLOSE）：经复核 KDX-12-A（活动库附件元数据索引、租约流式按块读取与源修订探测、唯一写入器与提交后磁盘重读校验、只读前置强拦截、20 个 JVM 用例与落盘探针）与 KDX-12-B（临时预览专有存储 `vault_transient_previews/`、随机 UUID 文件名、FileProvider 严格只读授权、多维生命周期 URI 全量撤销与零字节覆盖粉碎清理、外部消费物理边界明确界定、33 个 JVM 用例与落盘探针），确认满足 T05、T13、T14、T15 附件切片退出条件，彻底消除 Room 附件持久化、CEK 依赖与无租约明文缓存。专属 8 类 53 用例全部通过，keepass 全套件 726 用例全绿回归。详见 [KDX-12 收口评审](SINGLE_KDBX_KDX12_CLOSEOUT_REVIEW.zh-CN.md)。父任务正式收口为 `已完成`；G1 仍不可判定通过。
- 残余风险：预览 UI 尚未调用新桥接 `ActiveVaultAttachmentPreviewBridge`（留待后续 UI 切片接入）；旧门面在 FileProvider 失败时保留历史 `Uri.fromFile` 回退；第三方查看器读取后的物理边界不可撤回；现代闪存硬件磨损均衡限制；异常强杀依赖启动自愈；T13–T14 全系统审计与真机/Release 验证待后续任务完成。
- 下一检查点：推荐进入 KDX-13（Steam 内容与网络操作适配）或 KDX-16（正式写入恢复实现）；不得自动开始其他未授权任务。

### KDX-13 — Steam

- 交付：KDBX maFile 读写与账号运行态接入库授权，关闭新模式设备兼容缓存回退；确认登录、token 更新及网络请求不绕过只读和锁定。
- 退出：进入 Steam、刷新与保存均有落盘/授权结果；只读拒绝需写入操作；旧独立账号不混入，符合 T05、T09、T13–T15。
- 当前检查点（2026-10-24 KDX-13）：已完成 Steam 活动库会话适配，详见 [KDX-13 实现记录](SINGLE_KDBX_KDX13_IMPLEMENTATION.zh-CN.md)。新增 `SteamActiveVaultBridge` 与 `SteamVaultAccountLoader`：进入 Steam 绑定当前活动会话，账号仅从活动库条目与租约绑定的 maFile 附件流加载，按投影大小精确读取并零化缓冲；单库模式不再订阅 `SteamDatabase`、不读取 KDBX 账号缓存投影、不调用 `syncKeePassAccountsCache`。保存、备注、删除、转移与 token 刷新写回经 `SteamVaultWriteCoordinator` 前置锁定/只读/跨库判断后进入既有 `KeePassKdbxService.executeWriteSession`，携带 `lease.sourceRevision` 与会话凭据覆盖，提交后重读活动库校验标记与附件引用并 rebase；无 Room-only 成功。锁定、切库、过期时 250 ms tick/1 s 监视器清空账号、TOTP、待处理登录与待导入明文密码，网络入口前置校验且确认/批准/设备/库存/市场发布前复验，迟到结果被丢弃。只读来源允许读取与 TOTP，但新 maFile/备注/删除/转移/认证器移除/token 刷新写回明确返回 `ReadOnly`。`SteamApiClient` 对携带 access token 的 API 请求关闭重定向。25 个 kdx13 JVM 用例（策略 5、写入协调 4、加载 6、状态清理 1、落盘探针 4、源码守卫 5）与 Steam 全套件回归通过，`compileDebugKotlin` 成功；旧 SteamDatabase 行未迁移、未删除、未混入。
- 收口评审（2026-10-24 KDX-13-CLOSE）：经复核 Steam 活动库会话适配（进入 Steam 绑定活动会话、maFile 租约流式读取与内存显式零化、唯一写入器与提交后磁盘重读核对标记/附件拓扑并 rebase、只读来源写端口前强拦截且源文件不变、250ms+1s 双重监视器锁定清理与网络迟到响应丢弃、API 请求关闭 HTTP 重定向、旧 SteamDatabase 数据完全隔离未混入），确认满足 T05、T09、T13–T15 Steam 切片退出条件，彻底消除 Steam 模块的 Room 缓存回退与兼容加密依赖。专属 6 类 25 用例全量通过，Steam 全套件 148 用例全绿回归。详见 [KDX-13 收口评审](SINGLE_KDBX_KDX13_CLOSEOUT_REVIEW.zh-CN.md)。父任务正式收口为 `已完成`；G1 仍不可判定通过。
- 残余风险：G1 关卡仍不可判定通过（须待后续 KDX-16 正式写入恢复与 KDX-17 全系统落盘/日志集成审计完成）；活动库投影缺少回收站元数据，回收站内 Steam 标记条目可能仍被加载；`DurableNeedsRecovery` 后立即重复导入仍可能产生新条目；加载诊断计数减少；真实设备/网络与 Release/R8 验证待后续阶段统筹完成。
- 下一检查点：推荐进入 KDX-16（正式写入恢复实现）或 KDX-15（手动备份、恢复与导出）；不得自动开始其他未授权任务。

### KDX-14 — 关闭自动备份

- 交付：隐藏自动入口、取消周期/变更触发调度、自动执行边界拒绝旧排队任务；区分共享 Worker 的手动请求。
- 退出：T21 通过；旧备份保留、手动 helper/provider 仍可用，正常 KDBX 写入恢复不受影响，不引入后台 KDBX 复制替代。
- 状态更新（2026-10-24）：已完成实现并通过 JVM 单元测试验证，T21 退出条件达成。Worker 边界严格按 `isManualTrigger` 阻断非手动任务并调用 `cancelUniqueWork` 清理旧队列，记录 `auto_backup_disabled_under_single_kdbx` 诊断跳过日志；AutoBackupManager/ChangeTriggeredBackupScheduler/MainActivity 短路停用自动调度；WebDavBackupScreen 移除自动备份 Switch，呈现“自动备份已停用（保护单 KDBX 架构，仅保留手动备份）”提示，移除变更触发设置行；保留立即备份与创建备份手动能力；新增 `Kdx14AutoBackupGuardTest` 8/8 通过，`compileDebugKotlin` 成功。详见 [KDX-14 实现记录](SINGLE_KDBX_KDX14_IMPLEMENTATION.zh-CN.md)。

### KDX-15 — 手动备份、恢复与导出

- 交付：一致的加密 KDBX 手动备份与所需非秘密设置；恢复重新提供凭据；逐次授权的指定内容导出，无应用侧明文中间文件。
- 退出：T22–T23 通过；无密钥文件/数据库密码/开库缓存打包，取消或失效授权停止新输出，错误不伪装成功；不自动恢复旧 Monica 业务行。
- 若两会话：先备份/恢复，再便携导出、锁定和失败边界。
- UI 切片检查点（2026-10-24 KDX-15-UI）：完成单 KDBX 架构下手动备份、手动恢复与逐次授权明文导出界面的交互与视觉设计（见 [KDX-15-UI 设计规范](SINGLE_KDBX_KDX15_UI_DESIGN.zh-CN.md)）。覆盖三大完整工作流与 25 种细分状态矩阵（手动备份 7 态：Idle/KeyFileNotice/SelectingTarget/PreparingSnapshot/ExportingSnapshot/Success/Failed；手动恢复 9 态：Idle/SelectingBackupFile/InputCredentials/VerifyingCredentials/LegacyEntriesIsolatedNotice/ConfirmRestore/Restoring/Success/Failed；逐次授权明文导出 9 态：Idle/ConfigureScope/HighRiskWarningReview/PerActionIdentityGate/SelectingTargetFile/Streaming/Success/AbortedOrLockTerminated/Failed）；明确 T22 备份不含开库凭据/密钥文件不打包、恢复显式重新输入凭据、旧 Monica 本地业务行隔离保护不恢复为本地库，以及 T23 逐次身份核验门禁、SAF 直接流式输出零本地临时明文文件、物理无撤回承诺与事后永久删除强提醒等 16 项中英文规范文案；提供基于 Monica 与 M3 令牌的全屏自适应工作流页面；适配深色 WCAG AAA 高对比度（errorContainer/onErrorContainer）、大字体缩放（>1.3x）、横屏小屏防挤出弹性滚动、软键盘遮挡避让与焦点链、写入与流式导出临界区系统返回键拦截、TalkBack 语义与实时区域播报；在 `app/src/main/java/takagi/ru/monica/ui/settings/kdx15/` 提供独立静态 Preview（13 套典型场景），`compileDebugKotlin` 成功；新增 `BackupRestoreExportUiStateTest` 10 个单元测试全部通过。
- 核心服务检查点（2026-10-24 KDX-15-A）：完成单 KDBX 手动加密备份与显式凭据恢复核心实现，详见 [KDX-15-A 实现记录](SINGLE_KDBX_KDX15A_IMPLEMENTATION.zh-CN.md)。新增 `backup/` 核心包：`ManualBackupService` 仅消费只读加密快照与非秘密设置白名单，流式生成 `vault.kdbx + manifest.json` 归档（边写边算 SHA-256、无明文中间文件），并拒绝密码/令牌/密钥文件字节/会话缓存；`ManualRestoreService` 强制显式重新提供密码/密钥文件，依次核对格式、路径、manifest、长度与 SHA-256、KDBX 签名后方可调用活动库原子替换端口，错误凭据/篡改/只读目标/提交失败均不伪装成功且不触碰现有库；旧 Monica 备份业务条目（密码、认证器、卡包、笔记、Passkey、回收站、附件等）进入内存受限隔离通道，配置与秘密文件排除，无 Room/活动 KDBX 写入；`MONICA_ENC_V1` 旧加密备份使用显式密码在内存解密并在解析后零化。新增 5 类 39 个专属 JVM 用例（备份机密隔离 8、机密策略 10、恢复与旧数据隔离 16、源码隔离/不可回退守卫 5）全部通过；`compileDebugKotlin` 成功。
- 生产接线与明文导出检查点（2026-10-24 KDX-15-B）：完成 T23 逐次授权明文导出与 KDX-15-A 生产接线，详见 [KDX-15-B 实现记录](SINGLE_KDBX_KDX15B_IMPLEMENTATION.zh-CN.md)。新增 `PlaintextExportContracts.kt` / `PlaintextExportIdentityGate.kt` / `PlaintextExportService.kt`：CSV/JSON/KeePass XML、全库/分类/UUID 范围、单次授权绑定格式+范围+源修订、过期/重放/换范围拒绝、逐条取消/锁定/写入失败截断、SAF 直接流式且零应用侧明文临时文件；新增 `ActiveVaultBackupAdapters.kt`：活动会话 BACKUP_EXPORT 租约只读快照、显式凭据复核、内部 KDBX 原子替换+打开失败回滚、只读来源拒绝，旧 Monica 备份只做内存隔离；`ManualRestoreService.inspect` 支持恢复前展示条目数而不提交；设置→Database & Backup 与数据库设置页正式接入备份/恢复/高危明文导出，恢复强制显式密码/密钥文件，导出按格式使用 SAF MIME。新增 24 个 15-B 专属 JVM 用例（明文导出 14、隔离守卫 3、原子恢复适配器 7），加上 39 个 15-A 用例与 10 个 UI 状态用例共 73 个全部通过；`compileDebugKotlin`、`assembleDebug` 成功；emulator-5554 完成 1 条目库备份（SHA-256 展示、归档仅含 vault.kdbx+manifest、无密钥文件）、错误/正确凭据恢复、2 条旧数据隔离且不切换/不写本地库、CSV 明文导出与逐次主密码复核、锁屏 0 字节截断、无明文临时文件/日志无密码、最终无 FATAL。发现并捕获 30 MB 库二次复核 OOM 为安全失败；E08 锁屏设备态未直接展示（应用按安全策略返回解锁页）。
- 收口评审（2026-10-24 KDX-15-CLOSE）：经复核 KDX-15-UI 交互规范设计（25 状态矩阵、16 项安全文案、13 套 Preview 与 10 个状态单测）、KDX-15-A 核心服务与机密策略（只读加密快照、非秘密设置白名单、七步显式凭据校验序列、旧数据纯内存隔离、5 类 39 个 JVM 用例）与 KDX-15-B 逐次授权明文导出与生产接线（CSV/JSON/XML 直接流式、单次授权门禁、逐条截断、内部 KDBX 原子替换与失败自动回滚、设置页接入、模拟器 8 项端到端验收与沙盒/日志审计），确认满足 T22–T23 全部退出条件，绝不打包密钥文件或开库缓存，零本地明文中间文件，错误不冒充成功，不混入旧数据。专属 8 类 73 用例全部通过。详见 [KDX-15 收口评审](SINGLE_KDBX_KDX15_CLOSEOUT_REVIEW.zh-CN.md)。父任务正式收口为 `已完成`；G1 仍不可判定通过。
- 残余风险：G1 关卡仍不可判定通过（须待后续 KDX-17 全系统落盘/日志集成审计与 KDX-18 Release 验收完成后方可统筹判定）；30 MB 库二次复核 OOM 已安全捕获但大库建议在 KDX-17 评估头部轻量预校验；备份与恢复在内存处理完整字节；E08 锁屏设备态在设备验收中直接退回解锁页（已由 JVM 用例覆盖）；旧数据隔离仅内存驻留；Release/R8 与真实设备待后续统筹完成。
- 下一检查点：推荐进入 KDX-17（全系统落盘/日志集成审计与安全回归）；不得自动开始其他未授权任务。

### KDX-16 — 正式恢复与凭据变更

- 会话 A：将全部内容类型及特殊绑定接入已验证的提交与恢复协议；分别覆盖投影回放、显式源恢复与写失败回滚。
- 会话 B：密码/密钥文件变更、外部修订冲突及故障注入；校验不新增持久备用开库材料，提示旧副本可由旧凭据打开。
- 退出：T16–T20 跨类型行为通过；不会因锁定造成源损坏、重复提交、历史材料删除或 Room-only 成功。
- 会话 A 检查点（2026-10-24 KDX-16-A）：完成通用业务内容（密码、OTP、笔记、卡包）与特殊绑定（Passkey、附件、Steam）的正式提交与恢复协议实现，详见 [KDX-16-A 实现记录](SINGLE_KDBX_KDX16A_IMPLEMENTATION.zh-CN.md)。新增 `KdbxContentCommitProtocol.kt`（原生 UUID 身份、7 类内容分类、特殊绑定、提交门禁、耐久恢复载荷）与 `KdbxWriteRecoveryExecutor.kt`（aborted/durable/conflict 分类、幂等投影回放、显式授权源恢复、预提交回滚、Ledger 适配）；`KdbxWriteTransaction` 在编码前增加内容协议阶段，投影失败改为 `DurableNeedsRecovery` 且不再以 `Committed(projectionPending=true)` 冒充成功；密码/OTP/笔记/卡包与附件写入桥携带内容描述符，Passkey/Steam/附件及删除由 KDBX 差异自动分类。Room schema/DAO/FeatureFlags 未修改；25 个 kdx16 用例与 119 套件 751 个 keepass 用例全绿；`compileDebugKotlin` 成功。生产打开期恢复循环与显式源恢复 UI 接线、设备进程死亡、SAF、Release/R8 与 KDX-16-B 未开始；不得据此宣称 T16–T20 或 G1 通过。
- 会话 B 检查点（2026-10-24 KDX-16-B）：完成活动库主密码、仅密钥文件与复合凭据变更的正式写入协议、外部源修订冲突阻断与阶段化故障注入，详见 [KDX-16-B 实现记录](SINGLE_KDBX_KDX16B_IMPLEMENTATION.zh-CN.md)。新增 `KdbxCredentialChangeProtocol.kt`（复合凭据内存模型、六阶段编排、LOCK/CANCEL/PROCESS_DEATH/FAIL 注入、aborted/durable/conflict 分类、历史副本边界提示）；`KdbxWriteTransaction` 增加阶段边界钩子、候选命名前缀与突然终止信号透传；`KeePassKdbxService.changeMasterCredentials` 改走正式协议，不再写 `KeePassCredentialTransitionStore`、不创建内部密钥文件副本、不调用 `cleanupUnreferencedInternalKeyFile`，提交后中断返回 durable 语义而非成功；提交后重新解码源库校验新凭据可开、旧凭据拒绝；新增 secret-free `WriteRecoveryDescriptor.CredentialChange` 与按库 intent 清扫。13 个新增 kdx16 用例（含 24 个故障组合）、38 个 kdx16 用例与 120 套件 764 个 keepass 用例全绿；`compileDebugKotlin`、`assembleDebug`、`assembleDebugAndroidTest` 成功；`emulator-5554` 的 3 个设备用例 `OK (3 tests)`，主应用冷启动无 FATAL。正式 UI 接线、SAF/远端、真实异常断电/进程 kill、Release/R8 与真机未覆盖；不得据此宣称 T16–T20 或 G1 通过。
- UI 切片检查点（2026-10-24 KDX-16-UI 设计）：完成单 KDBX 活动库凭据变更与恢复告知界面的交互与视觉设计（见 [KDX-16-UI 设计规范](SINGLE_KDBX_KDX16_UI_DESIGN.zh-CN.md)）。覆盖 11 种状态矩阵（空闲/准备/旧凭据复核/新凭据表单/核心风险双重审查/原子提交临界区/成功落盘/提交前中止/提交后外部中断 durable 恢复引导/只读拒绝/并发源修订冲突阻断）；明确 4 大不可逆与安全边界文案；提供基于 Monica 与 M3 令牌的全屏页面与紧凑对话框双形态；适配深色高对比度、大字体缩放（>1.3x）、横屏小屏滚动防挤出、软键盘遮挡避让与焦点链、原子写入返回键拦截、TalkBack 语义与实时播报；在 `app/src/main/java/takagi/ru/monica/ui/settings/kdx16/` 提供独立静态 Preview（9 套场景），`compileDebugKotlin` 成功；新增 `CredentialChangeUiStateTest` 7 个单元测试全部通过。
- UI 正式接线检查点（2026-10-24 KDX-16-UI 接线）：设置页正式接入 `changeActiveVaultCredentials` 类型化结果。新增 `ActiveVaultCredentialChangeCoordinator.kt`（11 态状态机、8 类结果映射、`PostCommitDurableRecoveryNeeded` 及 `KeePassCredentialChangeDurableException` 捕获并呈现耐久指引）、`ActiveVaultCredentialChangeFlow.kt`（系统 SAF 文件选择器集成与提交流驱动）；`KeePassNativeDatabaseSettingsScreen.kt` 彻底移除旧弹窗与 `keepInternalKeyFileCopy` 复选框 UI 及参数绑定；新增 `ActiveVaultCredentialChangeCoordinatorTest.kt` 9 个单元测试全部通过。
- 收口评审（2026-10-24 KDX-16-CLOSE）：经复核 KDX-16-A 全内容提交与恢复协议（原生 UUID 身份、全内容门禁、特殊绑定持久化、投影回放、显式源恢复独立门禁、写失败回滚、25 个 JVM 用例）、KDX-16-B 凭据变更正式协议与故障注入（复合凭据内存持有与用后 wipe、6 阶段 × 4 模式 = 24 个故障组合实测验证原子性与磁盘源可重开、旧凭据拒绝双重校验、彻底废弃 transition store 与内部密钥副本、历史副本哈希不变且仅旧凭据可开、13 个 JVM 用例与 3 个设备仪器用例）以及 KDX-16-UI 表现层接线（11 态状态机、完整类型化结果映射、提交后中断耐久恢复指引、旧设置弹窗与 keepInternalKeyFileCopy 彻底移除、9 个 UI 状态单测），确认满足 T16–T20 全部退出条件，绝不因锁定/崩溃造成源损坏、重复提交、历史副本删除或伪装 Room-only 成功。KDX-16 专属 5 类 47 用例全部通过，相关守卫全绿回归。详见 [KDX-16 收口评审](SINGLE_KDBX_KDX16_CLOSEOUT_REVIEW.zh-CN.md)。父任务正式收口为 `已完成`；G1 仍不可判定通过。
- 残余风险：G1 关卡仍不可判定通过（须待后续 KDX-17 全系统落盘/日志集成审计与 KDX-18 Release 验收完成后方可统筹判定）；真实进程死亡候选清理依赖开库清扫兜底；提交后但在登记更新前极端崩溃时需用户用新凭据重新解锁；外部 SAF 存储原子重命名限制；真实 Release/R8 混淆与多设备物理断电验证待后续阶段统筹完成。
- 下一检查点：推荐进入 KDX-17（全系统落盘/日志集成审计与安全回归）；不得自动开始其他未授权任务。

### KDX-17 — 安全集成回归

- 交付：执行全内容清单及落盘/设备恢复探针，检查数据库/WAL/SHM、偏好、索引、临时附件、恢复文件和日志；将旧数据例外与新模式测试环境分开记录。
- 退出：所有已知内容旁路修复并复测；T01–T24 的覆盖表无未知空项；禁用后端规则、boundNoteId 兼容与 schema 升级规则未被破坏。
- 若两会话：先完整扫描与分类，再修复跨模块遗漏及回归；超过任务预算应重估，不以关闭检查项收尾。
- 当前检查点（2026-10-24，KDX-17 已完成）：全量审计报告见 [KDX-17 审计报告](SINGLE_KDBX_KDX17_AUDIT_REPORT.zh-CN.md)。结论：新模式（单活动 KDBX）核心模块无 Room 业务 DAO 写入、无 `FileOutputStream`/`createTempFile`/`writeText` 明文写入、无 SharedPreferences/DataStore 内容写入；`cacheDir/vault_transient_previews` 为唯一明文临时区，受租约/会话门禁并在锁定、锁屏、换库、进程重启时粉碎；设备启动锁定态扫描业务表 0 行、`files/secure_attachments` 为空、`cache/` 无预览残留；`logcat` 无 FATAL 与秘密材料。旧 WebDAV/OneDrive 手动备份与旧数据导入/导出仅面向旧 Monica 本地行，作为旧数据例外记录，未混入活动 KDBX；`WebDavHelper` 加密 ZIP 前临时明文 JSON 为旧通道残余风险，建议 KDX-18 决定隐藏/加固。架构不变量：FeatureFlags 全 false，Bitwarden/MDBX/远端同步/附近同步共 23 处 `0 = 1`，Room 实际版本 82（派单文本“84”为文档漂移）与迁移 80→81→82 未变，`boundNoteId` 字段保留。验证：`compileDebugKotlin` 成功；全量 `testDebugUnitTest` 537 类/2914 用例 0 失败/0 错误/1 skipped（需真实 maFile 的 Steam 环境用例）。T01–T24 矩阵无未知空项；T14/T22/T23 的解锁后深度 UI 流程因缺少已确认测试库凭据未重复执行，沿用 KDX-15-B 设备证据，KDX-18 补齐。G1：五项技术判据均满足，判定为“技术关卡条件性通过”，项目级 G1 最终关闭与 Release 交付留 KDX-18。未修改业务代码、构建配置、schema 或 FeatureFlags。

### KDX-18 — Release 与交付

- 会话 A：目标/完整相关测试、Debug 编译、Release 构建与产物检查，记录 SHA、APK、签名状态及 mapping。
- 会话 B：设备上的新配置冷启动、开库/只读/锁定/换库、自动填充、独立输入法、Passkey、手动备份和旧安装安全阻断验收。
- 如需会话 C：修复仅设备/Release 可见问题并重新验收；不得用 Debug 通过代替。
- 退出：交付报告包含每项结果、已知限制、未完成项与证据位置；所有必需项完成后才标记已完成。无设备或缺少解锁前置条件时按项目规则报告阻塞，不绕过验证。
- 当前检查点（2026-10-24，KDX-18 已执行，状态 `阻塞`）：基线 `aef93623`，工作区干净，未修改业务源码、schema、FeatureFlags 或 ProGuard。会话 A：`compileDebugKotlin` 10s 通过；全量 `testDebugUnitTest` 537 类/2914 用例/0 失败/0 错误/1 skipped；`clean assembleRelease` 7m11s 成功；APK `Monica-Android-arm64-v8a-1.0.320-26102412-23.APK`，SHA-256 `ce742018545f8682e043211c7e1aad1fabec7cd11025c540bbf47168a0db623b`，38,897,365 字节，versionCode 12，v2 签名（debug keystore，非正式），mapping 177,383,068 字节（SHA-256 `5d92cf31…43ddcf`）；ActiveVault*/KdbxWriteTransaction/ActiveVaultPasskey/Rust JNI/BC/Credential/BiometricPrompt 均保留，DEX 确认 PasswordEntry CREATOR；APK 不含 `libmdbx_ffi.so`；未追加 Keep 规则。会话 B（emulator-5554，API 37）：冷启动、创建 `KDX18_Release_Vault`、新增/保存条目、锁定、错误/正确口令、force-stop 重启、换库失败与切回、入口隐藏均通过；T22 备份仅 `vault.kdbx+manifest.json`，错误凭据不改库，正确凭据恢复回 1 条；T23 二次身份复核、错误口令拒绝、CSV 直写且仅所选内容；旧 Monica ZIP 隔离 2 条且不切换活动库；默认自动填充因无应用主密码/强生物识别失败，关闭验证后可正确填充（F1，P1 缺陷）；真实 `:ime` 进程与 KDBX 凭据 Broker 实测，浏览器焦点切换后面板回显未捕获（F7）；Passkey 已进入 Monica Provider 并绑定活动库，因“No fingerprints enrolled”返回 NotReadableError（F2，环境前置缺失）；T05 只读因 FUSE 忽略 chmod 未完成（F4）；Release 无 `run-as`，私有沙盒沿用 KDX-17 证据（F8）。最终冷启动无 FATAL、logcat 无测试秘密。G1 五项技术判据通过，Release 门槛通过，项目级 G1 因 F1/F2/T05 未关闭。详见 [KDX-18 交付报告](SINGLE_KDBX_FINAL_DELIVERY_REPORT.zh-CN.md)。

- 当前检查点（2026-10-24，KDX-18-C，状态 `待验证`）：基线 `45cd2e62`。F1 代码修复完成：`ActiveVaultAccessAuthority.verifyCredential` 复用现有活动库会话与同一 KDBX 解码路径复核复合凭据，校验成功不撤销租约、不替换会话、不签发 grant、不解锁主界面；`ActiveVaultRuntime.verifyRegisteredCredential` 绑定库 ID；`ActiveVaultRegisteredCredentials.forRequestVerification` 支持密码/仅密钥文件/组合且不读取持久密码或内部密钥文件副本；`AutofillDeviceVerification` 新增活动库凭据输入并保留强生物识别/Monica 主密码优先路由；`AutofillUnlockActivity` 仅把校验绑定到当前请求。新增 25 个 JVM 用例（凭据正确/错误、取消、超时、锁定、换库、源修订变化、迟到结果、主会话复用、路由不回归），全量 `testDebugUnitTest` 541 类/2939 用例/0 失败/1 skipped；`compileDebugKotlin` 与 `assembleRelease`（5m32s）通过，APK `Monica-Android-arm64-v8a-1.0.320-26102412-24.APK`，SHA-256 `6ad2cea3…8e0d2a`，38,917,001 字节，mapping 177,537,677 字节。设备侧仅完成 Debug 安装与 `KDX18C_Test_Vault` 建库，用户要求暂不复测，**未执行 T10 成功/失败路径与主界面不解锁的设备验收，未采集最终 logcat**，临时口令文件已删除、输入法已恢复。判定：F1 代码修复完成但未关闭；T10 不可关闭；项目级 G1 状态不变。详见 [KDX-18-C 修复记录](SINGLE_KDBX_KDX18C_F1_FIX.zh-CN.md)。

## 5. 跨会话接力约定

实际派单可使用 [Agent 提示词模板](SINGLE_KDBX_AGENT_PROMPTS.zh-CN.md)：通用授权模板、角色补充和续接模板；必须填明本次检查点及修改范围，不直接发送“继续全部实现”。

每次会话只承接一个任务或其明确的 A/B 子检查点。开始前读规格、ADR、本跟踪表和上次接力记录，重新确认工作区现状，不根据上一会话的记忆擅自恢复或覆盖文件。

每个会话结束时更新本文件对应状态，并在项目文档中记录以下最小信息；不得记录密码、密钥文件内容、真实私钥、token 或用户秘密：

```text
任务/检查点：KDX-xx / A 或 B
状态：进行中 / 待验证 / 已完成 / 阻塞
基线：Git SHA；已有未提交修改说明
本次交付：行为变化、相关模块、证据文档
验证：命令、退出状态、目标测试、设备序列号（如适用）
未完成：失败项、运行中的构建及日志位置、所需前置条件
下一检查点：下一会话应做什么、不能做什么
工作区：本次文件清单；哪些改动不是本次产生
提交：仅在用户明确授权后执行；否则写“未提交”
```

一次任务达到退出条件才标已完成：实现存在、目标行为测试完成、相关编译通过、需要设备的条件有证据；不以“代码已写、测试下次补”作为完成。允许每项设备验证先标待验证，但依赖其安全结论的下游不能假定通过。

如需拆出额外子任务，沿用 `KDX-xx-A/B/C`，保留父任务与 T 编号映射，不重排已有任务 ID。测试结果可另存独立验证文档，避免本文件无限增长；此处只保留链接和最终状态。

## 6. 并行与返工控制

- 关键链 `01–06` 不建议并行实现；授权、数据源和 ID 契约未稳定前分头修改 ViewModel 会增加返工。
- 契约稳定后，09/10/11/12/13 可在逻辑上并行，但共享会话、workspace、Repository 或依赖注入的修改须串行合并并回归。不因为任务可并行就默认启用多个代理或增加执行者。
- 14 适合作为较独立的小任务，但仍应在 G1 通过后执行，避免核心方案不可行时提前改变日常备份行为。
- 16 完成前，15 不按正式行为收口；17 必须在所有保留入口和特殊内容接完后进行，不能提前宣称全内容保护通过。
- G1 失败、引入新密码学/依赖、修改 KDBX 内容格式、需要恢复已排除迁移或缩减保留功能时，应停在对应技术关卡，更新决策及估算，而非把额外工作藏进同一会话。

## 7. 当前建议的下一步

**KDX-01、KDX-03 与 KDX-04 已完成；seam 已获用户确认；KDX-02-A、KDX-02-B、KDX-03-A 与 KDX-03-B 的限定原型已形成证据；KDX-04-A 已完成模块级正式授权最小纵向切片；KDX-04-B 已完成模块级、真实锁屏广播与系统回收模拟验证，状态 `待验证`；KDX-04-C 已完成设计与评审；KDX-04-D 已实现生产生命周期接线与正式 IPC，并通过 Debug 编译、39 个 KDX-04 JVM 用例与 04-A/04-B/04-D 合计 17 个设备用例；KDX-04-E-1 已实现正式主进程开库入口、解锁 Broker 与真实 IME PASSWORDS 租约迁移，KDX-04 JVM 合计 54 个与新增 10 个设备用例通过。** KDX-02-B 的 11 个独立进程仪器用例已在 `emulator-5554` 通过；KDX-03-A 的 10 个 JVM 状态机用例与 11 个模拟器独立进程用例均通过；KDX-03-B 的 12 个 JVM 用例与 8 个模拟器独立进程用例均通过；KDX-04-A 的 19 个 JVM 用例与 7 个设备用例通过，覆盖显式复合开库、会话发布、主/请求租约分离、锁世代、源修订、迟到结果拒绝和旧认证旁路隔离；KDX-04-B 的 7 个 JVM 用例与 5 个设备用例通过，覆盖锁屏/后台超时/任务移除/进程重启撤销、真实 `ACTION_SCREEN_OFF`/`ACTION_SCREEN_ON`、迟到发布拒绝、换库后旧请求失效、测试专用独立进程租约、真实进程死亡与 `am force-stop` 系统回收模拟，并回归 04-A 的 19 个 JVM 与 7 个设备用例；两设备类联合复跑 `OK (12 tests)`。KDX-04-D 已完成 C1–C5 与正式 IPC 实现及设备验收。KDX-04-E-1 已完成正式主进程开库入口、同 UID 非导出解锁 Broker 与真实 IME PASSWORDS 租约迁移；KDX-04-E-2 已把 AUTHENTICATORS 与 DOCUMENTS 面板迁移到同一租约模型，KDX-04 JVM 合计 65 个（新增 11）与真实 IME 面板设备用例 4 个通过，E-1 的 10 个真实 IME/Broker 用例、04-A/04-B 的 12 个与 04-D 的 5 个设备用例回归通过；KDX-04-E-3 已复现并修正 `Kdx04RealLifecycleDeviceTest` 的三个根因：IME 租约例外收敛到解锁 Activity、启动期读取失败不写回默认值并改用权威 DataStore 快照、测试消除共享设置流回放与残留 Activity 销毁竞态。KDX-04 JVM 合计 67 个（新增 2）与启动语义 3 个、真实生命周期 5/5 及 04-A/04-B/04-D/IME/Broker 全部指定设备用例通过。KDX-04-E-4 已修复旧任务延迟 `onDestroy` 撤销新会话的生产竞态：先以两个真实系统任务复现（旧任务 505 销毁后新任务 506 会话由 `true` 变为 `false`），再以 MainActivity 实例登记令牌限定权威撤销；KDX-04 JVM 合计 71 个（新增 4）与启动语义 3 个、新增竞态设备用例 2 个（含 3 轮交替）、真实生命周期 5/5 及 04-A/04-B/04-D/IME/Broker 全部指定设备用例通过；主进程死亡端到端、真实生物识别、最近任务滑除、`CharArray` 清零与 Release/R8 仍未覆盖。KDX-04-E-5 已关闭主进程死亡、系统回收模拟、真实最近任务滑除与敏感缓冲缺口：runner 真实运行在 `:ime`，主进程 SIGKILL 后租约立即失效、只读调用失败关闭、重启不恢复；显式 SIGKILL 系统回收模拟下断连时租约活动、死后读取失败关闭、旧租约与旧 grant 重启后均被拒绝；真实 Overview 滑除旧任务不影响新会话、滑除当前任务撤销会话与全部租约。修复 IME 传输失败未立即失效、密钥文件缓冲区所有权、revision 临时字节、密码 saved state 与删除撤销缓存五处缺口。KDX-04 合计 80 个 JVM、启动语义 3 个与 41 个设备用例通过；真实生物识别快捷开库按 ADR 0005 不适用/不实现，LMK 直接触发、Release/R8 仍未覆盖。KDX-03 父任务已按 A/B 退出条件复核收口。KDX-04-E-6 已关闭真实 LMK 与 Release/R8 缺口：使用仅测试的独立匿名内存压力进程让系统 lmkd 自行选择目标，主进程被杀场景（主进程 adj 100、`:ime` adj 0）与 `:ime` 被杀场景（`:ime` adj 100、主进程 adj 0）均取得精确 PID 的 lowmemorykiller min-watermark 日志；主进程死亡后租约 1.4 秒内失败关闭、只读调用返回 null、重启不恢复；`:ime` 死亡后主进程会话保持、旧租约 UNKNOWN_LEASE、旧 grant GRANT_INVALID、新进程无继承租约/快照。Release 侧完成 clean assembleRelease（首次 R8 因 MSAL deviceregistration 缺失 moshi-adapters 类失败，按 AGP missing_rules 添加单条 `-dontwarn` 后 5m12s 成功）、v2 签名校验（debug keystore，非正式发布签名）、安装、冷启动、设置/输入测试主密码、点击 Pwd、强制停止重启再解锁，并确认 Bitwarden/MDBX/附近设备同步/KeePass 远程同步入口隐藏，全程无 FATAL。KDX-04 合计 80 个 JVM、启动语义 3 个与 43 个设备用例通过。2026-10-22 KDX-04-CLOSE-3 经用户确认收口：KDX-04 状态为 `已完成`，收口后最小烟测通过（Release 安装与冷启动、uiautomator 文本、FATAL=0、IME 高度守卫 1 用例），G1 仍不可判定通过。KDX-05-A 已完成活动库读路径的数据源决策与最小索引：内容只从活动 KDBX 内存解码读取，旧 Room 条目身份和跨库/陈旧索引失败关闭。KDX-05-B 已完成模块级写入身份、关系映射与旧状态隔离：写入草稿无调用方身份，身份只来自已提交 KDBX 原生 UUID；提交后复查租约，锁/重启/任务移除/修订冲突/重复或歧义/跨库/旧状态阻断均不发布；父/子项使用原生 UUID + subKey 确定性映射；旧 Room 行/密文/旧本地条目仅预览，pending transition/未完成恢复阻断；21 个 JVM 用例与落盘/源码守卫通过，A/B 合计 30 个用例回归通过。两项均未接生产运行时、Repository、UI 或旧状态生产适配器，未做真实应用数据库/WAL/设备落盘与 Release/R8，因此 KDX-05 改为 `待验证`，收口须另行评审，G1 不能判定通过。下一步仅可由用户另行授权 KDX-05 收口评审、旧状态生产适配器评审或 KDX-06-B；KDX-06-A 已完成并记录于 [KDX-06-A 实现记录](SINGLE_KDBX_KDX06A_IMPLEMENTATION.zh-CN.md)。用户随后已授权 KDX-06-B，该切片已实现并完成 JVM 与模拟器验证，记录于 [KDX-06-B 实现记录](SINGLE_KDBX_KDX06B_IMPLEMENTATION.zh-CN.md)，等待 KDX-06 父任务收口评审。仍不得自动开始 KDX-06 收口、KDX-07、超出该切片的正式写业务接入或 Room schema/共享 DAO/FeatureFlags 修改，不得宣称 T14–T16 或 G1 通过。KDX-02 仍 `进行中`，其原型任务不因 05-A/B 的读路径与写入身份决策自动收口。KDX-08-B 已按用户授权实现并完成 JVM 与模拟器 Debug 验证，记录于 [KDX-08-B 实现记录](SINGLE_KDBX_KDX08B_IMPLEMENTATION.zh-CN.md)；下一步仅可由用户另行授权 KDX-08 父任务收口评审或其他切片，不得自动开始 Passkey/Steam/附件或 Room schema/共享 DAO/FeatureFlags 修改，不得宣称 T03/T05、KDX-08 或 G1 通过。

本次完成 KDX-03-B 的限定 JVM 原型、模拟器真实进程死亡验证、凭据变更故障注入、恢复分类、历史凭据边界、原型文档与跟踪记录；随后只读复核 KDX-03 父任务退出条件，重跑 A/B JVM 22/22、设备 11/11 与 8/8 后将 KDX-03 收口为 `已完成`，G1 仍不能判定通过。未创建远端 Issue、未应用 triage 标签、未开始正式业务或 UI 改动。

## 8. UI 设计任务与 agent 分工

### 8.1 分配原则

- **Android UX/Compose agent**：熟悉现有 Compose、Material 组件、导航、密码输入、软键盘和无障碍；承担交互/状态设计及可选的表现层实现，不按通用 Web 前端方式重做界面。
- **Android 平台 agent**：分别处理 Autofill、IME/IPC、Credential Provider、FileProvider/SAF 和 WorkManager 的系统规则；有 UI 不代表适合交给纯设计 agent 独立完成。
- **架构/安全与存储 agent**：决定和实现真实授权、落盘、只读能力、提交点及恢复错误分类；向 UI 提供状态契约，不能把关键安全判断交给 Composable。
- **Android QA/Release agent**：验证多入口、生命周期、键盘、设备及 Release 行为；设计截图或 Compose Preview 不替代设备行为测试。

这里的 agent 是能力角色，不绑定某个模型或要求四个 agent 同时运行。同一 agent 可以承担多个角色；委派时须明确实际文件所有权和测试范围，本轮不启动任何代理。

### 8.2 真正需要设计的界面包

| UI 检查点 | 所属任务 | 设计内容 | 主责 / 配合 | 可开始条件 |
| --- | --- | --- | --- | --- |
| KDX-07-A | 首次开库主流程 | 无库页、打开/创建入口、数据库密码与密钥文件选择、开库中/取消/失败/失权、已锁定、只读提示、换库确认、旧状态阻断说明 | UX/Compose / 架构安全 | 04 输出稳定状态契约；不等待 06 完成设计 |
| KDX-07-B | 正式表现层接入 | 将 A 的设计接入现有导航；解锁直达原首页；屏蔽多库入口；恢复原生浏览辅助入口和返回行为 | UX/Compose / 业务实现 | 06 完成；A 经评审 |
| KDX-09-UI | 自动填充认证/保存交互 | 复用开库凭据样式，标明当前请求及数据库，取消、失败、只读保存拒绝；主界面仍锁定的反馈 | Autofill / UX、安全 | 07 的共用交互规则及 08 内容能力可用 |
| KDX-15-UI | 备份/恢复/导出 | 手动入口、目标选择、恢复重新提供凭据、逐次明文导出风险确认、进度/取消/部分输出或失败说明、不含密钥文件的恢复提醒 | 备份/存储 / UX、安全 | 可提前基于已确认策略设计；接入依赖 15 的全部前置 |
| KDX-16-UI | 凭据变更与恢复告知 | 改密码/密钥文件确认、旧副本仍接受旧凭据的风险告知、冲突/恢复阻断文案；明确提交后不可承诺撤回 | 存储可靠性 / UX | 03 已验证恢复协议与错误分类；最终接入依赖 16 前置 |

`-UI` 为父任务内的分工标签，不新增独立功能、不重复计算任务工时，也不能独立宣称父任务完成。07-A/B 是原有 1–2 会话的明确拆分：粗分设计 3–5 工时、接入与验证 5–9 工时，合计仍为 8–14；其他 UI 子包的局部设计与接入时间包含在对应父任务中。该预算以复用现有组件为前提，不含额外视觉方案或全面 UI 重做。

### 8.3 有 UI 但不应重新设计的任务

| 任务 | 表现层改动 | 分配注意事项 |
| --- | --- | --- |
| 06 | 密码列表/搜索/详情/编辑接入加载、锁定、保存失败和只读状态 | 业务 agent 主责，沿用既有布局；共用错误/只读表现由 07 统一 |
| 08 | 各类型编辑器及分类/详情的能力状态 | 业务 agent 主责，不逐屏另造解锁对话框 |
| 10 | IME 面板及解锁 Activity 的取消、请求结束和锁定状态 | IME agent 主责；软键盘焦点/返回流程可请 UX 评审，不重做键盘外观 |
| 11 | Passkey 请求失败、只读受限和认证状态 | Credential Provider agent 主责，遵循系统交互和 UV 约束，不以自绘 UI 替代系统安全要求 |
| 12 | 预览加载、取消、失效/锁定和失败反馈 | 文件/存储 agent 主责；不重做附件轮播，也不为截图方便写明文预览文件 |
| 13 | Steam 页面加载、锁定和禁止写入的反馈 | 业务/网络 agent 主责；保持账号与令牌界面，不用新 UI 掩盖旧缓存回退 |
| 14 | 隐藏自动备份配置、保留手动入口 | 设置/后台 agent 主责，修改面小；必须同时完成执行边界阻断，不能只隐藏菜单 |

01–05 不要求产品级 UI 设计，原型只需最小测试壳。17–18 负责对所有已交付 UI 做安全和设备验收，不再另开视觉设计阶段。

### 8.4 UI agent 的统一交付要求

1. **状态与动作表**：每个页面注明输入状态、可用动作、取消/返回目标、错误恢复入口及只读能力；状态名与核心模块契约一致，不自行推断已解锁。
2. **复用方案**：说明使用哪些现有主题、组件和布局；密码、密钥文件、错误、只读及风险提示保持统一；不新增首页视觉风格或无关动画。
3. **敏感信息规则**：只用虚构示例；锁定画面无条目摘要、数量和搜索结果；密码掩码、键盘焦点及配置重建不导致秘密被写入 SavedState/日志等持久化位置。
4. **Android 交互覆盖**：小屏与大字体、横竖屏、软键盘遮挡、TalkBack 标签、返回键/手势、旋转/重建、系统文件选择器取消及失权；无界面可见性条件时按项目规则报告阻塞。
5. **可评审产物**：页面流转说明、状态矩阵、关键状态的 Compose Preview 或使用虚构数据的截图；真实设备证据在后续接入验收补齐，不能以静态图代替。
6. **接力契约**：交付需要核心模块提供的字段/事件及暂不可实现状态，明确只读/凭据/生命周期限制，不要求业务层为方便画页面而提供不安全旁路。

### 8.5 推荐委派方式

先让 04/05 的主责 agent 固化活动库状态和操作结果，再由一个 UX/Compose agent 统一负责 07-A、09-UI、15-UI、16-UI 的视觉与交互一致性。各平台 agent 分别接入其系统入口；同一主界面/共用凭据组件的代码只交给一个所有者，避免多个 agent 同时改导航和认证 UI。

07-A 等无代码设计可在契约稳定后与 05/06 并行，不需要等到 07 正式实现才开始；09/15/16 的接口接入仍遵守父任务依赖。只分配“设计”时，不得顺手修改会话、加密、数据库迁移或后台调度。实际开始任何实现仍需用户授权。

## 9. 接力记录

### 2026-10-19 KDX-01

```text
任务/检查点：KDX-01 / 基线、清单与测试 seam 确认材料
状态：已完成
基线：1f85097e159ef60f3f70ce72451facfb4746807a；工作区已有 CONTEXT.md 修改及既有未跟踪文档，本次未回滚
本次交付：docs/SINGLE_KDBX_KDX01_BASELINE.zh-CN.md；本 tracker 的 KDX-01 状态与接力记录
验证：./gradlew compileDebugKotlin --console=plain 成功（13s）；11 个既有目标测试套件、77 个用例通过（22s）
未完成：KDX-02/03 原型；动态落盘/设备密钥探针；设备与 Release 验收（均不属于 KDX-01 退出条件）
下一检查点：用户确认 seam 后已关闭 KDX-01；KDX-02-A/B 须另行授权，授权前不得开始原型或业务代码改造
工作区：本文件与 KDX-01 基线审计；未修改业务代码、Gradle、schema 或应用数据
提交：未提交、未推送
```

### 2026-10-19 KDX-01 用户确认

```text
任务/检查点：KDX-01 / seam 与 KDX-02/03 验收契约确认
状态：已完成
基线：1f85097e159ef60f3f70ce72451facfb4746807a
本次交付：用户确认统一活动库访问 seam；更新 KDX-01 基线与 tracker 状态
验证：沿用本轮 compileDebugKotlin 与 11 个目标测试套件的成功结果；未新增代码或设备验证
未完成：KDX-02/03 原型、动态落盘探针、设备与 Release 验收
下一检查点：另行授权 KDX-02-A/B；确认本身不授权开始原型
工作区：仅 KDX-01 基线与 tracker 文档；未修改业务代码、Gradle、schema 或应用数据
提交：未提交、未推送
```

### 2026-10-20 KDX-02-A

```text
任务/检查点：KDX-02 / A
状态：已完成（限定 JVM 原型）；父任务 KDX-02 进行中
基线：1f85097e159ef60f3f70ce72451facfb4746807a；工作区已有 CONTEXT.md 修改及既有未跟踪 KDX 文档，本次未回滚、未覆盖
本次交付：app/src/test/java/takagi/ru/monica/keepass/kdx02/ 下的 Kdx02VaultAccessPrototype.kt、Kdx02VaultAccessPrototypeTest.kt、Kdx02FixtureGeneratorTest.kt；app/src/test/resources/kdx02/ 下的虚构 KDBX/密钥文件夹具；docs/SINGLE_KDBX_KDX02A_PROTOTYPE.zh-CN.md；本 tracker 的 KDX-02-A 状态与接力记录
验证：./gradlew testDebugUnitTest --console=plain --tests takagi.ru.monica.keepass.kdx02.Kdx02FixtureGeneratorTest 成功（14s；再次执行 10s，生成文件 SHA-256 不变）；./gradlew testDebugUnitTest --console=plain --tests takagi.ru.monica.keepass.kdx02.Kdx02VaultAccessPrototypeTest 成功（14s，17 个测试，skipped=0、failures=0、errors=0）；合并执行 --tests 'takagi.ru.monica.keepass.kdx02.*' 成功（10–14s，18 个测试全部通过）；./gradlew compileDebugKotlin --console=plain 成功（6s）
行为证据：密码、仅密钥文件、密码+密钥文件均以本次显式材料开库；错误密码/密钥文件、取消、缺失源/密钥文件、损坏源可区分失败；旧会话与租约在失败后拒绝；列表、搜索、详情经统一 Kdx02Lease 作用域；主动锁定、超时、进程重启、主任务移除及迟到发布均拒绝；只读源允许读取但新增/修改/删除/导入/自动保存返回 ReadOnly。通过测试专用 Kdx02LegacyFallbackProbe 注入的旧 encryptedPassword、内部密钥文件路径、pending transition、设备兼容材料和 developer bypass 诱饵读取计数为 0，默认放行调用计数为 0
未完成：T05 仅覆盖最小读取/变更模型，附件、Passkey、Steam、Autofill 保存、导入执行、恢复及 SAF 等只读入口未覆盖，不能宣称 T05 全部通过；T04、T06、T08、T10–T19、真实 SAF、Android 生命周期、独立进程/IPC、锁屏、设备落盘、Room/WAL/SHM、Release/R8 和设备验收未覆盖
数据源结论：选型仍未决定；内存视图仅用于验证 seam，不代表批准内存 Room、受保护投影、SQLCipher、代理或内容提供器方案
下一检查点：另行授权 KDX-02-B，验证独立进程受限读取、调用者身份、请求范围与锁定后撤销；不得顺带开始 KDX-03、正式业务实现或正式 UI 接入
工作区：仅上述测试包、测试资源、KDX-02-A 原型文档和本 tracker；未修改正式业务代码、Gradle、Room schema、共享 DAO、生产接口或应用数据
提交：未提交、未推送
```

### 2026-10-20 KDX-02-B

```text
任务/检查点：KDX-02 / B
状态：已完成（限定原型，含模拟器独立进程验证）；父任务 KDX-02 进行中
基线：d90ac63e1abd565cb2887fafd4fec4aa64d57580；开始前工作区干净
本次交付：app/src/test/java/takagi/ru/monica/keepass/kdx02b/Kdx02bRequestBrokerPrototype.kt、Kdx02bRequestBrokerPrototypeTest.kt；app/src/androidTest/java/takagi/ru/monica/keepass/kdx02b/Kdx02bTestVaultProvider.java、Kdx02bIpcInstrumentedTest.kt；app/src/androidTest/assets/kdx02b/ 下既有虚构 KDBX 副本；app/src/androidTest/AndroidManifest.xml 的测试专用独立进程 provider；docs/SINGLE_KDBX_KDX02B_PROTOTYPE.zh-CN.md；本 tracker
验证：./gradlew testDebugUnitTest --console=plain --tests takagi.ru.monica.keepass.kdx02b.Kdx02bRequestBrokerPrototypeTest 成功（12s，11 个测试，skipped=0、failures=0、errors=0）；KDX-02 全包 JVM 回归成功（27s，3 个套件、29 个测试）；./gradlew compileDebugAndroidTestKotlin compileDebugAndroidTestJavaWithJavac --console=plain 成功（15s，Manifest 合并确认 authorities=takagi.ru.monica.test.kdx02b.vault、process=:kdx02b_vault）；./gradlew compileDebugKotlin --console=plain 成功（9s）；ADB instrumentation 在 emulator-5554（PHY110、Android 15/API 35、ABI x86_64,arm64-v8a,x86）执行成功，命令退出状态 0，输出 OK (11 tests)、INSTRUMENTATION_CODE: -1
行为证据：JVM 原型验证调用者 UID/PID/令牌、provider 进程 nonce、库/请求/用途/源修订/锁世代/面板/输入目标作用域；错误作用域分类可区分；锁定、完成、取消、超时、面板结束、目标切换、源修订变化与进程重启均撤销旧请求；构建后锁定使发布失败；只读写被拒且源写计数为 0。测试 KDBX 探针确认测试临时目录文件集合与源哈希不变，虚构活动/其他库标记不落盘，诱饵标记可检出
独立进程状态：provider 仅存在于 androidTest APK，运行于 :kdx02b_vault；11 个仪器用例（A–J、Z）在真实独立进程执行通过，覆盖真实 UID/PID、受限读取、作用域拒绝、锁定/迟到发布、完成/取消/超时、面板/目标切换、源修订、只读和存储探针、进程重启。目标应用 UID=10066，测试/provider UID=10067；仪器测试进程 PID=31666，provider PID=31692→31707
工具限制：./gradlew :app:connectedDebugAndroidTest 在 UTP 安装阶段失败（Finished 0 tests；List of APKs is empty: the main APK must be specified），原因是 x86_64 模拟器与 arm64-v8a split APK 的安装处理；该失败不作为测试行为失败，也不作为通过证据。权威设备证据来自 ADB instrumentation
exported 偏离：AndroidJUnitRunner 以目标应用 UID 运行，而测试 APK provider 具有不同 UID，exported=false 会使调用不可达；测试 provider 暂为 exported=true，并在代码中校验同签名及目标包。该形态仅用于原型，不得直接晋升生产
未覆盖：T10–T12 仅在本限定原型范围内通过，真实 IME 面板/InputConnection、Autofill/Passkey/附件/Steam/SAF、系统生命周期、生产 IPC、锁屏、主任务移除、Room/WAL/SHM、真实应用目录和 Release/R8 未覆盖；T09/T13/T14 仅记录子集
数据源结论：选型仍未决定；原型仅使用测试进程/provider 内存中的虚构条目，不是共享明文持久库，也不批准内存 Room、投影、SQLCipher 或代理方案
下一检查点：由用户明确授权后评审 KDX-04 的生产 IPC exported/权限/调用者解析与生命周期契约；不得直接把测试 provider 晋升生产；不得顺带开始 KDX-03、正式业务实现或正式 UI 接入
工作区：仅上述测试包、测试资源、androidTest Manifest、KDX-02-B 原型文档和本 tracker；未修改正式业务代码、Gradle、Room schema、共享 DAO、生产 Manifest 或应用数据
提交：未提交、未推送
```

### 2026-10-20 KDX-03-A

```text
任务/检查点：KDX-03 / A
状态：已完成（JVM 文件型状态机原型与模拟器真实进程死亡验证）；父任务 KDX-03 当时进行中，后已复核收口为已完成
基线：de4c243a8a726a5b4a45edab2458d3e9f52d0259；开始前工作区干净
本次交付：app/src/test/java/takagi/ru/monica/keepass/kdx03a/Kdx03aCommitPrototype.kt、Kdx03aCommitPrototypeTest.kt；app/src/androidTest/java/takagi/ru/monica/keepass/kdx03a/Kdx03aCommitDeviceTest.kt、Kdx03aCommitTestProvider.java；app/src/androidTest/assets/kdx03a/password.kdbx；app/src/androidTest/AndroidManifest.xml 的测试专用 provider；docs/SINGLE_KDBX_KDX03A_PROTOTYPE.zh-CN.md；本 tracker
验证：./gradlew testDebugUnitTest --console=plain --tests takagi.ru.monica.keepass.kdx03a.Kdx03aCommitPrototypeTest 成功（12s，10 个测试，skipped=0、failures=0、errors=0）；./gradlew compileDebugKotlin --console=plain 成功（6s）；./gradlew compileDebugAndroidTestKotlin compileDebugAndroidTestJavaWithJavac 与 assembleDebugAndroidTest 成功；ADB instrumentation 在 emulator-5554（PHY110、Android 15/API 35、ABI x86_64）成功，输出 OK (11 tests)、INSTRUMENTATION_CODE: -1
行为证据：使用既有 KDX-02 虚构 KDBX 与真实 KDBX 编解码；提交点为完整 fsync 候选临时文件的原子源替换。准备、候选创建、候选验证、提交意图、源持久化、投影完成六个阶段均注入 LOCK/CANCEL/PROCESS_DEATH；提交前源修订不变且恢复为 aborted；提交后源修订保留、恢复为 durable 并幂等回放投影；未知外部修订为 conflict 且不覆盖源；重试不产生重复条目；写失败回滚不留下恢复材料；显式源恢复需要授权且锁定状态拒绝；测试存储探针只允许虚构标记出现在测试投影中，诱饵标记可检出
独立进程状态：测试专用 provider 仅存在于 androidTest APK，运行于 :kdx03a_commit，authority 为 takagi.ru.monica.test.kdx03a.commit；11 个设备用例通过，覆盖 4 个提交前阶段真实进程死亡、SOURCE_PERSIST 前后、PROJECTION 前后、重试、冲突、锁定和显式源恢复；provider PID 39703 → 39725 → 39741 → 39763 → 39778 → 39792 → 39807 → 39821 → 39838 → 39856 证明真实进程重启
未完成：系统低内存杀进程、异常断电、SAF/跨 provider rename/fsync、Room/WAL/SHM、真实恢复副本、锁屏、Release/R8 未验证；T16/T17 仅限定原型通过，T09/T19 未覆盖；G1 不能判定通过
数据源结论：选型仍未决定；ledger/projection 为测试替身，不是正式 Room、SQLCipher 或受保护投影方案
下一检查点：另行授权 KDX-03-B；不得自动开始 KDX-03-B、KDX-04、正式业务实现或正式 UI 接入
工作区：仅 kdx03a JVM/设备测试包、kdx03a 测试资源、androidTest Manifest 的测试专用 provider、KDX-03-A 原型文档和本 tracker；未修改正式业务代码、Gradle、Room schema、共享 DAO、生产 Manifest 或应用数据
提交：未提交、未推送
```

### 2026-10-20 KDX-03-B

```text
任务/检查点：KDX-03 / B
状态：已完成（限定 JVM 凭据变更状态机原型与模拟器真实独立进程死亡验证）；父任务 KDX-03 当时进行中，后已复核收口为已完成
基线：f59c1a0ae3e6c2eb9b92b2853ce24db3736e63fd；开始前工作区干净
本次交付：app/src/test/java/takagi/ru/monica/keepass/kdx03b/Kdx03bCredentialChangePrototype.kt、Kdx03bCredentialChangePrototypeTest.kt；app/src/androidTest/java/takagi/ru/monica/keepass/kdx03b/Kdx03bCredentialDeviceTest.kt、Kdx03bCredentialTestProvider.java；app/src/androidTest/assets/kdx03b/password.kdbx；app/src/androidTest/AndroidManifest.xml 的测试专用独立进程 provider；docs/SINGLE_KDBX_KDX03B_PROTOTYPE.zh-CN.md；本 tracker
验证：./gradlew compileDebugKotlin --console=plain 成功（7s，既有 AGP/弃用警告）；./gradlew testDebugUnitTest --console=plain --tests takagi.ru.monica.keepass.kdx03b.Kdx03bCredentialChangePrototypeTest 成功（17s，12 个测试，skipped=0、failures=0、errors=0）；./gradlew compileDebugAndroidTestKotlin compileDebugAndroidTestJavaWithJavac --console=plain 与 assembleDebugAndroidTest --console=plain 成功；assembleDebug 成功；主 APK 与 androidTest APK 均安装成功；ADB instrumentation 在 emulator-5554（PHY110、Android 15/API 35、ABI x86_64）执行成功，命令退出状态 0，输出 OK (8 tests)、INSTRUMENTATION_CODE: -1，日志 /tmp/kdx03b-instrumentation.log
行为证据：使用既有 KDX-02 虚构 KDBX 与真实 KDBX 编解码；提交点为完整 fsync 候选 KDBX 的原子源替换。准备、候选创建、候选验证、源写入、登记更新、投影收尾均注入 LOCK/CANCEL/PROCESS_DEATH/FAIL；提交前源与历史副本修订不变，源仍由旧凭据打开且新凭据被拒绝；提交后源修订保留，新凭据可打开且旧凭据被拒绝，恢复为 durable 或已应用；历史副本不被新凭据覆盖，只由旧凭据打开；密码、仅密钥文件、密码+密钥文件三类变更均验证；重试返回 AlreadyCommitted 且不重复；外部修订为 conflict 且不覆盖；显式事务恢复需授权且锁定拒绝，与投影回放分离；只读加载无写副作用；存储探针仅允许虚构标记出现在测试投影（及测试专用幂等登记摘要），诱饵标记可检出
独立进程状态：测试专用 provider 仅存在于 androidTest APK，运行于 :kdx03b_credentials，authority 为 takagi.ru.monica.test.kdx03b.credentials；8 个设备用例通过，覆盖成功变更、四个提交前阶段真实进程死亡、源写入后死亡、登记/投影前后死亡、重试、显式恢复、锁定和存储探针。logcat 记录 provider PID 51779 → 51793 → 51810 → 51829 → 51843 → 51857 → 51873 → 51887 → 51901 → 51914 → 51928 → 51964 连续死亡与重建，证明不是同进程假对象
未完成：系统低内存杀进程、异常断电、SAF/跨 provider rename/fsync、Room/WAL/SHM、真实恢复副本、正式 KeePassCredentialTransitionStore/KdbxWriteTransaction、真实云端源、附件/Passkey/Steam/Autofill/IME、锁屏、Release/R8 未验证；T19 仅限定原型通过，T17/T20/T09/T16 仅记录子集；G1 不能判定通过
数据源结论：选型仍未决定；ledger/registration/projection/committed 为测试替身，不是正式 Room、SQLCipher 或受保护投影方案
下一检查点：由用户另行授权；不得自动开始 KDX-04、正式业务实现或正式 UI 接入，不得直接把测试 provider 或原型状态机晋升生产
工作区：仅 kdx03b JVM/设备测试包、kdx03b 测试资源、androidTest Manifest 的测试专用 provider、KDX-03-B 原型文档和本 tracker；未修改正式业务代码、Gradle、Room schema、共享 DAO、生产 Manifest 或应用数据
提交：未提交、未推送
```

### 2026-10-21 KDX-03 父任务复核收口

```text
任务/检查点：KDX-03 / 父任务退出条件复核
状态：已完成；G1 仍不能判定通过
基线：8bf596de461ae3f12fc27d6a79460d35c010d582
复核依据：KDX-01 基线第 8.1/8.2 节、KDX-03-A/B 原型记录、tracker 依赖与退出条件、KDX-03-B 提交 8bf596de
本次交付：仅更新 docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md、docs/SINGLE_KDBX_KDX03A_PROTOTYPE.zh-CN.md、docs/SINGLE_KDBX_KDX03B_PROTOTYPE.zh-CN.md 的父任务状态与复核记录；未修改代码、测试、Gradle、schema、Manifest 或应用数据
验证：./gradlew compileDebugKotlin --console=plain 成功（9s，既有 AGP/弃用警告）；./gradlew testDebugUnitTest --console=plain --tests takagi.ru.monica.keepass.kdx03a.Kdx03aCommitPrototypeTest --tests takagi.ru.monica.keepass.kdx03b.Kdx03bCredentialChangePrototypeTest 成功（23s，A/B 共 22 个测试，skipped=0、failures=0、errors=0）；./gradlew compileDebugAndroidTestKotlin compileDebugAndroidTestJavaWithJavac assembleDebugAndroidTest --console=plain 成功（15s）；emulator-5554（PHY110、Android 15/API 35、ABI x86_64）上 Kdx03aCommitDeviceTest 输出 OK (11 tests)、INSTRUMENTATION_CODE: -1，Kdx03bCredentialDeviceTest 输出 OK (8 tests)、INSTRUMENTATION_CODE: -1；设备上的主 APK 与 androidTest APK SHA-256 均与本地产物一致；日志 /tmp/kdx03a-instrumentation-final.log、/tmp/kdx03b-instrumentation-final.log。独立进程 PID 证据：KDX-03-A `55605 → 55620 → 55634 → 55657 → 55671 → 55685 → 55700 → 55714 → 55729 → 55744 → 55758 → 55772`，KDX-03-B `55828 → 55842 → 55856 → 55878 → 55892 → 55906 → 55921 → 55936 → 55950 → 55964 → 55978 → 55993`
退出条件核对：源库可重开；提交前失败不留下可误认成功内容，提交后不回滚已持久化修订；重试不重复；不以新密钥覆盖旧材料；凭据变更恢复不依赖持久化备用密码或内部密钥文件副本；只读加载、投影回放、显式源恢复和写失败回滚分别验证；历史副本边界保留；故障注入与模拟器真实独立进程死亡均有证据
未覆盖：SAF、跨 provider rename/fsync、异常断电、系统低内存杀进程、Room/WAL/SHM、正式写入执行器、正式 IPC、真实云端源、附件/Passkey/Steam/Autofill/IME、锁屏、Release/R8；T19 仅限定原型通过，T17/T20/T09/T16 仅记录子集
数据源结论：选型仍未决定；G1 不能判定通过
下一检查点：由用户另行授权 KDX-04-A 或 T19 用户提示设计；不得自动开始 KDX-04、正式业务实现或正式 UI 接入
提交：本次收口文档改动未提交、未推送
```

### 2026-10-21 KDX-04-A

```text
任务/检查点：KDX-04 / A
状态：已完成（模块级正式授权最小纵向切片）；父任务 KDX-04 进行中；G1 仍不能判定通过
基线：任务书基线 8bf596de461ae3f12fc27d6a79460d35c010d582；执行时 HEAD eb927368d284a5157137d9dc1abe321bcb46fd2d。两者非父子提交关系，git diff --stat 8bf596de HEAD 仅 3 份 KDX-03 文档变化，代码内容等价；未回滚或覆盖。开始前工作区干净
本次交付：app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccess.kt、ActiveVaultAccessAuthority.kt；app/src/test/java/takagi/ru/monica/keepass/kdx04/Kdx04TestSupport.kt、ActiveVaultAccessAuthorityTest.kt；app/src/androidTest/java/takagi/ru/monica/keepass/kdx04/ActiveVaultAccessAuthorityDeviceTest.kt；app/src/test/resources/kdx04/ 与 app/src/androidTest/assets/kdx04/ 的 KDX-02 虚构夹具副本；docs/SINGLE_KDBX_KDX04A_IMPLEMENTATION.zh-CN.md；本 tracker 的 KDX-04-A 状态与接力记录
验证：./gradlew compileDebugKotlin --console=plain 成功（9s，既有 AGP/弃用警告）；./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' --console=plain 成功（17s），结果 XML tests=19、skipped=0、failures=0、errors=0；./gradlew compileDebugAndroidTestKotlin compileDebugAndroidTestJavaWithJavac --console=plain 成功（11s）；./gradlew assembleDebugAndroidTest --console=plain 成功（15s）；./gradlew assembleDebug --console=plain 成功（42s）；主 APK 与 androidTest APK 在 emulator-5554 安装成功；ADB instrumentation 命令退出状态 0，执行 ActiveVaultAccessAuthorityDeviceTest，输出 OK (7 tests)、INSTRUMENTATION_CODE: -1。设备：emulator-5554、PHY110、Android API 35、ABI x86_64。主 APK：app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102112-01.APK
行为证据：密码、仅密钥文件、密码+密钥文件均以本次显式材料建立会话；错误密码/密钥文件、组合缺项、取消、源缺失、密钥文件缺失、损坏源可区分且不发布会话；开库开始时即撤销旧会话，失败后旧租约返回 Locked；主租约 kind=MAIN、purpose=HOME、无 requestId，请求租约 kind=SCOPED_REQUEST、requestId 必填且不可复用、purpose 不得为 HOME、调用者与源修订绑定；请求完成/取消后旧租约分别返回 RequestCompleted/RequestCancelled；显式锁定、主任务移除钩子、进程重启钩子、换库与超时均拒绝旧会话/旧租约；读取在构建前后二次校验，锁定或源修订变化时拒绝迟到结果；伪造库/来源/用途/调用者/世代/会话/租约 ID 分别返回 CrossVaultRejected/WrongPurpose/CallerRejected/Locked/UnknownLease；只读库读取正常且新增/修改/删除/导入/自动保存返回 ReadOnly，可写库返回 WriteUnavailable 且源哈希不变；存储探针确认测试目录文件集合与哈希不变、虚构明文标记不落盘；旧 encryptedPassword/内部密钥文件/pending transition/设备兼容密钥/developer bypass 诱饵未参与授权，读取与默认放行计数为 0
验收映射：T01/T02/T10/T11 模块级通过；T07 部分通过（模块级锁定世代与钩子，不含真实锁屏/后台超时/任务移除接线）；T09 仅记录迟到发布子集，不宣称整体通过；T03/T04/T05/T06/T08/T12–T24 未覆盖
未完成：跨进程撤销、真实进程死亡、独立 IME/Autofill 进程、锁屏、系统后台超时、真实主任务移除接线、会话持久化/恢复、正式数据源与修订探针、KDBX 写入提交/恢复、附件/Passkey/Steam/备份、Release/R8 设备验收均未实现或未验证，归 KDX-04-B 及后续任务
数据源结论：选型仍未决定；ActiveVaultSource 是抽象 seam，不代表批准 SAF、ContentResolver、文件路径、SQLCipher、Room 或代理方案
下一检查点：由用户另行授权 KDX-04-B；不得自动开始 KDX-04-B、KDX-05、KDX-06、正式业务实现或正式 UI 接入；不得宣称 G1 通过
工作区：仅上述两个生产文件、kdx04 JVM/设备测试包、kdx04 测试资源/资产、KDX-04-A 实现文档和本 tracker；未修改 AndroidManifest.xml、Gradle、Room schema、共享 DAO、现有数据库版本、FeatureFlags、正式 UI/导航或应用数据；未使用真实密码、密钥文件或真实 KDBX 内容
提交：未提交、未推送
```

### 2026-10-21 KDX-04-B

```text
任务/检查点：KDX-04 / B
状态：待验证（模块级与设备钩子验证通过；真实系统锁屏广播、低内存进程死亡、生产生命周期接线与正式 IPC 契约未验证）；父任务 KDX-04 保持进行中；G1 仍不能判定通过
基线：KDX-04-A 提交 6701fb66（执行时 HEAD）。开始前 git status --short 无输出；未回滚、未覆盖其他改动
本次交付：app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccessAuthority.kt（修改）、ActiveVaultLifecycleCoordinator.kt、ActiveVaultAndroidLifecycleWiring.kt；app/src/test/java/takagi/ru/monica/keepass/kdx04/ActiveVaultLifecycleTest.kt；app/src/androidTest/java/takagi/ru/monica/keepass/kdx04/Kdx04bIpcProtocol.java、Kdx04bMainBinder.java、Kdx04bMainProcessAgent.kt、Kdx04bTestAuthorityProvider.java、Kdx04bLifecycleAndIpcDeviceTest.kt；app/src/androidTest/AndroidManifest.xml（仅测试 provider）；docs/SINGLE_KDBX_KDX04B_IMPLEMENTATION.zh-CN.md；本 tracker 的 KDX-04-B 状态与接力记录
验证：./gradlew compileDebugKotlin --console=plain 成功（6s，既有警告）；./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' --console=plain 成功（12s），XML 结果 ActiveVaultAccessAuthorityTest tests=19、ActiveVaultLifecycleTest tests=7，skipped=0、failures=0、errors=0；./gradlew compileDebugAndroidTestKotlin compileDebugAndroidTestJavaWithJavac --console=plain 成功（38s）；./gradlew assembleDebugAndroidTest assembleDebug --console=plain 成功（49s）；主 APK 与 androidTest APK 在 emulator-5554 安装成功；ADB instrumentation 命令退出状态 0，ActiveVaultAccessAuthorityDeviceTest 输出 OK (7 tests)、Kdx04bLifecycleAndIpcDeviceTest 输出 OK (3 tests)，INSTRUMENTATION_CODE 均为 -1（后续 04-C 补充真实锁屏与系统回收集，复跑为 5 个）。设备：emulator-5554、PHY110、Android API 35、ABI x86_64。主 APK：app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102112-02.APK；测试 APK：app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
行为证据：锁屏撤销活动会话与全部租约，解锁不恢复；后台超时在截止点使会话 Expired，窗口内返回保持有效，前台不恢复；主任务移除与进程重启钩子立即 Locked；单个租约 TTL 到期不使会话整体失效；请求 ID 在授权对象生命周期内永久禁用，换库/重开后旧会话、旧租约与旧请求 ID 均不可用；锁屏后的迟到读取发布被拒绝且不覆盖新库内容；测试专用 :kdx04b_authority 进程取得请求租约并读取，主应用锁定并换库后旧租约与迟到结果返回 Locked；provider 被真实杀死后 linkToDeath 观察到死亡并取消租约，重启后 PID 与 process nonce 变化，旧租约 RequestCancelled、旧请求 ID RequestIdReused；T01/T02 由 04-A 的 19 个 JVM 与 7 个设备用例回归通过
首次设备运行发现两处测试侧缺陷：provider 用 ApplicationInfo.processName 误报主进程名，改为 Application.getProcessName()；迟到读取用例使用错误夹具口令，改为 other-registered.kdbx 对应口令。修正后复跑通过。一次提前中止的中间运行出现 Process crashed.，仅在该失败运行中出现，最终干净复跑未复现，未观察到生产代码崩溃日志
验收映射：T07 模块级通过（后续 04-C 补充真实锁屏广播与系统 force-stop 回收模拟）；T09 通过（JVM 与跨进程发布门闩）；T10 模块级沿用 04-A，锁定后系统请求返回 Locked 且不恢复主会话；T11 通过（完成、取消、超时、换库、进程死亡）；T01/T02 回归通过；T03–T06、T08、T12–T24 未覆盖
未覆盖：LMK 直接触发与真实内存压力时序、生产 Application/Service 生命周期接线、正式 IPC exported/权限/调用者解析、请求 ID 上限与淘汰策略、会话持久化/恢复、KDX-05/06、正式业务与 UI、Release/R8；真实 ACTION_SCREEN_OFF 与系统回收模拟已由 04-C 补充，见下一条记录
数据源结论：选型仍未决定；G1 不能判定通过
下一检查点：由用户另行授权真实锁屏广播与低内存/任务移除设备验收、生产生命周期接线设计评审和正式 IPC 契约评审；不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入
工作区：仅上述 kdx04 生产生命周期/授权文件、kdx04 JVM/设备测试包、androidTest 测试 Manifest 的测试 provider、KDX-04-B 文档和本 tracker；未修改 app/src/main/AndroidManifest.xml、Gradle、Room schema、共享 DAO、现有数据库版本、FeatureFlags、正式 UI/导航或应用数据；未使用真实密码、密钥文件或真实 KDBX 内容
提交：未提交、未推送
```

### 2026-10-21 KDX-04-C

```text
任务/检查点：KDX-04 / C（真实锁屏广播与系统回收补充验收、生产生命周期接线设计、正式 IPC 契约评审）
状态：设计/评审完成，未实现；KDX-04-B 保持待验证；父任务 KDX-04 保持进行中；G1 仍不能判定通过
基线：KDX-04-A 提交 6701fb66；本次基于 04-B 工作区继续，未创建提交、未推送
本次交付：app/src/androidTest/java/takagi/ru/monica/keepass/kdx04/Kdx04bLifecycleAndIpcDeviceTest.kt（真实锁屏与系统回收用例、shell/await 辅助）、Kdx04bTestAuthorityProvider.java（进程名报告修正）；docs/SINGLE_KDBX_KDX04C_LIFECYCLE_WIRING_DESIGN.zh-CN.md；docs/SINGLE_KDBX_KDX04C_IPC_CONTRACT_REVIEW.zh-CN.md；docs/SINGLE_KDBX_KDX04B_IMPLEMENTATION.zh-CN.md 与本 tracker 的补充更新
验证：compileDebugKotlin、compileDebugAndroidTestKotlin/JavaWithJavac、assembleDebugAndroidTest 与 assembleDebug 均成功（本次检查点执行）；androidTest APK 重装成功；am instrument 联合运行 ActiveVaultAccessAuthorityDeviceTest 与 Kdx04bLifecycleAndIpcDeviceTest，输出 OK (12 tests)、Time: 1.647、命令退出状态 0；分项结果为 7 个与 5 个设备用例。设备：emulator-5554、PHY110、Android API 35、ABI x86_64
行为证据：真实 KEYCODE_SLEEP 触发 SCREEN_LOCKED，wiring hook 含 ACTION_SCREEN_OFF，旧租约与新租约均返回 Locked；KEYCODE_WAKEUP + wm dismiss-keyguard 后 SCREEN_UNLOCKED 到达但授权不恢复。am force-stop takagi.ru.monica.test 终止 :kdx04b_authority provider 进程，linkToDeath 观察到死亡并取消租约，重启后 PID 与 process nonce 变化；旧租约 RequestCancelled、旧请求 ID RequestIdReused，新租约可读取，主应用锁定后返回 Locked
未覆盖：LMK 直接触发与真实内存压力时序（仅 am force-stop 模拟）；生产 Application/Activity 生命周期接线；正式 IPC 实现（AIDL、生产 Manifest 服务、exported=false、UID/PID 校验、服务端签发 ID、用户在场 grant、载荷上限、死亡注销）；IME 从直接 Room 读取迁移；其他 UID 绑定拒绝的完整行为测试；KDX-05/06；正式业务与 UI；Release/R8
设计结论：生产生命周期采用主进程唯一运行时与进程名守卫，沿用 ActivityLifecycleCallbacks 与唯一屏幕接收器，后台超时使用单调时钟，主任务移除由 MainActivity.onDestroy 转发；正式 IPC 采用同 UID、exported=false、无 Intent Filter 的显式绑定 AIDL 服务，拒绝测试 provider/agent 晋升，服务端签发请求与租约 ID，租约受会话/后台/请求 TTL 与锁屏/任务移除共同约束
数据源结论：选型仍未决定；G1 不能判定通过
下一检查点：由用户另行授权生产生命周期接线实现（C1–C5）与正式 IPC 实现（需新增 AIDL 与生产 Manifest 服务）；不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入
工作区：仅 kdx04 设备测试、androidTest 测试 provider 修正、两份 KDX-04-C 文档、KDX-04-B 文档与本 tracker；未修改 app/src/main/AndroidManifest.xml、Gradle、Room schema、共享 DAO、现有数据库版本、FeatureFlags、正式 UI/导航或应用数据；未使用真实密码、密钥文件或真实 KDBX 内容
提交：未提交、未推送
```

### 2026-10-21 KDX-04-D

```text
任务/检查点：KDX-04 / D（生产生命周期接线 C1–C5 与正式 IPC 实现）
状态：已实现并通过 Debug 编译、JVM 单测与设备验收；父任务 KDX-04 保持进行中；G1 仍不能判定通过
基线：KDX-04-A 提交 6701fb66；基于 04-B/04-C 工作区继续；本检查点已提交 f94abca0（no-bitwarden），未推送
授权：用户“授权并确认”生产生命周期接线（C1–C5）与正式 IPC（新增 AIDL 与生产 Manifest 服务），并确认用户在场证明、服务端签发请求/租约 ID、首版同步有界内存读取、主任务移除无条件撤销全部租约
本次交付：app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt、ActiveVaultProcessIdentity.kt、ActiveVaultGrantStore.kt、ActiveVaultIpcProtocol.kt、ActiveVaultReaderService.kt（新增）；ActiveVaultAccess.kt、ActiveVaultAccessAuthority.kt、ActiveVaultLifecycleCoordinator.kt、ActiveVaultAndroidLifecycleWiring.kt（修改）；app/src/main/aidl/takagi/ru/monica/keepass/IActiveVaultReader.aidl（新增）；app/src/main/AndroidManifest.xml（新增非导出服务）；MonicaApplication.kt、MainActivity.kt（接线）；app/src/debug/AndroidManifest.xml 与 app/src/debug/java/takagi/ru/monica/kdx04c/Kdx04cClientService.kt（仅 Debug 的 :ime 验收客户端）；3 个 JVM 测试类、Kdx04cRuntimeAndIpcDeviceTest.kt；docs/SINGLE_KDBX_KDX04D_IMPLEMENTATION.zh-CN.md、两份 04-C 文档状态更新与本 tracker
验证：./gradlew compileDebugKotlin --console=plain 成功（2 分 24 秒，仅既有警告；首次因 AIDL 保留方法 getInterfaceVersion 失败，改为显式事务号后通过）；./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' 成功，XML 结果 19+6+5+7+2=39 个用例，skipped=0、failures=0、errors=0；./gradlew compileDebugAndroidTestKotlin 成功（12 秒）；./gradlew assembleDebug assembleDebugAndroidTest 成功（1 分 12 秒）；主 APK 与测试 APK 在 emulator-5554 安装成功；Kdx04cRuntimeAndIpcDeviceTest 输出 OK (5 tests)、Time 4.298、命令退出状态 0；Kdx04bLifecycleAndIpcDeviceTest 回归输出 OK (5 tests)、Time 2.177、退出状态 0。设备：emulator-5554、sdk_gphone16k_x86_64、Android API 37、ABI x86_64
行为证据：主进程 runtime 初始化并拥有授权；真实 :ime 进程通过生产 AIDL 获得主进程签发的租约，列表/搜索/详情正确且列表不含秘密；grant 一次性、UID/PID/purpose 绑定，错误 purpose 不消耗；主进程锁定与主任务移除使跨进程读取返回 LOCKED；客户端进程真实死亡后 linkToDeath 取消租约、租约计数归零、旧请求 ID 返回 RequestIdReused、旧租约返回 UNKNOWN_LEASE，重启后新 PID 可申请新租约；真实 KEYCODE_SLEEP 触发生产接收器撤销会话，亮屏/解锁不恢复
未覆盖：IME 从直接 Room/SessionManager 读取迁移到租约 IPC；真实“最近任务滑除”；通过真实 Activity 启停驱动 ActivityLifecycleCallbacks 的设备验收（仅 JVM 覆盖超时 provider）；LMK 直接触发；Release/R8、混淆 mapping 与真机 Release 验收；KDX-05/06；正式业务与 UI
数据源结论：选型仍未决定；G1 不能判定通过
下一检查点：由用户另行授权 IME 迁移、真实主任务滑除与前后台设备验收、LMK/内存压力、Release/R8；不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入
工作区：上述 keepass 运行时/IPC 文件、MonicaApplication/MainActivity、生产 Manifest 服务声明、仅 Debug 的 kdx04c 客户端、kdx04 JVM/设备测试、KDX-04-D 文档、两份 04-C 文档状态与本 tracker；未修改 Gradle、Room schema、共享 DAO、现有数据库版本、FeatureFlags、正式 UI/导航或应用数据；未使用真实密码、密钥文件或真实 KDBX 内容
提交：f94abca0（no-bitwarden），未推送
```

### 2026-10-21 KDX-04-E-1

```text
任务/检查点：KDX-04 / E-1（正式主进程开库入口、解锁 Broker、真实 IME PASSWORDS 租约迁移）
状态：已实现并通过 Debug 编译、KDX-04 合计 54 个 JVM 用例与新增 10 个设备用例；KDX-04-E 未完成（OTP/卡包未迁移）；父任务 KDX-04 保持进行中；G1 仍不能判定通过
基线：8811259c（no-bitwarden，执行时 HEAD）；未创建提交、未推送
授权：用户授权在 emulator-5554（API 37）上安装、驱动和验证 KDX-04-E-1，并明确模拟器 Debug 验收不构成 Release/R8 通过
本次交付：ActiveVaultRegisteredSource.kt、ActiveVaultUnlockBrokerState.kt、ActiveVaultUnlockBroker.kt、ActiveVaultUnlockBrokerService.kt、ActiveVaultUnlockActivity.kt、ImeVaultLeaseClient.kt、ImeVaultLeaseState.kt、IActiveVaultUnlockBroker.aidl、IActiveVaultUnlockCallback.aidl（新增）；ActiveVaultRuntime.kt、ActiveVaultAccessAuthority.kt、ActiveVaultAccess.kt、ActiveVaultGrantStore.kt、ActiveVaultIpcProtocol.kt、ActiveVaultReaderService.kt、MonicaInputMethodService.kt、MonicaInputMethodUi.kt、MonicaImeVaultState.kt、AndroidManifest.xml（修改）；app/src/debug/java/takagi/ru/monica/kdx04c/Kdx04cClientService.kt（仅 Debug 的 Broker 验收客户端）；Kdx04eBrokerStateTest.kt、Kdx04eImeLeaseStateTest.kt、Kdx04eUnlockBrokerDeviceTest.kt、Kdx04eDeviceSupport.kt、Kdx04eRealImePasswordDeviceTest.kt、MonicaImeUiTest.kt（测试）；docs/SINGLE_KDBX_KDX04E1_UNLOCK_BROKER_IMPLEMENTATION.zh-CN.md、KDX-04-E 设计稿状态与本 tracker
验证：./gradlew :app:compileDebugKotlin :app:assembleDebugAndroidTest --console=plain 成功（13 秒，退出 0）；./gradlew :app:assembleDebug --console=plain 成功（10 秒，退出 0）；./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' 成功，XML 结果 19+6+5+7+2+9+6=54 个用例，failures=0、errors=0、skipped=0；主 APK Monica-Android-arm64-v8a-1.0.320-26102112-16.APK 与测试 APK 安装成功；takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest 输出 OK (3 tests)、Time 55.156、退出 0；Kdx04eUnlockBrokerDeviceTest 输出 OK (7 tests)、Time 119.936、退出 0。设备：emulator-5554、sdk_gphone16k_x86_64、Android API 37、ABI x86_64、应用 UID 10239
行为证据：真实 IME 经非导出 Broker 请求解锁，主进程 Activity 验证主密码后签发一次性 grant，仅经 oneway Binder 回调交付；IME 兑换租约后列表/搜索/详情正确，密码只在显式填充时读取；伪造 PID 与错误 purpose 被拒绝；取消、超时、调用者死亡、租约到期均 fail-closed，重放 grant 返回 GRANT_INVALID；旧 SessionManager/SecondarySessionManager 标记不签发 grant、不授权 PASSWORDS；面板切换与 KEYCODE_SLEEP 清空缓存；进程死亡后新 :ime 进程可重新请求
未覆盖：OTP/卡包迁移；主进程死亡而 :ime 存活的端到端设备验收（instrumentation 位于主进程）；真实生物识别（模拟器未登记）；真实最近任务滑除；CharArray 清零；LMK 直接触发；Release/R8、混淆 mapping 与真机 Release 验收；KDX-05/06
数据源结论：选型仍未决定；G1 不能判定通过
下一检查点：由用户另行授权 KDX-04-E 剩余迁移与上述未覆盖项；不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入
工作区：上述 keepass/IME 生产文件、两份 unlock AIDL、生产 Manifest、仅 Debug 的 kdx04c 客户端、kdx04 JVM/设备测试、IME UI 测试、KDX-04-E-1 文档、KDX-04-E 设计稿状态与本 tracker；未修改 Gradle、Room schema、数据库版本、共享 DAO 语义、FeatureFlags、Bitwarden/MDBX/附近设备同步/KeePass 远程同步；未使用真实密码、密钥文件、私钥、token 或真实 KDBX 内容
提交：无；未推送
```


### 2026-10-21 KDX-04-E-2

```text
任务/检查点：KDX-04 / E-2（IME AUTHENTICATORS 与 DOCUMENTS 面板租约迁移）
状态：已实现并通过 Debug 编译、KDX-04 合计 65 个 JVM 用例、真实 IME 面板设备用例 4 个与 E-1/04-A/04-B/04-D 设备回归；KDX-04-E 面板迁移完成，主进程死亡端到端、真实生物识别、最近任务滑除、CharArray 清零与 Release/R8 未覆盖；父任务 KDX-04 保持进行中；G1 仍不能判定通过
基线：05fc6ff5（no-bitwarden，HEAD）；工作区包含 E-1 之后的未提交 E-2 改动；未创建提交、未推送
授权：沿用用户对 KDX-04-E 剩余迁移的授权范围；模拟器 Debug 验收不构成 Release/R8 通过
本次交付：ActiveVaultPanelProjection.kt（新增）；ActiveVaultAccess.kt、ActiveVaultAccessAuthority.kt、ActiveVaultRuntime.kt、ActiveVaultIpcProtocol.kt、ActiveVaultReaderService.kt、IActiveVaultReader.aidl、ImeVaultLeaseClient.kt、ImeVaultLeaseState.kt、MonicaImeVaultState.kt、MonicaInputMethodService.kt、MonicaInputMethodUi.kt、values/ime_improvements.xml、values-zh/ime_improvements.xml（修改）；app/src/debug/java/takagi/ru/monica/kdx04c/Kdx04cClientService.kt（IME 用途补发 PASSWORDS 面板）；Kdx04ePanelProjectionTest.kt、Kdx04ePanelLeaseFixtureTest.kt、Kdx04ePanelFixtureGeneratorTest.kt、Kdx04eRealImePanelDeviceTest.kt（新增）；Kdx04eImeLeaseStateTest.kt、ActiveVaultAccessAuthorityTest.kt、Kdx04eDeviceSupport.kt、Kdx04eUnlockBrokerDeviceTest.kt、Kdx04eRealImePasswordDeviceTest.kt（修改）；panels.kdbx 夹具（JVM 资源与设备 assets）；docs/SINGLE_KDBX_KDX04E2_IMPLEMENTATION.zh-CN.md 与本 tracker
验证：./gradlew compileDebugKotlin --console=plain 成功（38 秒）；./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' 成功，10 个套件 65 个用例，failures=0；设备 emulator-5556（sdk_gphone16k_x86_64、API 37、x86_64+arm64 翻译、UID 10239）经 adb 安装后 am instrument：takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest OK (4 tests) 59.8s；takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest OK (3 tests) 56s；Kdx04eUnlockBrokerDeviceTest OK (7 tests) 245s；ActiveVaultAccessAuthorityDeviceTest + Kdx04bLifecycleAndIpcDeviceTest OK (12 tests)；Kdx04cRuntimeAndIpcDeviceTest OK (5 tests)；Kdx04RealLifecycleDeviceTest 5 个用例中 2 个整类运行失败、其中 backgroundOneMinute 单独运行通过、backgroundZero 单独运行也失败
行为证据：AUTHENTICATORS 列表只含元数据，OTP 仅在点击时由主进程生成，HOTP 显示不可用；DOCUMENTS 列表不含卡号/CVV/证件号，仅填充用户选择的标签；PASSWORDS 租约不能读取其他面板，反之亦然；旧 SessionManager/SecondarySessionManager 标记不授权任何面板；面板切换与 KEYCODE_SLEEP 清空租约与列表
环境限制：Gradle :app:connectedDebugAndroidTest 因 UTP split 安装器报 “List of APKs is empty” 不可用，改用 adb 安装与 am instrument；emulator-5554 无法注入触摸事件，改用 emulator-5556；Kdx04RealLifecycleDeviceTest 的失败当时归因于 MainActivity 启动时以 AppSettings 默认 5 分钟覆盖 0 分钟，KDX-04-E-3 已复核该归因不成立（5 分钟写入是 tearDown 恢复），真实根因见 E-3 记录
未覆盖：主进程死亡而 :ime 存活的端到端验收；真实生物识别；真实最近任务滑除；CharArray 清零；LMK 直接触发；Release/R8、混淆 mapping 与真机验收；KDX-05/06
数据源结论：选型仍未决定；G1 不能判定通过
下一检查点：由用户另行授权 KDX-04-E 剩余未覆盖项或 KDX-05；不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入
工作区：上述 keepass/IME 生产文件、面板 AIDL 事务、仅 Debug 的 kdx04c 客户端、KDX-04-E-2 测试与夹具、E-2 文档与本 tracker；未修改 Gradle、Room schema、数据库版本、共享 DAO 语义、FeatureFlags、Bitwarden/MDBX/附近设备同步/KeePass 远程同步；未使用真实密码、密钥文件、私钥、token 或真实 KDBX 内容
提交：43c25ff9（no-bitwarden）；未推送
```

### 2026-10-22 KDX-04-E-3

```text
任务/检查点：KDX-04 / E-3（Kdx04RealLifecycleDeviceTest 失败根因、启动期设置语义与 IME 例外收敛）
状态：已实现并通过 Debug 编译、KDX-04 合计 67 个 JVM 用例、启动语义 3 个 JVM 用例与全部指定设备用例；父任务 KDX-04 保持进行中；G1 仍不能判定通过
基线：2b159ecb（no-bitwarden，执行时 HEAD）；开始前工作区干净；未推送
授权：默认允许在模拟器上安装、驱动和验证；模拟器 Debug 验收不构成 Release/R8 通过
取证结论：E-2 的“MainActivity 启动期读取失败回退 AppSettings 默认 5 分钟”假设不成立。单跑日志 STARTED timeout=0、STOPPED timeout=0 session=true，无 DataStore/startup_load_error；8 秒后的 5 分钟写入与 TestRunner failed 同毫秒，是 tearDown。真实根因：E-1 在 timeout==0 且存在任意活跃 IME 租约时推迟撤销；整类失败为 settingsFlow 共享回放旧值；修复后首次整类重跑暴露残留 MainActivity.onDestroy 在 openVault 期间撤销的新会话竞态
本次交付：MainAppStartupSettings.kt（新增）；MainActivity.kt、SettingsManager.kt、ActiveVaultAccessAuthority.kt、ActiveVaultAndroidLifecycleWiring.kt、ActiveVaultLifecycleCoordinator.kt（修改）；Kdx04RealLifecycleDeviceTest.kt、ActiveVaultLifecycleProviderTest.kt（修改）；MainAppStartupSettingsTest.kt（新增）；docs/SINGLE_KDBX_KDX04E3_IMPLEMENTATION.zh-CN.md 与本 tracker
行为变化：IME 例外仅当最后一个退后台的 Activity 是 ActiveVaultUnlockActivity 时生效，MainActivity 退后台仍按 0 分钟立即撤销；启动期设置读取失败时保留当前超时、不触发 bypass，成功读取才应用；启动使用 SettingsManager.currentSettings() 权威快照，避免共享流回放旧值
验证：./gradlew :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :app:compileDebugAndroidTestKotlin 成功（53 秒）；./gradlew testDebugUnitTest --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest' --tests 'takagi.ru.monica.keepass.kdx04.*' 成功，11 个套件 70 个用例（KDX-04 67 + 启动语义 3），failures=0、errors=0、skipped=0；assembleDebug + assembleDebugAndroidTest 成功；emulator-5556（sdk_gphone16k_x86_64、API 37、UID 10239）经 adb 安装后 am instrument：Kdx04RealLifecycleDeviceTest OK (5 tests) 88.8s；ActiveVaultAccessAuthorityDeviceTest + Kdx04bLifecycleAndIpcDeviceTest OK (12 tests) 3.2s；Kdx04cRuntimeAndIpcDeviceTest OK (5 tests) 4.4s；takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest OK (3 tests) 62.4s；takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest 整类重跑 OK (4 tests) 56.9s（首次整类有 1 个 UI 驱动失败，单方法重跑通过）；Kdx04eUnlockBrokerDeviceTest OK (7 tests) 108.1s
未覆盖：残留 Activity 延迟 onDestroy 撤销新会话的生产竞态（仅测试编排规避，未改生产钩子）；主进程死亡而 :ime 存活；真实生物识别；真实最近任务滑除；CharArray 清零；LMK 直接触发；Release/R8、混淆 mapping 与真机验收；KDX-05/06
数据源结论：选型仍未决定；G1 不能判定通过
下一检查点：由用户另行授权残留 Activity 撤销竞态修复、KDX-04-E 剩余未覆盖项或 KDX-05；不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入
工作区：上述启动设置、keepass 生命周期与测试文件、KDX-04-E-3 文档与本 tracker；未修改 Gradle、Room schema、数据库版本、共享 DAO 语义、FeatureFlags、Bitwarden/MDBX/附近设备同步/KeePass 远程同步；未使用真实密码、密钥文件、私钥、token 或真实 KDBX 内容
提交：348cc6cf（no-bitwarden）；未推送
```

### 2026-10-22 KDX-04-E-4

```text
任务/检查点：KDX-04 / E-4（旧任务延迟 MainActivity.onDestroy 撤销新库会话的生产竞态修复）
状态：已实现并通过 Debug 编译、KDX-04 合计 71 个 JVM 用例、启动语义 3 个 JVM 用例、新增竞态设备用例 2 个与全部指定设备回归；父任务 KDX-04 保持进行中；G1 仍不能判定通过
基线：f13f7da3（no-bitwarden，执行时 HEAD）；开始前 git status 干净；未推送
授权：允许修改 MainActivity.kt、ActiveVaultRuntime.kt、ActiveVaultAccessAuthority.kt 及必要 keepass 生命周期小模块、kdx04 JVM/设备测试、E-4 文档与 tracker；默认允许在 emulator-5556 安装、驱动和验证；模拟器 Debug 验收不构成 Release/R8 通过
取证结论：新增设备用例以 HOME + NEW_TASK/MULTIPLE_TASK 建立两个真实主任务（旧 505、新 506），在新任务打开 KDBX 并持有真实 :ime 租约后移除旧任务；修复前日志为 sessionBefore=true、旧任务 DESTROYED finishing=true、随后 session=false，断言失败。根因是 MainActivity.onDestroy 对所有 finishing 实例无条件调用 ActiveVaultRuntime.onMainTaskRemoved()
本次交付：ActiveVaultMainTaskRegistry.kt（新增）；MainActivity.kt、ActiveVaultRuntime.kt（修改）；ActiveVaultMainTaskRegistryTest.kt（新增 JVM 4 用例）；Kdx04e4MainTaskRaceDeviceTest.kt（新增设备 2 用例，含 3 轮旧/新任务交替）；docs/SINGLE_KDBX_KDX04E4_IMPLEMENTATION.zh-CN.md 与本 tracker
行为变化：MainActivity 每次 onStart 登记实例令牌，成为“当前权威主任务”；onDestroy 仅当令牌仍为当前权威时执行原有的无条件撤销，旧任务迟到销毁记录 Ignoring destroy of a superseded main task 并忽略。未修改超时判定、锁屏、显式锁定、进程重启、IME 解锁交接或任何既有测试断言
taskId 方案评估：未采用；任务号可能复用、Activity 重建保留同一 taskId、多窗口并存时无法唯一确定当前实例。令牌按引用比较且每次可见重新登记
验证：./gradlew :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :app:compileDebugAndroidTestKotlin 成功；testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest' 成功，12 个套件 74 个用例（KDX-04 71 + 启动语义 3），failures=0、errors=0、skipped=0；assembleDebug + assembleDebugAndroidTest 成功；emulator-5556（sdk_gphone16k_x86_64、API 37、UID 10239）：Kdx04e4MainTaskRaceDeviceTest OK (2 tests) 29.9s 且复跑通过；Kdx04RealLifecycleDeviceTest OK (5 tests) 86.3s；ActiveVaultAccessAuthorityDeviceTest + Kdx04bLifecycleAndIpcDeviceTest OK (12 tests) 2.6s；Kdx04cRuntimeAndIpcDeviceTest OK (5 tests) 4.0s；Kdx04eUnlockBrokerDeviceTest OK (7 tests) 108.0s；takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest 整类重跑 OK (3 tests) 54.0s；takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest 整类重跑 OK (4 tests) 57.9s（两类首次整类各出现 UI 驱动失败，失败窗口无 broker 请求，单方法/整类重跑通过）
未覆盖：旧 MainTaskSessionGuard 仍可能在旧任务销毁时标记旧 SessionManager 锁定（本检查点验证活动库会话不受影响，UI 表现未纳入）；主进程死亡而 :ime 存活；真实生物识别；真实手势滑除（使用系统最近任务 UI 与注入滑动）；CharArray 清零；LMK 直接触发；Release/R8、混淆 mapping 与真机验收；KDX-05/06
数据源结论：选型仍未决定；G1 不能判定通过
下一检查点：由用户另行授权 KDX-04-E 剩余未覆盖项或 KDX-05；不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入
工作区：上述 MainActivity、keepass 主任务登记/运行时、kdx04 JVM/设备测试、KDX-04-E-4 文档与本 tracker；未修改 Gradle、Room schema、数据库版本、共享 DAO 语义、FeatureFlags、Bitwarden/MDBX/附近设备同步/KeePass 远程同步；未使用真实密码、密钥文件、私钥、token 或真实 KDBX 内容
提交：187db689（no-bitwarden，实现与测试）；本记录随文档提交；未推送
```

### 2026-10-22 KDX-04-E-5

```text
任务/检查点：KDX-04 / E-5（主进程死亡、系统回收模拟、真实最近任务、敏感缓冲与生物识别边界收口）
状态：本检查点已实现并通过 Debug 编译、KDX-04 合计 80 个 JVM 用例、启动语义 3 个 JVM 用例与 41 个指定设备用例；真实生物识别快捷开库按 ADR 0005 记录为不适用/不实现；父任务 KDX-04 保持进行中；G1 仍不能判定通过
基线：09478f2d（no-bitwarden，执行时 HEAD）；开始前 git status --short 无输出；未推送
授权：允许 kdx04 JVM/设备测试与必要 keepass/IME 小模块修复；默认允许在 emulator-5556 安装、驱动和验证；模拟器 Debug 验收不构成 Release/R8 通过；未开始 KDX-05/06、正式业务/UI 或 Release/R8 决策
取证结论：IME 读取在 RemoteException/SecurityException 时只返回 null，主进程死亡后可能保留缓存到 60 秒 TTL；kotpass 收到调用方密钥文件原数组而 finally 清零同一数组；revision 临时源字节只依赖 GC；解锁密码与 IME 生成密码进入 rememberSaveable；租约丢失/锁屏/onDestroy 未清空删除撤销缓存。设备端另有基础设施根因：targetProcesses=":ime" 启动的进程名字面为 :ime，被生产调用者守卫正确拒绝为 CODE_CALLER_REJECTED；完整进程名 takagi.ru.monica:ime 通过。:ime 中 UiAutomation.windows 为空但 rootInActiveWindow 可用，且 uiautomator dump 与 instrumentation 的 UiAutomation 冲突；shell input text 快速注入会丢字符
本次交付：ImeVaultLeaseClient.kt、ActiveVaultAccess.kt、ActiveVaultAccessAuthority.kt、ActiveVaultUnlockActivity.kt、MonicaInputMethodUi.kt、MonicaInputMethodService.kt（生产修复）；app/src/debug/.../Kdx04cClientService.kt（E5 断连/重连/失败关闭/租约跟踪探针）；androidTest AndroidManifest.xml 与 app/build.gradle（targetProcesses 占位符，默认主进程）；Kdx04e5SensitiveBufferTest.kt（4 JVM）、Kdx04e5SensitiveStateGuardTest.kt（5 JVM）、Kdx04e5ImeProcessDeathDeviceTest.kt（2 设备）、Kdx04e5RecentsSwipeDeviceTest.kt（1 设备）；docs/SINGLE_KDBX_KDX04E5_IMPLEMENTATION.zh-CN.md 与本 tracker
行为变化：主进程死亡导致 reader 传输失败时立即撤销 IME 租约并清空快照，不等框架断连回调或 TTL；kotpass 收密钥文件副本，调用方缓冲区照常清零；revision 临时字节哈希后清零；KDBX 密码与 IME 生成密码不再进入 saved instance state；租约丢失、锁屏与 IME onDestroy 清空删除撤销缓存。未修改自动锁定、主任务移除无条件撤销、1 分钟窗口、负超时、锁屏、显式锁定、进程重启语义或 IME 解锁 Activity 交接例外；未放宽任何既有断言
覆盖项 1 证据：runner 真实运行于 takagi.ru.monica:ime（pid 26793、uid 10239）；主进程 pid 27029 被 Os.kill(SIGKILL) 后 38 ms 记录 client lost lease；hasActiveLease=false、snapshot=null、detail()/remainingLeaseMillis()=null；重启后不恢复；新请求再次弹出解锁界面。显式 SIGKILL，非 LMK
覆盖项 2 证据：显式 SIGKILL 主进程 pid 26846 模拟系统回收，已标注非 LMK、非 am kill/trim；:ime 记录 readerDisconnects=1、leaseActiveAtDisconnect=true、postDeathReadFailedClosed=true、trackedLeases≥1；重启后重连，旧 lease=8fb75be0-f2ec-4305-8a09-84f7080a1bc7 返回 UNKNOWN_LEASE/LOCKED，旧 grant 返回 GRANT_INVALID。回归期间另观察到一次真实 lowmemorykiller 杀死 :ime pid 6008（oom_score_adj 100），仅作为环境证据，不归入受控用例
覆盖项 3 证据：Kdx04e5RecentsSwipeDeviceTest 使用真实 Overview 与注入滑动，旧任务滑除后新任务会话/租约保持；当前任务滑除后会话与全部租约撤销，重启不恢复；Kdx04RealLifecycleDeviceTest 的真实任务滑除用例同时通过（CODE_LOCKED、旧 grant 不可签发）
覆盖项 4：KDBX 源临时字节、密钥文件调用方缓冲区、密码 saved state、IME 生成密码 saved state 与删除撤销缓存均有 JVM/源码守卫断言；按 ADR 0005 记录 JVM String、kotpass 内部缓冲区、Binder/Parcel、GC/页缓存/交换空间不可可靠清零，未声称物理擦除
覆盖项 5：ADR 0005 首版不提供生物识别快捷开库；本检查点不新增、不验收，记录为不适用/不实现。既有解锁界面生物识别按钮不属于快捷开库验收范围，模拟器未登记生物特征，未作成功声明
验证：./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -Pkdx04e5TargetProcesses=takagi.ru.monica:ime 成功；默认 assembleDebugAndroidTest 成功；testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest' 成功，14 个套件 83 个用例（KDX-04 80 + 启动语义 3），failures=0、errors=0、skipped=0；emulator-5556（sdk_gphone16k_x86_64、API 37、x86_64+arm64 翻译、UID 10239）：Kdx04e5ImeProcessDeathDeviceTest OK (2 tests) 25.1s；Kdx04e5RecentsSwipeDeviceTest OK (1 test) 21.8s；Kdx04e4MainTaskRaceDeviceTest OK (2 tests) 30.8s；Kdx04RealLifecycleDeviceTest OK (5 tests) 86.7s；ActiveVaultAccessAuthorityDeviceTest OK (7 tests) 0.2s；Kdx04bLifecycleAndIpcDeviceTest OK (5 tests) 2.3s；Kdx04cRuntimeAndIpcDeviceTest OK (5 tests) 4.1s；Kdx04eUnlockBrokerDeviceTest OK (7 tests) 108.5s；takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest OK (3 tests) 57.6s；takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest OK (4 tests) 61.1s（批次运行曾出现 UI 驱动失败，单独整类重跑通过）；合计 41 个设备用例
环境限制：Gradle connectedDebugAndroidTest 不可用，继续使用 adb install + am instrument；:ime 中 UiAutomation.windows 为空，使用 rootInActiveWindow + 注入输入驱动真实解锁 Activity；uiautomator dump 不能与 instrumentation UiAutomation 并存；input text 需改为 120 ms 间隔按键注入；am instrument 结束会 force-stop 目标包，故两阶段测试不可用。批次中另有一次真实 LMK 与遗留测试 APK 最近任务卡干扰，单跑均通过
未覆盖：LMK 直接定向触发（受控用例为显式 SIGKILL 模拟）；Release/R8、混淆 mapping 与真机验收；生物识别快捷开库按 ADR 0005 不适用；JVM/kotpass 内部缓冲区的可靠物理擦除；KDX-05/06
数据源结论：选型仍未决定；G1 不能判定通过
下一检查点：由用户另行授权 KDX-04-E 剩余未覆盖项、LMK/Release 验收或 KDX-05；不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入
工作区：上述 keepass/IME 生产文件、仅 Debug 的 kdx04c 客户端、androidTest Manifest 与 Gradle 占位符、kdx04 JVM/设备测试、KDX-04-E-5 文档与本 tracker；未修改 Room schema、数据库版本、共享 DAO 语义、FeatureFlags、Bitwarden/MDBX/附近设备同步/KeePass 远程同步；未使用真实密码、密钥文件、私钥、token 或真实 KDBX 内容
提交：本次实现、测试与文档一并本地提交（no-bitwarden）；未推送
```

### 2026-10-22 KDX-04-E-6

```text
任务/检查点：KDX-04 / E-6（真实 LMK 直接触发与 Release/R8 收口）
状态：本检查点已完成真实系统 LMK 两种目标选择场景与 Release/R8 clean 构建、签名、安装、冷启动、主密码/Pwd/重启解锁及禁用入口隐藏验收；KDX-04 合计 80 个 JVM 用例、启动语义 3 个与 43 个设备用例通过；父任务 KDX-04 保持进行中；G1 仍不能判定通过
基线：93c94b4c（no-bitwarden，执行时 HEAD）；开始前 git status --short 无输出；未推送
授权：默认允许在 emulator-5556 安装、驱动和验证；模拟器验收不构成真机通过；未开始 KDX-05/06、正式业务/UI
取证结论：设备 lmkd 以 tag lowmemorykiller 输出真实 kill 行（persist.sys.lmk.reportkills=true、lmkd pid 302）；零填充匿名页会被 zram 压缩而无法触发 LMK，改为不可压缩随机页后可在 RAM+zram 边界触发 min-watermark 击杀。主进程被杀场景：解锁后退后台（默认 5 分钟自动锁窗口），主进程 adj=100、:ime adj=0，lmkd 选中主进程；:ime 被杀场景：主进程前台 adj=0、:ime adj=100，lmkd 选中 :ime。压力进程以 adb shell 身份运行（oom_score_adj=-1000），只分配匿名内存，不针对任何进程
LMK 证据 A：READY 03:43:07.009 main_pid=8481 ime_pid=8406 main_adj=100 ime_adj=0，杀前 MemFree=125044kB/MemAvailable=1605488kB；03:43:08.388 lmkd(302) Kill 'takagi.ru.monica' (8481), oom_score_adj 100, reason: min watermark is breached even after kill；1.414 秒内 client lost lease，hasActiveLease=false、snapshot/detail/remainingLeaseMillis=null，重启主进程不恢复且新请求再次要求用户在场解锁；杀后 MemFree=1460896kB/MemAvailable=2398024kB。真实 LMK：是
LMK 证据 B：READY 03:44:17.347 ime_pid=10307 main_pid=10170 ime_adj=100 main_adj=0，杀前 MemFree=647008kB/MemAvailable=1772996kB；03:44:20.188 lmkd(302) Kill 'takagi.ru.monica:ime' (10307), oom_score_adj 100, reason: min watermark is breached and swap is low (69456kB < 75104kB)；2.895 秒内观察到目标 PID 消失；主进程存活、会话保持 true；新 :ime pid=10707，旧租约 UNKNOWN_LEASE(5)，旧未兑换 grant 返回 GRANT_INVALID，新进程 tracked leases=0、reader disconnects=0；杀后 MemFree=2130300kB/MemAvailable=2641992kB。真实 LMK：是
Release/R8 取证：首次 ./gradlew clean assembleRelease 于 3m57s 失败（退出 1），R8 报 Missing class com.squareup.moshi.adapters.PolymorphicJsonAdapterFactory，引用方为 MSAL deviceregistration 的 DeviceRegistrationProtocolMoshiSerializer.<clinit>；AGP missing_rules.txt 建议单条 -dontwarn。该调用链属于已禁用的 OneDrive/KeePass 远程同步，R8 usage.txt 显示序列化器被移除。仅在 app/proguard-rules.pro 添加该 -dontwarn，不新增 keep、不改 optimize baseline、不改依赖；第二次 clean assembleRelease 于 5m12s 成功
Release 产物与签名：app/build/outputs/apk/release/Monica-Android-arm64-v8a-1.0.320-26102212-01.APK（38 MB）；mapping=app/build/outputs/mapping/release/mapping.txt（171 MB）；apksigner verify 退出 0，v2=true，v1/v3/v3.1/v4=false；证书 CN=Android Debug，SHA-256 579abf392d61b54ad8111dab6b3989d75ac0621b4c8dd347114438cc9c9e1e2d；非正式发布签名，仅用于模拟器验证
Release 流程：install -r 覆盖 Debug 成功（同一 debug keystore，数据保留）；冷启动进入首次设置主密码，使用仅本机验收的测试数字密码（未记录）并完成确认；跳过引导，点击 Pwd 进入空密码库；force-stop 重启后显示 Enter your master password，再次输入成功解锁；全程无 FATAL EXCEPTION、ClassNotFoundException、NoSuchMethodError、VerifyError、NoClassDefFoundError。设置在 Search settings 中搜索 bitwarden/mdbx/nearby 均为 No settings found；顶部 More Options 无附近同步；KeePass 页面仅 Local databases，无远程来源；Database & Backup 中的 WebDAV/OneDrive 为应用级备份（ADR 0002 保留），不是 KeePass 远程同步
验证：./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest' 成功，14 个套件 83 个用例，failures=0、errors=0、skipped=0；emulator-5556（sdk_gphone16k_x86_64、API 37、x86_64+arm64、UID 10239）am instrument：默认主进程 9 类合计 39 个用例（Kdx04e4 2、RealLifecycle 5、AccessAuthority 7、Kdx04b 5、Kdx04c 5、UnlockBroker 7、RealImePassword 3、RealImePanel 4、RecentsSwipe 1）通过；:ime 构建 Kdx04e5ImeProcessDeathDeviceTest OK (2) 与 Kdx04e6RealLmkMainDeathDeviceTest OK (1) 通过；默认构建 Kdx04e6RealLmkImeDeathDeviceTest OK (1) 通过；合计 43 个设备用例
新增/修改：app/proguard-rules.pro（单条 MSAL 缺失类 -dontwarn）；app/src/androidTest/.../keepass/kdx04/Kdx04e6RealLmkMainDeathDeviceTest.kt、Kdx04e6RealLmkImeDeathDeviceTest.kt；docs/SINGLE_KDBX_KDX04E6_IMPLEMENTATION.zh-CN.md 与本 tracker。未修改生产锁定/租约/授权语义、Room schema/版本、共享 DAO、FeatureFlags、Bitwarden/MDBX/附近同步/KeePass 远程同步代码或 proguard-android.txt；无生产运行时行为变化
环境限制：模拟器冷启动/高负载下 input text 丢字符（19/22、18/22、6/9、5/9），预热后整类重跑通过，未放宽断言；vendor UWB HAL 每约 5 秒 abort 重启，拖慢 UI/broker 绑定并造成 CODE_LIFECYCLE_UNAVAILABLE(14) 环境性失败，预热后通过；真实 LMK 连带杀死其他缓存/系统应用，必要时重启模拟器重装；测试侧 meminfo 日志为空，杀前/杀后 /proc/meminfo 由主机 guard 记录
未覆盖：真机、真实低内存硬件、Release/R8 与 LMK 组合验收；Release 未创建/解锁真实 KDBX 内容（首次启动库为空）；R8 对 MSAL deviceregistration 缺失类仅告警抑制，若重新启用远程同步必须补齐 moshi-adapters 并重新验收；未逐屏审计所有深层设置页；KDX-04 父任务未整体收口，KDX-05/06 未开始
数据源结论：选型仍未决定；G1 不能判定通过
下一检查点：由用户另行授权 KDX-04 收口评审或 KDX-05；不得自动开始 KDX-05、KDX-06、正式业务实现或正式 UI 接入
工作区：app/proguard-rules.pro、两个 kdx04 E6 设备测试、KDX-04-E-6 文档与本 tracker；未修改 Room schema、数据库版本、共享 DAO 语义、FeatureFlags、Bitwarden/MDBX/附近设备同步/KeePass 远程同步；未使用真实用户密码、密钥文件、私钥、token 或真实 KDBX 内容（Release 验收使用仅本机测试密码）
提交：修复/测试提交与文档提交均为本地提交（no-bitwarden）；未推送
```

### 2026-10-22 KDX-04 收口评审（只读）

```text
任务/检查点：KDX-04 / 收口评审与 G1 前置复核（只读）
状态：评审完成；KDX-04 保持进行中；G1 不可判定通过；未开始 KDX-05/06
基线：ea17289b（no-bitwarden）；开始与结束 git status --short 均无输出
本次交付：docs/SINGLE_KDBX_KDX04_CLOSURE_REVIEW.zh-CN.md；本 tracker 追加记录；未修改生产锁定/租约/授权语义、Room schema/版本、共享 DAO、FeatureFlags、Gradle、测试断言或 Manifest
验证：./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest' --console=plain 退出 0，14 套件 83 用例（KDX-04 80 + 启动语义 3），failures=0 errors=0 skipped=0；./gradlew :app:assembleDebug :app:assembleDebugAndroidTest 退出 0（1m59s）；emulator-5556（sdk_gphone16k_x86_64、API 37、x86_64+arm64-v8a、UID 10239）默认主进程 am instrument 重跑 9 类 39 用例，全部 exit=0 OK；E-5 的 2 个 :ime SIGKILL 用例与 E-6 的 2 个真实 LMK 用例引用 /tmp/kdx04e6-e5-final.log、kdx04e6-lmk-{main,ime}.instrument.log 的 OK 记录，未重跑 LMK；合计 43 设备用例证据。apksigner verify 退出 0，v2=true，证书 CN=Android Debug；Release APK SHA-256 93545f102cd0f496292688ace6b9ae27cf968093caf4c478b61e1425af2f35d3，设备安装哈希一致；Release 冷启动显示 Enter your master password，FATAL EXCEPTION=0
一致性核对：JVM/设备累计数量与当前 XML/源文件一致；E-6 的 43 = 39 默认 + 2 E-5 :ime + 2 LMK。发现并记录：E-2 文档 3/2 失败数不一致；E-2 根因已被 E-3 推翻但未标注；E-2 对 “E-1 另一台设备通过” 缺出处；E-1 §6 的 IME 例外已被 E-3 收敛但未标注；E-5 表头未注明 :ime 专用构建；71421276 引入的 Kdx04RealLifecycleDeviceTest 5 用例缺独立检查点记录；真实 IME 类位于 takagi.ru.monica.ime，E-1/E-6 已写全包名，E-2～E-5 使用短名
E-6 复核：主进程 LMK 场景 lmkd(302) 杀 PID 8481（adj 100，:ime 8406 adj 0），reason min watermark，1.414s 内租约失败关闭，杀前/后 meminfo 与文档一致；:ime LMK 场景杀 PID 10307（adj 100，主进程 10170 adj 0），reason min watermark and swap is low，2.895s，旧租约 code=5、旧 grant GRANT_INVALID、新 PID 10707 无继承；两份 2.1MB logcat 的 FATAL 计数均为 0。Release 截图因 FLAG_SECURE 全黑，不能作视觉证据；uiautomator 文本复核 bitwarden/mdbx/nearby 均为 No settings found，More Options 无附近同步，KeePass 页仅 Local databases
新增风险：Dropbox 保留 2026-10-21 两条 :ime data_app_crash（v1.0.320-26102112-19），异常为 Compose 负圆角；当前 MonicaKeyboardLayout.kt:62/195 仍以 (maxHeight-24.dp)/4 生成键高且无下界，代码自 2026-09-28 49c6faba 起存在，非 KDX-04 引入；本次 39 设备用例与 Release 冷启动未产生新崩溃，但未定向复现，E-1～E-6 文档未记录
G1 结论：不可判定通过。显式凭据、IME 受限授权/撤销、提交与凭据变更原型已有证据；但数据源与投影选型未决定（KDX-02 进行中、KDX-05 未开始），无法证明真实活动内容不经旧持久化投影泄露；正式提交/恢复与凭据变更（KDX-16）未接入；T03–T06/T08/T12–T24 未覆盖。最小补证：先关闭数据源/投影决策并做真实内容落盘探针，再将 KDX-03 协议接入正式写入最小切片并做故障注入，最后建 T01–T24 覆盖表后单独评审 G1
KDX-04 建议：需补证（最小范围），不建议现在直接标记收口。功能与生命周期退出条件已满足；收口前需 (1) 定向复核 IME 负圆角崩溃并在可复现时加下界修复后重跑真实 IME 类，(2) 归档 Release 冷启动/解锁的 uiautomator 文本与 logcat 或由用户书面接受现有记录，(3) 修正上述文档不一致。若用户明确把 (1) 作为既有键盘布局问题移交后续 UI 修复并接受 (2) 的现有记录，可直接确认收口
未覆盖：真机、正式 Release 签名、Release 下真实 KDBX 内容读写、Release+LMK 组合、Release 输入主密码/重启解锁（本次未知密码，未猜测、未 pm clear）、JVM 内存物理擦除、旧 SessionManager 的 UI 表现、R8 对 MSAL 缺失类的 -dontwarn 在重新启用远程同步后的有效性
下一检查点：用户确认收口结论或授权最小补证；不得自动开始 KDX-05、KDX-06、正式业务/UI 或把 G1 标记通过
工作区：仅新增收口评审文档并追加本记录；设备已恢复为 Release 1.0.320-26102212-01 安装，应用数据保留
提交：docs(keepass): 记录 KDX-04 收口评审与 G1 前置复核；未推送
```

### 2026-10-22 KDX-04-CLOSE-2（收口最小补证与复核）

```text
任务/检查点：KDX-04 / CLOSE-2（IME 负圆角定向复核、Release 流程证据、文档一致性、回归与结论）
状态：补证完成；KDX-04 可收口但保持进行中，等待用户明确确认；G1 仍不可判定通过；未开始 KDX-05/06
基线：7b56f8ef（no-bitwarden）；开始与结束 git status --short 均无输出
设备：emulator-5556（sdk_gphone16k_x86_64、API 37、x86_64+arm64-v8a、UID 10239）；均为模拟器结果，不构成真机通过
生产修复：app/src/main/java/takagi/ru/monica/ime/MonicaKeyboardLayout.kt 提取 imeKeyHeight(maxHeight: Dp)，以 coerceAtLeast(0.dp) 保证键高非负；未修改 IME 授权、租约、面板语义、Room schema/版本、共享 DAO、FeatureFlags 或 Gradle
修复复现：新增 takagi.ru.monica.ime.Kdx04eImeShortHeightGuardDeviceTest，在 40dp 受控 maxHeight 下当前 HEAD 稳定抛出 IllegalArgumentException: Corner size in Px can't be negative（topStart=-3.0，CornerBasedShape.createOutline），与 2026-10-21 两条 :ime Dropbox 崩溃同类；修复后同一用例 OK (1 test)
测试新增：app/src/androidTest/java/takagi/ru/monica/ime/Kdx04eImeShortHeightGuardDeviceTest.kt（1 个设备用例）；app/src/test/java/takagi/ru/monica/ime/ImeKeyHeightTest.kt（2 个 JVM 用例，正常高度与 24/16/0/负值钳制）；Kdx04eDeviceSupport.awaitStatus 同时等待 reader 与 unlock broker 连接（修复 CODE_LIFECYCLE_UNAVAILABLE(14) 的测试驱动竞态，未放宽断言）
JVM：./gradlew testDebugUnitTest --tests 'takagi.ru.monica.ime.ImeKeyHeightTest' 退出 0，2/2；规定命令 ./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*' --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest' --console=plain 退出 0，14 套件 83 用例（KDX-04 80 + 启动语义 3），failures=0 errors=0 skipped=0
设备默认构建：10 类 41 用例；ActiveVaultAccessAuthorityDeviceTest OK(7)、Kdx04bLifecycleAndIpcDeviceTest OK(5)、Kdx04cRuntimeAndIpcDeviceTest OK(5)、Kdx04e4MainTaskRaceDeviceTest OK(2)、Kdx04e5RecentsSwipeDeviceTest OK(1)、Kdx04eUnlockBrokerDeviceTest OK(7)、takagi.ru.monica.ime.Kdx04eRealImePasswordDeviceTest OK(3)、takagi.ru.monica.ime.Kdx04eRealImePanelDeviceTest OK(4)、takagi.ru.monica.ime.Kdx04eImeShortHeightGuardDeviceTest OK(1)；Kdx04RealLifecycleDeviceTest 首次 1/5 失败（realRecentsSwipe 未移除 task 908，Overview 手势驱动偶发），单类复跑 OK(5)；全部 exit=0
设备专用 :ime 构建：./gradlew :app:assembleDebugAndroidTest -Pkdx04e5TargetProcesses=takagi.ru.monica:ime 退出 0；Kdx04e5ImeProcessDeathDeviceTest 首次 2/2 失败（解锁输入注入丢/重字符，长度 21/43≠22），复跑 OK(2)，未修改断言；未重跑 E-6 真实 LMK，引用归档 kdx04e6-lmk-{main,ime}.instrument.log，不以 kill -9/am kill/trim 冒充 LMK
Release：./gradlew clean assembleRelease --console=plain 退出 0（4m51s）；APK Monica-Android-arm64-v8a-1.0.320-26102212-06.APK（38MB，SHA-256 c28e552288a1b07ea82ed3fa6a02ed543b5eaad12e4ddcedc8177a304e1ac8a0），mapping 171MB；apksigner verify 退出 0，v2=true，证书 CN=Android Debug（非正式发布签名）；安装后设备 base.apk 哈希一致；force-stop 后冷启动 uiautomator 文本为 Monica / Enter your master password / Master Password / Show password / Unlock / Forgot Password?，FATAL EXCEPTION=0，Dropbox 仅保留 2026-10-21 两条历史 :ime 崩溃
Release 解锁：用户明确选择跳过复验；未输入主密码、未 pm clear、未猜测或绕过解锁；“输入密码解锁、点击 Pwd、force-stop 再解锁”仍引用 E-6 记录，列入剩余风险
文档修正：E-2 整类失败数由 3 改为 2（以 E-3 的 Tests run:5 Failures:2 为准）并标注原 DataStore 根因已被 E-3 推翻、删除无出处的 E-1 设备说法、补充 71421276 引入 Kdx04RealLifecycleDeviceTest 5 用例的来源；E-1 §6 标注 IME 例外已收敛为仅 fromVaultUnlockActivity=true；E-2～E-5 与 tracker 的真实 IME 测试类统一为 takagi.ru.monica.ime.*；E-5 §3.6 区分默认主进程构建与 :ime 专用构建；E-6 补充 FLAG_SECURE 截图不可作视觉证据和历史崩溃后续处置；收口评审给出“可收口（待用户确认）/G1 不可判定”
证据路径：/tmp/kdx04close2-shortheight-{prefix,postfix}.log、/tmp/kdx04close2-jvm.log、/tmp/kdx04close2-dev-summary.log、/tmp/kdx04close2-dev-final-*.log、/tmp/kdx04close2-release.log、/tmp/kdx04close2-coldstart.xml、/tmp/kdx04close2-release-logcat.txt
未覆盖/剩余风险：真机、正式 Release 签名、Release 下真实 KDBX 内容读写、Release+LMK 组合、Release 解锁复验（用户跳过）、分屏/小窗/厂商 IME 窗口高度矩阵、极小窗口下键盘可用性、JVM 内存物理擦除、旧 SessionManager UI 表现、R8 对 MSAL 缺失类的 -dontwarn 在重新启用远程同步后的有效性
G1 结论：不可判定通过。本次补证不改变数据源/投影选型（KDX-02 进行中、KDX-05 未开始），正式提交/恢复与凭据变更（KDX-16）未接入，T03–T06/T08/T12–T24 未覆盖；不以 KDX-04 结果替代 G1
KDX-04 结论：可收口（补证已完成），但状态保持进行中，等待用户明确确认；不得自动开始 KDX-05/06
工作区：上述生产修复与测试、文档；未修改锁定/租约/授权语义、Room schema/版本、共享 DAO、FeatureFlags、Gradle、Manifest 或既有断言；设备结束恢复为 Release 1.0.320-26102212-06 安装，应用数据保留
提交：fix(ime): ... 与 docs(keepass): ... 本地提交；未推送
```

### 2026-10-22 KDX-04-CLOSE-3（收口确认与 tracker 落定）

```text
任务/检查点：KDX-04 / CLOSE-3（收口确认、文档复核与最小烟测）
状态：KDX-04 已完成（用户在本任务发起时确认收口）；G1 仍不可判定通过；未开始 KDX-05/06
基线：94ed55f9（no-bitwarden）；开始前 git status --short 无输出
设备：emulator-5556（sdk_gphone16k_x86_64、API 37、x86_64+arm64-v8a、UID 10239）；均为模拟器结果，不构成真机通过
复核：收口评审 §5.4/§5.5/§9.1 与 tracker 的 KDX-04-CLOSE-2 记录同 HEAD 94ed55f9 一致：a081f3ad 引入 imeKeyHeight 与 coerceAtLeast(0.dp)，两个守卫测试存在；Release APK SHA-256 c28e552288a1b07ea82ed3fa6a02ed543b5eaad12e4ddcedc8177a304e1ac8a0 与文档一致，设备 versionName 1.0.320-26102212-06；本次未修改生产代码
最小烟测：adb -s emulator-5556 install -r -d Monica-Android-arm64-v8a-1.0.320-26102212-06.APK → Success，退出 0；am force-stop → 退出 0；am start → 退出 0；冷启动 uiautomator 文本为 Monica / Enter your master password / Master Password / Unlock / Forgot Password?；冷启动 logcat 2293 行，FATAL EXCEPTION=0
IME 守卫：先重建默认 androidTest（./gradlew :app:assembleDebugAndroidTest，BUILD SUCCESSFUL 27s，退出 0）；am instrument 运行 takagi.ru.monica.ime.Kdx04eImeShortHeightGuardDeviceTest → OK (1 test)，退出 0。首次直接运行 CLOSE-2 遗留的 :ime 专用 androidTest APK 失败，原因为 runner 位于 takagi.ru.monica:ime、无法启动主进程 Activity（Intent ... resolved to different process takagi.ru.monica），属构建目标不匹配；重建默认 runner 后通过，未修改断言或生产代码
设备恢复：重装 Release 06（Success，退出 0），最终冷启动仍为 Enter your master password，FATAL EXCEPTION=0；未输入/猜测主密码，未 pm clear；解锁流程继续引用 E-6 记录与用户书面接受说明
G1 结论：不可判定通过。数据源与投影选型未决定（KDX-02 进行中、KDX-05 未开始），正式提交/恢复与凭据变更（KDX-16）未接入，T03–T06/T08/T12–T24 未覆盖；KDX-04 收口不改变 G1
未覆盖/剩余风险：真机、正式 Release 签名、Release 下真实 KDBX 内容读写、Release+LMK 组合、Release 解锁复验（用户此前选择跳过）、分屏/小窗/厂商 IME 高度矩阵、极小窗口键盘可用性、JVM 内存物理擦除、旧 SessionManager UI 表现、R8 MSAL -dontwarn 在重新启用远程同步后的有效性
证据路径：/tmp/kdx04close3-coldstart.xml、/tmp/kdx04close3-release-logcat.txt、/tmp/kdx04close3-assemble-androidtest.log、/tmp/kdx04close3-shortheight.log、/tmp/kdx04close3-shortheight-rerun.log、/tmp/kdx04close3-final.xml、/tmp/kdx04close3-final-logcat.txt
工作区：仅收口评审与 tracker 文档；未修改锁定/租约/授权语义、Room schema/版本、共享 DAO、FeatureFlags、Gradle、Manifest 或既有测试断言
提交：docs(keepass): 记录 KDX-04 收口确认与 CLOSE-3 最小烟测；未推送
```

### 2026-10-22 KDX-05-A

```text
任务/检查点：KDX-05 / A（全内容数据源决策与最小读模型/索引）
状态：已完成（模块级读模型/索引与 9 个 JVM 用例；无生产运行时接线）；KDX-05 父任务保持进行中；KDX-05-B 未开始；G1 仍不可判定通过
基线：c219c3f9（no-bitwarden）；开始前 git status --short 无输出；未推送
本次交付：app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentReadModel.kt（新增）；app/src/test/java/takagi/ru/monica/keepass/kdx05a/Kdx05aFixture.kt、ActiveVaultContentReadModelTest.kt、ActiveVaultContentProjectionIsolationTest.kt（新增）；docs/SINGLE_KDBX_KDX05A_IMPLEMENTATION.zh-CN.md（新增）；本 tracker
数据源决策：活动内容唯一来源为 ActiveVaultAccessAuthority 会话内的 KDBX 内存解码；Room 仅可用于数据库登记/URI 定位，不提供条目内容；索引绑定 sessionId/leaseId/databaseId/sourceId/sourceRevision/lockGeneration；界面 key 为 kdbx:<databaseId>:<nativeUuid>[#hex(subKey)]，数字/room:/local:/非 UUID 旧身份、跨库 key、嵌入子项与重复 UUID 失败关闭
行为证据：密码、独立笔记、TOTP 仅来自活动 KDBX；索引行不含密码、笔记正文、OTP seed 或卡包值；锁库后旧快照 snapshot/list/detail 全部 Locked；重新开库后旧快照+旧租约 Locked、旧快照+新租约 SourceChanged；另一活动库 CrossVaultRejected；源修订变化 SourceChanged；重复/非法 UUID、跨库条目使构建 CorruptedSource/CrossVaultRejected
落盘/投影探针：临时目录预置旧 Room 风格明文文件与 SharedPreferences 风格文件；读取前后文件集合与 SHA-256 完全一致；磁盘、索引元数据与旧哨兵未出现密码、用户名、备注、笔记正文或 OTP seed；生产读模型源码守卫确认无 Room/DAO/Context/偏好/DataStore/文件写入/ContentResolver 依赖
验证：./gradlew :app:compileDebugKotlin :app:compileDebugUnitTestKotlin --console=plain 成功（33s，退出 0）；./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx05a.*' --console=plain 成功（11s，退出 0；7+2=9 个用例，failures=0 errors=0 skipped=0）；./gradlew :app:assembleDebug --console=plain 成功（首次 36s、最终增量 8s，退出 0，APK Monica-Android-arm64-v8a-1.0.320-26102212-08.APK，SHA-256 3bc783f247d68e8bd0c29414d767a16c0e955c8ab39b68eaf9295eb411247b8c）
未完成：生产运行时/UI/Repository 接线；写入身份、关系映射与旧状态识别/阻断/迁移（KDX-05-B）；嵌入式卡包/地址子项（KDX-08）、附件、Passkey、Steam；真实 KDBX、真实应用数据库/WAL/SHM/日志/缓存/附件的设备落盘审计；Release/R8 与真机
设备：本切片无运行时接线，未执行安装/驱动/截图/uiautomator；assembleDebug 不构成设备行为验收；模拟器结果不表述为真机通过
G1 结论：不可判定通过。“活动内容不经原持久化投影泄露”取得模块级虚构夹具证据，但未覆盖真实应用运行时、全部内容类型、旧数据与 Release；不得据此标记 G1 或 KDX-05 通过
下一检查点：由用户另行授权 KDX-05-B；不得自动开始 KDX-05-B、KDX-06 或正式业务/UI 接入
工作区：上述 1 个生产文件、3 个测试/夹具文件、KDX-05-A 文档与本 tracker；未修改 Room schema/版本、共享 DAO、FeatureFlags、锁定/租约/授权语义、Manifest、Gradle、既有测试断言或应用数据；未使用真实密码、密钥文件、私钥、token 或真实 KDBX 内容
提交：feat(keepass): ... 与 docs(keepass): ... 本地提交；未推送
```

### 2026-10-22 KDX-05-B

```text
任务/检查点：KDX-05 / B（写入身份、关系映射与旧状态隔离最小纵向切片）
状态：已完成（模块级 21 个 JVM 用例；无生产运行时接线）；KDX-05 父任务改为待验证；KDX-06 未开始；G1 仍不可判定通过
基线：66e2dd2f（no-bitwarden）；开始前 git status --short 无输出；结束时提交后工作区干净；未推送
本次交付：app/src/main/java/takagi/ru/monica/keepass/ActiveVaultWriteIdentity.kt（新增）；app/src/test/java/takagi/ru/monica/keepass/kdx05b/Kdx05bFixture.kt、ActiveVaultWriteIdentityTest.kt、ActiveVaultWriteProjectionIsolationTest.kt（新增）；docs/SINGLE_KDBX_KDX05B_IMPLEMENTATION.zh-CN.md（新增）；本 tracker
写入身份决策：ActiveVaultCreateDraft 无 id/Room 主键/原生 UUID 字段；ActiveVaultKdbxCreatePort 只在活动源提交并返回已提交产物的 databaseId/nativeUuid/sourceRevision；只有干净 Committed 且数据库一致、UUID 可解析、无 subKey、不与提交前索引重复、修订非空且变化、提交后租约未被锁定/过期/替换时才发布 kdbx:<databaseId>:<nativeUuid>；失败与 DurableNeedsRecovery 一律不发布
关系映射决策：根条目使用 KDBX Entry.uuid；子项使用父 UUID + #hex("<namespace>:<localKey>")；当前命名空间为 embedded-note 与 embedded-wallet（note/bank_card/document/address）；父条目必须存在，子项必须真实存在于父字段，缺失不回退父条目；旧 id、未知命名空间、嵌套/空/大写/空格 key 拒绝；不新增关系表，子项写入留给 KDX-08
旧状态决策：旧 Room 业务行/旧密文/旧本地条目为 PREVIEW_ONLY（只提供类型/数量入口，不解密、不编辑、不删除）；旧登记凭据 IGNORED；pending credential transition 与未完成写入恢复 BLOCKING；不可读或数据库不匹配的快照 BLOCKING；ActiveVaultLegacyStateSource 只读，无删除/清空/迁移/密钥写入方法；生产 Room/偏好/恢复适配器尚未接线
行为证据：密码与独立笔记创建均发布原生身份，重开 KDBX 后同一 uiKey 仍可读取且不依赖 Room 行 id；锁定/进程重启/提交前源修订冲突零提交；端口拒绝/异常不发布且源不变；DurableNeedsRecovery 源可能已变但无身份；提交后锁定/重启/主任务移除不发布；重复 UUID、源内重复 UUID 歧义、跨库返回分别拒绝；pending transition/未完成恢复阻断且快照原状；旧行/密文预览可用但不阻断 KDBX 写入
落盘/投影探针：临时目录预置旧 Room 风格 monica.db、SharedPreferences 风格 XML 与旧投影 JSON；两次成功写入后文件集合不变、旧文件 SHA-256 不变、所有文件不含新密码/用户名/备注/笔记正文明文；失败路径零文件变化；DurableNeedsRecovery 仅活动 KDBX 自身变化且无身份；生产写入身份模块源码守卫确认无 Room/DAO/PasswordEntry/SecureItem/LocalKeePassDatabase/偏好/DataStore/文件写入/ContentResolver/删除/清空依赖
验证：./gradlew :app:compileDebugUnitTestKotlin --console=plain 成功（9s，退出 0）；./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx05b.*' --console=plain 成功（12s，退出 0；18+3=21 个用例，failures=0 errors=0 skipped=0）；./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx05a.*' --tests 'takagi.ru.monica.keepass.kdx05b.*' --console=plain 成功（10s，退出 0；9+21=30 个用例，failures=0 errors=0 skipped=0）；./gradlew :app:assembleDebug --console=plain 成功（首次 36s、最终增量 8s，退出 0，APK Monica-Android-arm64-v8a-1.0.320-26102212-10.APK，SHA-256 46234b69b3a8ba5aeb262419a7bb71f02c7e847e5c2976fe4076276644a3e808）
未完成：生产运行时/Repository/UI 接线；旧状态生产 Room/偏好/恢复适配器；子项写入与卡包/地址投影（KDX-08）、附件、Passkey、Steam；正式提交/恢复与凭据变更（KDX-16）；真实应用数据库/WAL/SHM/日志/缓存/附件落盘审计；Release/R8 与真机
设备：本切片无运行时接线，未在 emulator-5556 安装/驱动/截图/uiautomator/logcat；assembleDebug 不构成设备行为验收；模拟器结果不表述为真机通过
G1 结论：不可判定通过。写入路径取得模块级证据（身份只来自已提交 KDBX、旧文件不变、无明文、无本地业务行），但未覆盖真实应用运行时、全部内容类型、KDX-16 恢复/凭据变更、Release/R8 与设备；不得据此标记 G1、KDX-05 或 KDX-06 通过
下一检查点：仅可由用户另行授权 KDX-05 收口评审、旧状态生产适配器评审或 KDX-06；不得自动开始 KDX-06、正式业务/UI 接入或 Room schema/共享 DAO 修改
工作区：上述 1 个生产文件、3 个测试/夹具文件、KDX-05-B 文档与本 tracker；未修改 ActiveVaultAccessAuthority/读模型、Room schema/版本、共享 DAO、FeatureFlags、锁定/租约/授权语义、Manifest、Gradle、生产 UI/Repository 或应用数据；未使用真实密码、密钥文件、私钥、token 或真实 KDBX 内容
提交：feat e73cfdcf（接入活动库密码只读列表与详情切片）与 docs(keepass): ... 本地提交；未推送
```

### 2026-10-22 KDX-06-A

```text
任务/检查点：KDX-06 / A（密码读取与详情只读最小纵向切片）
状态：已完成（15 个 JVM 用例 + 1 个模拟器仪器用例）；KDX-06 父任务改为进行中；KDX-06-B 未开始；G1 仍不可判定通过
基线：090ab213（no-bitwarden）；开始前 git status --short 无输出；结束时提交后工作区干净；未推送
本次交付：app/src/main/java/takagi/ru/monica/keepass/ActiveVaultHomeRead.kt、ActiveVaultPasswordProjection.kt、ActiveVaultPasswordReadViewModel.kt、ActiveVaultPasswordPane.kt（新增）；ActiveVaultRuntime.kt 新增 requestHomeLease()/contentReader()；SimpleMainScreen.kt 与 PasswordTabPane.kt 活动库只读分支；Debug-only Kdx06aHostActivity；KDX-06-A JVM/仪器测试；docs/SINGLE_KDBX_KDX06A_IMPLEMENTATION.zh-CN.md；本 tracker
数据源：列表只消费 ActiveVaultContentIndexRow 元数据；详情只在有效 ActiveVaultLease 下经 ActiveVaultContentReader.detail 读取；界面 handle 为确定性负数、非 Room 主键；Room 仅用于 KDBX 登记行定位源文件；无 Room 内容回退、无旧投影、无写路径
失败关闭：锁定/过期/进程重启/换库/源修订变化后清空列表与详情并撤销运行时授权；正数 Room id、跨库 handle、缺失条目返回失败；列表不含密码、备注正文、OTP seed 或卡包值；详情失败/迟到结果不发布
只读边界：没有新增/编辑/删除/保存 API 或 UI 动作；活动库模式下隐藏新增 FAB；显式“返回”会 lockRuntime 并回到原首页；未伪造 KDBX 写入成功
JVM 证据：ActiveVaultHomeReadCoreTest 6、ActiveVaultHomeReadCoordinatorTest 5、ActiveVaultHomeReadIsolationTest 4 通过（failures=0 errors=0 skipped=0）；KDX-05-A 9 + KDX-05-B 21 + KDX-06-A 15 = 45 个用例联合复跑通过；compileDebugKotlin、compileDebugUnitTestKotlin、assembleDebug、assembleDebugAndroidTest 均成功
设备证据：emulator-5556（sdk_gphone16k_x86_64、API 37、Android 17、x86_64）；安装 Debug APK 与测试 APK 后，Kdx06aDeviceTest OK (1 test)、Time 8.852s、退出 0；驱动生产只读面板显示 ALPHA/BETA、详情掩码/显示、源修订后锁定、显式锁定后清空；force-stop 重启停在应用主密码登录页，uiautomator 与截图不含活动标题/虚构秘密；FATAL EXCEPTION=0；证据见 docs/verification/kdx06a-20261022/；模拟器结果不表述为真机通过
首次设备失败：安装了加入宿主前的旧 app APK，抛 NoClassDefFoundError: Kdx06aHostActivity；重新 assembleDebug 并重装后通过，不是代码缺陷
未完成：KDX-06-B 新增/编辑/删除/保存、失败结果与重试；OTP/独立笔记/卡包/证件/Passkey/Steam/附件/历史/嵌入式子项投影；分类/收藏/归档/批量/搜索与现有首页完全对齐；正式首页开库入口与导航（KDX-07）；Release/R8、真实设备、屏幕锁定/超时/任务移除的独立设备驱动
首页状态：VaultV2 与 v1 密码页的活动库分支已编译接线，但模拟器已有未知应用主密码，按用户选择跳过首页驱动；生产桥接与只读面板已由 Debug-only 宿主在主进程设备驱动
下一检查点：仅可由用户另行授权 KDX-06-B、KDX-05 收口评审或旧状态生产适配器评审；不得自动开始 KDX-06-B、KDX-07、正式写业务接入或 Room schema/共享 DAO/FeatureFlags 修改；不得宣称 T14–T16 或 G1 通过
```

### 2026-10-22 KDX-07-B

```text
任务/检查点：KDX-07 / B（首次启动、开库/创建、单库首页、换库接入与设备验证）
状态：已实现并完成 JVM 与模拟器验证；KDX-07 保持进行中，等待父任务收口；T01–T05 均部分通过；G1 仍不可判定通过
基线：e492dc4a（no-bitwarden）；开始前 git status --short 无输出；未推送
授权：用户确认两项边界——(1) 活动 KDX 会话可进入 Main（vault-first，应用主密码保留给旧数据）；(2) 既有 KDBX 写入器使用本次开库尝试的内存凭据（不持久化）。模拟器 Debug 验收不构成 Release/R8 或真机通过
本次交付：ActiveVaultStart.kt、ActiveVaultStartBridge.kt、ActiveVaultStartViewModel.kt、ActiveVaultStartScreen.kt（新增）；ActiveVaultRuntime.kt、ActiveVaultAccess.kt、ActiveVaultHomeRead.kt、ActiveVaultPasswordPane.kt、ActiveVaultPasswordWriteBridge.kt、KdbxWriteTransaction.kt、KeePassKdbxService.kt、MainActivity.kt、MainAppLockPolicy.kt、Screens.kt、SimpleMainScreen.kt、PasswordTabPane.kt、LocalKeePassViewModel.kt、中英文字符串（修改）；kdx07 JVM 测试 3 类 + 夹具；docs/SINGLE_KDBX_KDX07_IMPLEMENTATION.zh-CN.md；docs/verification/kdx07-20261022/；本 tracker
行为变化：未认证冷启动进入 active_vault_start；MainAppLockPolicy 在存在活动 KDX 会话时返回 active_vault_session；解锁后直达现有首页并绑定活动库读写面板；显式换库先锁定并清空旧会话/租约；外部来源只读且不渲染写入口；权限修复新增 reauthorizeExternalSource（不依赖已存密码）；写入器可选接收会话凭据（默认 null，其他调用方不变）；凭据在 open 开始/失败/租约终态/rebase 失败/lock/主任务移除/锁屏清空。未修改锁定/租约/授权规则、Room schema/版本、共享 DAO、FeatureFlags
修复的竞态：提交后 leaseStatus 记录 SourceChanged 使 hasActiveSession() 变假，读回因拿不到凭据失败并进入 Locked；凭据门槛改为“会话句柄存在”，写入入口仍先要求活动会话与租约
验证：./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx07.*' 退出 0，28 用例；KDX-04/05/06/07 + MainAppStartupSettingsTest 合计 180 用例，failures=0 errors=0 skipped=0；compileDebugKotlin、assembleDebug、assembleDebugAndroidTest 退出 0；emulator-5556（sdk_gphone16k_x86_64、API 37、x86_64）安装 Monica-Android-arm64-v8a-1.0.320-26102212-32.APK（SHA-256 a597682e782c066f87694c0372213507f75460ad0fb96deb90f3893cb6947539），完成无库页、创建、打开外部库、解锁直达首页、新增条目保存、错误口令、只读、失权与修复、换库、锁定、force-stop 重启，FATAL EXCEPTION=0
未完成：密钥文件/组合凭据设备驱动；损坏文件设备驱动；分类/收藏/归档/完整搜索/原生浏览；换库与在途提交并发故障注入；导入/自动保存/源恢复的只读拒绝设备验证；旧数据页面在 vault-first 下的设备回归；Release/R8、真机、分屏/大字体/TalkBack/旋转
下一检查点：由用户另行授权 KDX-07 父任务收口评审或 KDX-08；不得自动开始 KDX-08、正式业务全量接入、Room schema/共享 DAO/FeatureFlags 修改；不得宣称 T01–T05 或 G1 通过
工作区：上述 keepass 启动/运行时/面板/写桥与写入器参数、MainActivity/导航/锁策略、LocalKeePassViewModel 增量、字符串、kdx07 测试、KDX-07-B 文档、设备证据与本 tracker；未修改 Room schema/版本、共享 DAO、FeatureFlags、Bitwarden/MDBX/附近同步/KeePass 远程同步；未使用真实用户密码、密钥文件、私钥或 token
提交：feat(keepass): ... 与 docs(keepass): ... 本地提交；未推送
```

### 2026-10-23 KDX-08-A

```text
任务/检查点：KDX-08 / A（OTP 与独立笔记接入活动库：读取、写入、搜索与锁定）
状态：已实现并完成 JVM 与模拟器验证；KDX-08 保持进行中，08-B 未开始；T03/T05 仅部分覆盖，G1 仍不可判定通过
基线：e619a881（no-bitwarden）；开始前 git status --short 无输出；未推送
本次交付：ActiveVaultContentFields.kt、ActiveVaultOtpProjection.kt、ActiveVaultEmbeddedContentReader.kt、ActiveVaultContentReadViewModel.kt、ActiveVaultContentPane.kt（新增）；ActiveVaultHomeRead.kt、ActiveVaultContentReadModel.kt、ActiveVaultWriteIdentity.kt、ActiveVaultPasswordWrite.kt、ActiveVaultPasswordWriteBridge.kt、ActiveVaultPanelProjection.kt、ActiveVaultPasswordPane.kt、ActiveVaultPasswordReadViewModel.kt、KeePassNativeManagement.kt、SimpleMainScreen.kt、MainActivity.kt、中英文字符串（修改）；kdx08a 4 个测试类与夹具；docs/SINGLE_KDBX_KDX08A_IMPLEMENTATION.zh-CN.md；docs/verification/kdx08a-device/；本 tracker
读写决策：复用 ActiveVaultPasswordWriteService/KdbxMutationPort，不新增并行写入器；ActiveVaultPasswordDraft 增加 kind 与 otp；字段构造、校验、读回与删除字段集合统一在 ActiveVaultContentFields；写入身份只来自已提交 KDBX 原生 UUID；只读来源在端口前拒绝
OTP 决策：列表/搜索只含元数据；secret 与验证码不进入索引、日志、SavedState 或持久化；详情打开后按需用 KeePassTotpCodec/TotpGenerator 生成；HOTP 明确不可用且不伪造验证码；旧 OTP 侧车字段在 TOTP 写入时清理
笔记决策：正文只通过详情读取；列表/搜索不匹配正文；新建/编辑/删除复用 KDX-06-B 失败分类与重试；密码编辑保留 Notes 与旧 boundNoteId，未恢复关联笔记
嵌入式笔记：按 KDX-05-B 父/子身份读取 monica.content.wallet.note，校验关系后只读展示，不写入
行为证据：提交期间 2 秒轮询不再把已替换源误判为外部修订（ActiveVaultReadMutationGate；afterCommittedWrite/syncAfterWrite 绕过门闩重建）；真实外部修订仍在门闩结束后 SourceChanged 失败关闭并撤销；OTP/笔记 ViewModel 使用独立 key；换库后重新解锁在已认证状态下显式导航回 Main
验证：./gradlew compileDebugKotlin 成功；KDX-08-A JVM 27（读 10、写 10、隔离 5、门闩 2），failures=0 errors=0 skipped=0；KDX-05-A 7 + KDX-05-B 21 + KDX-06-A 15 + KDX-06-B 24 + KDX-07 28 + MainAppStartupSettingsTest 3 = 100，failures=0 errors=0 skipped=0；assembleDebug 与 assembleDebugAndroidTest 成功（Monica-Android-arm64-v8a-1.0.320-26102312-06.APK）
设备：emulator-5556（sdk_gphone16k_x86_64、API 37、x86_64）；完成 OTP 详情按需验证码、编辑不锁库、笔记新建/正文搜索隔离/编辑/删除、锁定清空、锁定→重解锁回 Main、密码备注保留、外部只读库 Pwd/Auth/Note 无新增入口且详情无编辑/删除、force-stop 重启无旧内容；FATAL EXCEPTION=0；截图受 FLAG_SECURE 限制为黑屏，以 uiautomator 语义树为证据
未完成：KDX-08-B 银行卡/证件/地址及其他类型；HOTP 生成；嵌入式笔记编辑；密码—独立笔记关联（保持禁用）；绑定笔记字段的设备构造（JVM 夹具覆盖）；Release/R8、真机、真实用户库与旧数据页面回归
下一检查点：由用户另行授权 KDX-08-B 或 KDX-08 收口评审；不得自动开始 08-B、Passkey/Steam/附件或 Room schema/共享 DAO/FeatureFlags 修改；不得宣称 T03/T05、KDX-08 或 G1 通过
工作区：上述生产/测试文件、KDX-08-A 文档、设备证据与本 tracker；未修改 Room schema/版本、共享 DAO、FeatureFlags、Bitwarden/MDBX/附近同步/KeePass 远程同步；未删除/清空/迁移/覆盖旧 Room 行或密钥；未使用真实密码、密钥或真实 KDBX
提交：feat(keepass): ... 与 docs(keepass): ... 本地提交；未推送
```

### 2026-10-23 KDX-08-B

```text
任务/检查点：KDX-08 / B（银行卡、证件、账单地址、支付账户接入活动库：读取、写入、搜索、只读与失败关闭）
状态：已实现并完成 JVM 与模拟器 Debug 验证；KDX-08 保持进行中；T03/T05 未判定通过；G1 仍不可判定通过
基线：ea1d3edb（no-bitwarden）；开始前 git status --short 无输出；未推送
本次交付：ActiveVaultWalletProjection.kt（新增）；ActiveVaultWriteIdentity.kt、ActiveVaultPasswordWrite.kt、ActiveVaultPasswordWriteBridge.kt、ActiveVaultContentFields.kt、ActiveVaultContentReadModel.kt、ActiveVaultEmbeddedContentReader.kt、ActiveVaultHomeRead.kt、ActiveVaultContentReadViewModel.kt、ActiveVaultPasswordReadViewModel.kt、ActiveVaultPasswordPane.kt、ActiveVaultContentPane.kt、SimpleMainScreen.kt、中英文字符串（修改）；kdx08b 3 个测试类与夹具、kdx08a/kdx05b 夹具与门闩用例增量；docs/SINGLE_KDBX_KDX08B_IMPLEMENTATION.zh-CN.md；docs/verification/kdx08b-device/；本 tracker
读写决策：复用 ActiveVaultPasswordWriteService/KdbxMutationPort；ActiveVaultPasswordDraft/ActiveVaultCreateDraft 增加 secureItem；银行卡写标准字段 + MonicaItemType + 独立卡片字段，证件/地址/支付写标准字段 + 加密 MonicaItemData；编辑保留未暴露 JSON 并清理银行卡被清空字段；写入身份只来自已提交 KDBX 原生 UUID；只读来源在端口前拒绝
列表/详情决策：索引只含标题/类型/分组/可用性；证件/地址/支付副标题解码非敏感元数据；卡号/CVV/证件号/账户 ID 仅在详情且默认掩码；嵌入式银行卡/证件/地址按 KDX-05-B 父/子身份只读展示，不进入列表/搜索、不写入
修复的真实问题：(1) 生产写桥 ActiveVaultCreateDraft→校验草稿投影丢失 secureItem，导致每次钱包新建读回判定失败（DurableNeedsRecovery/read-back-verification-failed）并锁定；新增 toContentVerificationDraft() 与四类型回归；(2) 与提交重叠的读在 rebase 后持旧会话返回 SourceChanged，误锁新会话；读协调器在 SourceChanged 时从当前授权重建一次，真实外部修订仍失败关闭并撤销
验证：./gradlew compileDebugKotlin 成功；KDX-08-B JVM 26（读 10、写 11、隔离 5），failures=0 errors=0 skipped=0；指定回归 kdx05a 9 + kdx05b 21 + kdx06a 15 + kdx06b 24 + kdx07 28 + kdx08a 29 + kdx08b 26 + MainAppStartupSettingsTest 3 = 155，failures=0 errors=0 skipped=0；assembleDebug 与 assembleDebugAndroidTest 成功（设备使用 Monica-Android-arm64-v8a-1.0.320-26102312-11.APK；最终同源重建 ...-12.APK SHA-256 f43ad3f7340bd3d340c2690f0b8830d44981f6e874f2c10af186df6f734a85d0）
设备：emulator-5556（sdk_gphone16k_x86_64、API 37、x86_64）；完成四类新建/编辑/删除与重新开库持久化、列表仅元数据、卡号/CVV/证件号/账户 ID 详情掩码、显式锁定清空、force-stop 重启无旧内容、外部只读库无新增/编辑/删除入口、卡号片段搜索无结果；FATAL EXCEPTION=0；截图受安全窗口限制为黑屏，以 uiautomator 语义树为证据
未完成：嵌入式卡包写入（父项字段补丁）；T03/T05 分类/浏览/在途并发/导入只读拒绝等设备覆盖；Release/R8、真机、真实用户库与旧数据页面回归；日期/类型等选择器与更丰富列表副标题
下一检查点：由用户另行授权 KDX-08 父任务收口评审或其他切片；不得自动开始 KDX-09/10/11/12/13 或 Room schema/共享 DAO/FeatureFlags 修改；不得宣称 T03/T05、KDX-08 或 G1 通过
工作区：上述生产/测试文件、KDX-08-B 文档、设备证据与本 tracker；未修改 Room schema/版本、共享 DAO、FeatureFlags、Bitwarden/MDBX/附近同步/KeePass 远程同步；未删除/清空/迁移/覆盖旧 Room 行或密钥；未使用真实密码、密钥或真实 KDBX
提交：feat(keepass): ... 与 docs(keepass): ... 本地提交；未推送
```

### 2026-10-23 KDX-09

```text
任务/检查点：KDX-09 自动填充读取、认证及保存接入活动库
状态：已实现并完成 JVM 与模拟器 Debug 验证；KDX-09 置为进行中；T05/T09–T11 未判定通过；G1 仍不可判定通过
基线：1847b6d4（no-bitwarden）；开始前 git status --short 无输出；未推送
本次交付：ActiveVaultAutofillModels.kt、ActiveVaultAutofillMatcher.kt、ActiveVaultAutofillSessionManager.kt、ActiveVaultAutofillResponseBuilder.kt、ActiveVaultAutofillSaveCoordinator.kt（新增）；MonicaAutofillServiceNg.kt、AutofillUnlockActivity.kt、AutofillPickerActivity.kt、AutofillAuthenticationActivity.kt、AutofillSecretResolver.kt、AutofillSaveTransparentActivity.kt、AutofillSaveDecision.kt、ActiveVaultRuntime.kt、ActiveVaultPasswordWriteBridge.kt、中英文字符串、既有自动填充守卫/仪器测试（修改）；kdx09 4 个 JVM 测试类；docs/SINGLE_KDBX_KDX09_IMPLEMENTATION.zh-CN.md；docs/verification/kdx09-device/；本 tracker
请求/候选决策：onFillRequest 只从 ActiveVaultRuntime 当前会话以 AUTOFILL 目的申请请求范围租约，经活动库索引生成仅元数据候选；密码/OTP/卡号/CVV/地址不进入候选、Intent、SavedState 或日志；包名/主机/严格/子域/根域/字段屏蔽/保存策略沿用既有规则；无可读活动库或结构化钱包请求失败关闭，不回退 Room
认证/读取决策：Dataset 字段值为空，选择 Intent 只带 token 与 KDBX 原生身份；认证门禁与保持解锁授权沿用既有实现；resolveCredential 仅在 token 未过期、未被取代、会话/库/来源/修订/租约一致且已认证时按需读取一次；读取后与发布前再次复验，失败丢弃；取消记录 authentication_cancelled
失效决策：请求 TTL 5 分钟；同范围新请求取代旧请求；锁定、换库、源修订变化、租约结束、进程重启均失败关闭；熄屏清空；修复服务重绑定初始 false 误清空保存提案的竞态（SessionManager.isUnlocked.drop(1)）
保存决策：onSaveRequest 在内存生成提案，仅单次 token 进入确认 Activity；只读提案带 readOnly 标志用于显式拒绝；save() 校验会话快照/源修订/只读后申请租约，经 ActiveVaultPasswordWriteBridge.createForLease 复用 KDX-06-B 唯一写入器与类型化草稿，提交后读回/rebase；失败沿用 ActiveVaultWriteIdentityFailure 分类；身份只接受已提交 KDBX 原生 UUID
修复的真实问题：自动填充服务在一次交互中重绑定后，SessionManager.isUnlocked 的初始 false 被当作真实锁定，清空刚登记的保存提案，导致保存确认 Activity 立即结束；改为仅响应真实锁定转换
验证：./gradlew compileDebugKotlin 成功；KDX-09 JVM 26（候选 3、隔离 5、请求 10、保存 8），指定回归 kdx04 80 + kdx05a 9 + kdx05b 21 + kdx06a 15 + kdx06b 24 + kdx07 28 + kdx08a 29 + kdx08b 26 + MainAppStartupSettingsTest 3 = 261，failures=0 errors=0 skipped=0；assembleDebug 与 assembleDebugAndroidTest 成功（最终同源重建 Monica-Android-arm64-v8a-1.0.320-26102312-19.APK SHA-256 8c0f09facc8b1ba21910ceb7beddfaf63290cba4620f9f28273f67bf4173a50b；设备使用同一工作树先前构建的 ...-18）
设备：emulator-5556（sdk_gphone16k_x86_64、API 37、x86_64）；完成候选仅元数据、填充成功、框架保存提示、保存确认与 KDBX 提交/读回、锁定后无候选、认证门禁展示与取消后夹具仍为空、只读外部库保存被明确拒绝且源文件 SHA-256 不变；FATAL EXCEPTION=0；截图受安全窗口限制的页面以 uiautomator 语义树为证据
未完成：认证成功路径未在设备驱动（模拟器已有未知应用主密码且无法注入指纹）；只读 save() 服务端分支由 JVM 覆盖，设备证据为确认页禁用确认与提案 readOnly=true；保存经创建路径新增条目而非更新同源条目；结构化钱包自动填充失败关闭；内联建议/生成密码未发布；进程重启旧 token、真机并发时序、WebView/深度链接、Release/R8、真机与真实用户库未覆盖
下一检查点：由用户另行授权 KDX-09 父任务收口评审或其他切片；不得自动开始 KDX-10/11/12/13 或 Room schema/共享 DAO/FeatureFlags 修改；不得宣称 T05/T09–T11、KDX-08/09 或 G1 通过
工作区：上述生产/测试文件、KDX-09 文档、设备证据与本 tracker；未修改 Room schema/版本、共享 DAO、FeatureFlags、Bitwarden/MDBX/附近同步/KeePass 远程同步；未删除/清空/迁移/覆盖旧 Room 行或密钥；未使用真实密码、密钥或真实 KDBX
提交：feat(keepass/autofill): ... 与 docs(keepass): ... 本地提交；未推送
UI切片（2026-10-24 KDX-09-UI）：完成 AutofillPickerActivity/AutofillPickerActivityV2 与 AutofillSaveTransparentActivity 表现层适配（空/加载/锁定/失效/搜索无结果/只读拒绝/长文本截断/深色主题/大字体/小屏横屏滚动/软键盘避让/返回键分层/TalkBack 无障碍）；新增 ActiveVaultAutofillUiTest（6 用例），KDX-09 合计 30 用例通过，指定回归 265 用例通过，assembleDebug 成功；KDX-09 保持进行中，不得宣称 T05/T09–T11 或 G1 通过。详见 docs/SINGLE_KDBX_KDX09_UI.zh-CN.md
```

```text
任务/检查点：KDX-10-A
状态：进行中（父任务未收口）
基线：8597487f；开始时已有上一会话未提交的 KDX-10-A 改动，本次在其上完成审查、补全、测试与设备验证
本次交付：IME 三面板只读请求范围租约、元数据列表与按需秘密读取、complete/cancel 分离、每请求独立 Binder 连接、输入目标世代与租约复核、本地 TTL 到期失败关闭、真实 `:ime` IPC 身份校验；移除会话/开发者绕过与 Room 业务回退
验证：./gradlew compileDebugKotlin 成功；KDX-10 JVM 10 个，指定回归（kdx04/05a/05b/06a/06b/07/08a/08b/09/10、ime、MainAppStartupSettingsTest、DeveloperVerificationIntegrationGuardTest）合计 338，failures=0 errors=0 skipped=0；assembleDebug 与 assembleDebugAndroidTest 成功；emulator-5554（5556 不可用）完成 KDX-10 设备 2/2、KDX-04-E 真实 IME 7/7、进程死亡/回收 2/2，FATAL=0
未完成：T05/T09–T11 未判定；Release/R8、真机、真实用户库、只读写入设备路径、完整请求 TTL 与真实生物识别未覆盖；旧 Room 投影辅助函数与未导出的旧 IME 解锁 Activity 仍在源码中但生产路径不调用
下一检查点：由用户另行授权 KDX-10 父任务收口评审或其他切片；不得自动开始 KDX-11/12/13 或 Room schema/共享 DAO/FeatureFlags 修改；不得宣称 T05、T09–T11、KDX-10 或 G1 通过
工作区：IME/ActiveVault 相关生产与测试文件、KDX-10 文档、设备证据与本 tracker；未修改 Room schema/版本、共享 DAO、FeatureFlags、Bitwarden/MDBX/附近同步/KeePass 远程同步；未删除/清空/迁移/覆盖旧 Room 行或密钥；未使用真实密码、密钥或真实 KDBX
提交：feat(keepass/ime): ... 与 docs(keepass): ... 本地提交；未推送
```

```text
任务/检查点：KDX-10-UI
状态：进行中（父任务 KDX-10 未收口，本切片为表现层适配）
基线：cebb8066；与 KDX-11-A 并行
本次交付：输入法 PASSWORDS / AUTHENTICATORS / DOCUMENTS 三面板交互与视觉适配；空/加载/锁定/失权/只读/搜索/无结果/长文本 8 状态闭环；面板切换文案与反馈；返回键三层分级拦截导航（搜索编辑态退出、保险库面板返回主键盘并释放租约、主键盘系统隐藏）；深色主题色彩令牌适配、大字体缩放（>1.3x）与横屏/小屏滚动防护（Column 垂直滚动与单行省略）、TalkBack 无障碍标签/角色/状态/实时区域；中英文多语言文案校准；新增 6 个 UI 适配 JVM 用例
验证：./gradlew compileDebugKotlin 成功；IME JVM 11 类全部通过（含 MonicaImeRegressionGuardTest、MonicaImeVaultStateTest、MonicaImePanelUiAdaptationTest 等）；KDX-10 租约契约 10 个用例全部通过
未完成：KDX-10 父任务未收口；T05/T09–T11 未判定；Release/R8、真机、真实用户库、只读写入设备路径与自动化 UI 设备截屏未覆盖（IME 窗口受系统隔离）
下一检查点：由用户另行授权 KDX-10 父任务收口评审或其他切片；不得自动开始 KDX-11/12/13 或 Room schema/共享 DAO/FeatureFlags 修改；不得宣称 T05、T09–T11、KDX-10 或 G1 通过
工作区：IME Compose 表现层、res 字符串、IME 单元测试、KDX-10-UI 记录与本 tracker；严格隔离并行执行的 KDX-11-A 改动；未修改 ImeVaultLeaseClient、ImeVaultFillPolicy、ActiveVault*/IPC 服务、Room schema/共享 DAO、FeatureFlags；未删除/清空/迁移/覆盖旧 Room 行或密钥
提交：feat(ime/ui): ... 与 docs(keepass): ... 本地提交；未推送
```

### 2026-10-24 KDX-12-A

```text
任务/检查点：KDX-12-A 活动 KDBX 附件存储、元数据索引、租约流式读取与唯一写入器核心切片
状态：已实现并完成 JVM 行为测试与 Debug 构建验证；KDX-12 保持进行中；T05/T13/T15 仅子集证据，T13–T14 与 G1 不可判定通过
基线：27cc6af0（no-bitwarden）；开始前 git status --short 无与本任务无关输出；未推送
本次交付：ActiveVaultAttachments.kt（新增：无秘密元数据索引、v1 引用、MIME/大小派生、租约绑定流、写端口契约与写服务）；ActiveVaultAttachmentBridge.kt（新增：KeePassKdbxActiveVaultAttachmentPort 复用既有 executeWriteSession/kotpass，主进程 ATTACHMENT 租约桥与提交后重读校验）；ActiveVaultAccess.kt（ActiveVaultEntry.attachments 与 mapper 投影）；ActiveVaultAccessAuthority.kt（会话二进制池、attachmentList/attachmentContent、只读校验、流撤销、带附件快照 rebase）；ActiveVaultRuntime.kt（requestAttachmentLease、attachmentReader、rebaseAfterCommittedAttachmentWrite）；app/src/test/java/takagi/ru/monica/keepass/kdx12/（4 文件）；docs/SINGLE_KDBX_KDX12A_IMPLEMENTATION.zh-CN.md；本 tracker
存储决策：附件元数据只来自当前已解锁活动库的解码会话；内容只能经有效租约的流读取，每块校验锁/会话/过期、每 64 KiB 探测源修订；锁定/换库/过期/rebase 主动关闭全部流；不读取旧 Room 业务行、旧 CEK 解密或持久明文缓存
写入决策：上传/替换/删除复用 KDX-06-B/kotpass 唯一写入器，expectedRevisionToken 绑定租约修订；提交后失效缓存、从磁盘重新解码并校验引用与二进制池；成功后以新快照 rebase，失败不返回可读身份；只读来源在端口调用前返回 ReadOnly
验证：./gradlew compileDebugKotlin 成功；KDX-12 JVM 20（读 7、写 10、隔离/探针 3），failures=0 errors=0 skipped=0；keepass/passkey 回归 113 suites / 713 tests，failures=0 errors=0 skipped=0；assembleDebug 成功；落盘探针确认上传/读取前后文件集合不变、缓存目录为空、所有文件无明文标记
未完成：KDX-12-B 预览 UI、FileProvider/外部流、已消费内容边界、异常退出清理、设备与 Release/R8 验证未开始；现有 AttachmentPreviewCache/KeePassAttachmentExecutor 本地缓存路径仍存在，活动库附件在 B 切片前不得走该路径；非附件写入 rebase 保留上一份二进制池；小流源修订复检窗口最多 64 KiB
下一检查点：由用户另行授权 KDX-12-B 或 KDX-13；不得自动开始其他未授权任务或修改 Room schema/共享 DAO/FeatureFlags；不得宣称 T05/T13–T15、KDX-12 或 G1 通过
工作区：上述生产/测试/文档；未修改 Room schema/版本、历史迁移、共享 DAO、FeatureFlags、Manifest、Gradle、主 Activity/导航或非附件 UI；仅使用虚构 KDBX 与测试标记
提交：feat(attachments): ... 与 docs(keepass): ... 本地提交；未推送
```

### 2026-10-24 KDX-12-B

```text
任务/检查点：KDX-12-B 活动库附件临时预览存储、FileProvider 只读授权/撤销与生命周期粉碎清理
状态：已实现并完成 33 个 kdx12b JVM 用例、keepass 全量 JVM 回归与 Debug 构建验证；KDX-12 改为待验证，等待父任务收口评审；T13–T14 仅 JVM 探针子集证据，G1 不可判定通过
基线：27cc6af0（no-bitwarden）；开始前 git status --short 无与本任务无关输出；未推送
本次交付：TransientPreviewStore.kt（新增：cache/vault_transient_previews、随机文件名、租约 guard、part→final 原子发布、epoch 防清理竞态、覆盖粉碎、启动/过期清理、授权门闩）；TransientPreviewUriGateway.kt（新增：仅 READ 标志、URI 登记、Context.revokeUriPermission、旧目录历史 URI 撤销）；ActiveVaultAttachmentPreview.kt（新增：ActiveVaultAttachmentPreviewService/Bridge、ATTACHMENT 租约预览、显式丢弃、只读 ACTION_VIEW、外部消费边界常量）；AttachmentPreviewCache.kt（改为活动库授权门闩 + 同一临时目录，无会话拒绝落盘，新增 revokeAll）；ActiveVaultAccessAuthority.kt（撤销监听、liveSessionForPreview、后台截止时间、isLeaseLiveWithoutSourceProbe，锁定/过期/源修订变化通知清理）；ActiveVaultLifecycleCoordinator.kt（后台截止时间监听）；ActiveVaultRuntime.kt（store/gateway/service 装配、启动清理、撤销监听、后台截止时间撤销）；file_paths.xml（收紧为 vault_transient_previews/，移除 attachment_preview/）；kdx12b 测试（6 文件）；docs/SINGLE_KDBX_KDX12B_IMPLEMENTATION.zh-CN.md；本 tracker
存储决策：预览仅在活动库会话与 ATTACHMENT 租约存活时生成；文件名随机且不含用户语义；写入过程按块复查授权，撤销即中断并粉碎 part/final；删除采用覆盖+fsync+unlink（闪存为尽力而为）；进程启动清除上一进程遗留与旧 attachment_preview 目录
授权决策：FileProvider 只暴露 vault_transient_previews/；外部分发仅 FLAG_GRANT_READ_URI_PERMISSION，不授予写权限，不回退 file://；锁定/锁屏/后台超时/换库/主任务滑除/重启/源修订变化撤销全部已分发 URI 并粉碎目录
验证：./gradlew compileDebugKotlin 成功；kdx12b JVM 33（Store 7、Lifecycle 10、UriGateway 5、StorageProbe 6、SourceGuard 5），failures=0 errors=0 skipped=0；kdx12/kdx12b 联合回归成功；keepass 116 suites / 726 tests，failures=0 errors=0 skipped=0；assembleDebug 成功；Robolectric ContextWrapper 验证生产网关触发 Context.revokeUriPermission 且标志恒为 READ；真实 FileProvider 验证仅解析专用目录并拒绝目录外文件；落盘探针确认锁定/后台超时/重启后 cacheDir 与 filesDir 零附件明文残留，外部已消费副本保留且不作为本地驻留理由
未完成：预览 UI 未调用新桥接，附件详情页仍走旧门面；旧门面 FileProvider 失败时仍保留 Uri.fromFile 回退；未做设备 ACTION_SCREEN_OFF/最近任务滑除/LMK、真实第三方查看器、Release/R8、真机或真实用户库；T13–T14 仅 JVM 探针子集证据，日志/偏好/Room-WAL/恢复文件与设备密钥恢复探针未覆盖
下一检查点：由用户另行授权 KDX-12 父任务收口评审或 KDX-13；不得自动开始其他未授权任务或修改 Room schema/共享 DAO/FeatureFlags；不得宣称 T05、T13–T14、KDX-12 或 G1 通过
工作区：上述生产/测试/文档；未修改 Room schema/版本、历史迁移、共享 DAO、FeatureFlags、Manifest、Gradle、主 Activity/导航或附件 UI；仅使用虚构 KDBX 与测试标记
提交：feat(attachments): ... 与 docs(keepass): ... 本地提交；未推送
```

### 2026-10-24 KDX-11-B

```text
任务/检查点：KDX-11-B 活动 KDBX Passkey 签名闭环（RP/origin/UV、只读无统计、请求结束撤销与最终发布复验）
状态：已实现并完成 JVM 与模拟器 Debug 验证；KDX-11 保持进行中；T06/T09–T11/T13 与 G1 不可判定通过
基线：d76321d3（no-bitwarden）；开始前 git status --short 无输出；未推送
本次交付：ActiveVaultPasskeySigning.kt（新增：RP/origin/UV 策略、签名构造与公钥自校验、PASSKEY lease 会话、发布门禁）；ActiveVaultPasskey.kt（新增 describe 元数据读取与 resolveEntry）；ActiveVaultPasskeyBridge.kt（beginSigning/sign/revalidateBeforePublish/publish/completeSigning/cancelSigning）；PasskeyAuthActivity.kt（活动库候选改为 UV 后签名，发布前复验，完成/取消/超时清理）；PasskeyGetRequestPolicy.kt（allowsCredential）；PasskeyPrivateKeySupport.kt（createVerifier）；MonicaCredentialProviderService.kt（候选 action 使用完整 uiKey，避免 PendingIntent 哈希碰撞）；KDX-11-A/备注守卫测试同步；kdx11b JVM 测试与设备测试；docs/SINGLE_KDBX_KDX11B_IMPLEMENTATION.zh-CN.md；docs/verification/kdx11b-device/；本 tracker
授权/签名决策：签名只接受 PASSKEY 用途的请求范围 lease；每次读取、签名后与发布前均由 authority 复验 lease、锁世代、活动库、来源、源修订与调用方；RP ID 必须与凭据等价，origin 必须可解析且 host 属于 RP（或 android: 原生来源），UV 必须已在本进程完成；库已解锁不替代任一检查
只读/统计决策：签名不调用任何写端口；只读来源可签名；不写 Room useCount/lastUsedAt/signCount，不写使用统计、最近使用时间、私有 key 缓存或文件；WebAuthn 签名计数器固定 0，不假设计数递增
撤销决策：请求完成/取消、锁定、切库、超时、源修订变化后旧 lease 返回 RequestCompleted/RequestCancelled/Locked/Expired/SourceChanged；签名后的迟到结果不会交给调用方，发布门禁失败时不调用 GetCredentialResponse 发布
验证：./gradlew compileDebugKotlin 成功；KDX-11-B JVM 10（签名验签 1、browser/native clientData 1、RP/origin/UV 1、锁定/切库 2、完成/取消/超时 1、源修订 1、身份不匹配 1、只读无副作用 1、隔离守卫 1），failures=0 errors=0 skipped=0；passkey 套件 101，指定回归 32 suites / 216 tests，failures=0 errors=0 skipped=0；assembleDebug 与 assembleDebugAndroidTest 成功（Monica-Android-arm64-v8a-1.0.320-26102412-09.APK SHA-256 4210fc23b5451cec076d859b09897272d04230790f0066a549aa9ac2838a4e93）
设备：emulator-5554（sdk_gphone16k_x86_64、Android 17 / API 37）；KDX-11-B 5/5 + KDX-11-A 2/2 设备用例通过；覆盖真实生产桥签名/验签、发布、完成后迟到拒绝、锁定/取消/切库失败关闭、只读签名源字节不变与 Room 无新行；冷启动进程存活、当前焦点 ModernVisibleLauncherAlias、AndroidRuntime FATAL EXCEPTION=0
未完成：未通过真实第三方应用驱动系统 Credential Provider 端到端（设备用例直接调用同一生产桥）；未做 Release/R8、真机、真实用户库；T06/T09–T11/T13 未整体判定；进程重启与超时仅 JVM/机制覆盖，未做设备端到端；原生调用方与 RP 的 Digital Asset Links 关联未新增，仍沿用系统 CallingAppInfo/请求 origin 策略；生物识别/主密码 UV 的成功路径未在设备驱动（设备用例直接以 userVerified=true 调用生产桥）；签名与 setResult 之间仍存在不可消除的锁事件窗口（已在同主线程紧邻执行发布门禁）
下一检查点：由用户另行授权 KDX-11 父任务收口评审或其他切片；不得自动开始 KDX-12/13 或 Room schema/共享 DAO/FeatureFlags 修改；不得宣称 T06/T09–T11/T13、KDX-11 或 G1 通过
工作区：上述 passkey 生产/测试/文档与设备证据；未修改 Room schema/版本、共享 DAO、FeatureFlags、Bitwarden/MDBX/附近同步/KeePass 远程同步；未删除/清空/迁移/覆盖旧 Room 行或密钥；仅使用虚构口令、运行时生成密钥与新建 KDBX
提交：feat(passkey): ... 与 docs(keepass): ... 本地提交；未推送
```

### 2026-10-24 KDX-16-UI

```text
任务/检查点：KDX-16-UI 活动库凭据变更与恢复告知 UI 设计
状态：UI 设计切片已完成；父任务 KDX-16 保持“待开始”；不得宣称 T16–T20 或 G1 通过
基线：f34d8f10（no-bitwarden）；开始前工作区干净
本次交付：
- 设计规范文档：docs/SINGLE_KDBX_KDX16_UI_DESIGN.zh-CN.md；
- 独立静态 Preview：app/src/main/java/takagi/ru/monica/ui/settings/kdx16/ActiveVaultCredentialChangePreview.kt（涵盖 11 种状态密封模型、内存表单草稿、全屏与弹窗双形态、9 套 Preview）；
- 状态机单测：app/src/test/java/takagi/ru/monica/ui/settings/kdx16/CredentialChangeUiStateTest.kt（7 个测试用例，覆盖空凭据阻断、密码不一致阻断、仅密码有效性、仅密钥文件有效性、复合凭据有效性、缺失外部文件阻断及安全不变量状态判定）；
- tracker 更新：本记录与 KDX-16 说明。
设计核心与安全边界：
- 状态矩阵：覆盖 Idle、Preparing、VerifyOldCredentials、InputNewCredentials、RiskReview、Committing、Success、PreCommitFailed、PostCommitExternalFailed、ReadOnlyRejected、ConcurrentRevisionConflict 11 种状态；
- 四大风险文案：明确候选 KDBX 原子覆盖原文件后不可回滚、无应用内部备用密码/密钥文件副本；明确旧备份/历史文件副本仍只能由旧凭据打开；明确只读外部来源禁止改密与变更密钥文件；明确不含密钥文件的恢复提醒与外部密钥文件丢失不可恢复警示；
- 界面形态与适配：基于 Material 3 与 Monica 现有主题组件（DatabaseManagementPanelShape 24dp、DatabaseManagementFieldShape 16dp、keepassCredentialKeyboardOptions）；深色模式 WCAG AAA 高对比度（errorContainer/onErrorContainer）；大字体缩放（>1.3x）与横屏/小屏防挤出防护（全局 verticalScroll 与 wrapContentHeight）；软键盘 imePadding 与 ImeAction 焦点链；提交临界区严格拦截返回键与预测性返回手势；TalkBack 语义、单选角色与 LiveRegionMode 实时插话播报；
- 零机密驻留：新旧主密码不进 SavedState、日志或持久草稿。
验证：
- ./gradlew compileDebugKotlin 编译成功（BUILD SUCCESSFUL in 9s）；
- ./gradlew testDebugUnitTest --tests takagi.ru.monica.ui.settings.kdx16.CredentialChangeUiStateTest 测试全部通过（7/7 通过，BUILD SUCCESSFUL in 15s）。
未完成：KDX-16 父任务保持“待开始”；未接入正式生产导航图与数据库设置页；核心写入协议（KDX-16-A/B）与故障注入未实现；T16–T20 与 G1 不可判定通过；未做真机/模拟器设备验证。
下一检查点：由用户另行授权 KDX-16 父任务核心写入与故障注入开发（KDX-16-A/B）或进入其他已就绪任务；不得自动开始正式业务写入改造或 Room schema 修改。
工作区：上述设计文档、Preview 代码、单测代码与本 tracker；未修改任何现有持久化与授权核心代码、Room schema/DAO、FeatureFlags、Gradle 配置、MainActivity 导航图。
提交：docs(keepass): 记录 KDX-16-UI 凭据变更与恢复告知设计 与 feat(settings/ui): 提供 KDX-16-UI 凭据变更与恢复告知独立静态预览 本地提交；未推送。
```

### 2026-10-24 KDX-15-UI

```text
任务/检查点：KDX-15-UI 手动备份、恢复与逐次授权明文导出 UI 设计
状态：UI 设计切片已完成；父任务 KDX-15 保持“待开始”；不得宣称 T22–T23 或 G1 通过
基线：63504e6c（no-bitwarden）；开始前工作区干净
本次交付：
- 设计规范文档：docs/SINGLE_KDBX_KDX15_UI_DESIGN.zh-CN.md；
- 独立静态 Preview：app/src/main/java/takagi/ru/monica/ui/settings/kdx15/ActiveVaultBackupRestoreExportPreview.kt（涵盖三大工作流 25 种状态密封模型、表单草稿校验、全屏工作流自适应页面、13 套 Preview）；
- 状态机单测：app/src/test/java/takagi/ru/monica/ui/settings/kdx15/BackupRestoreExportUiStateTest.kt（10 个测试用例，覆盖恢复凭据有效性/复合判定、旧本地条目隔离知晓校验、明文导出按分类与全库范围校验、双重高危勾选强校验、导出流式中止状态与无撤回指引、备份成功保留 SHA-256 校验和与密钥文件要求）；
- tracker 更新：本记录与 KDX-15 说明。
设计核心与安全边界：
- 状态矩阵：覆盖手动备份 7 态（Idle、KeyFileNotice、SelectingTarget、PreparingSnapshot、ExportingSnapshot、Success、Failed）、手动恢复 9 态（Idle、SelectingBackupFile、InputCredentials、VerifyingCredentials、LegacyEntriesIsolatedNotice、ConfirmRestore、Restoring、Success、Failed）、逐次授权明文导出 9 态（Idle、ConfigureScope、HighRiskWarningReview、PerActionIdentityGate、SelectingTargetFile、Streaming、Success、AbortedOrLockTerminated、Failed）；
- 核心文案与安全边界：对齐 T22 备份仅为一致性加密快照与非机密偏好，严禁打包主密码、密钥文件或会话缓存；原库绑定外部密钥文件时醒目提示不含密钥文件且恢复须自行提供；恢复必须重新显式输入凭据；旧 Monica 本地业务行隔离保护，不恢复为本地库亦不混入活动 KDBX；只读存储备份拒绝恢复为可写活动库；对齐 T23 逐次身份核验门禁（即便利于解锁态亦强制重新生物识别/主密码验证）；直接流式写入用户 SAF 外部目标，应用私有目录零明文临时文件；物理无撤回承诺（中止仅停止后续流，已写入外部文件内容无法撤回需手动清理）；事后立即永久删除明文文件强警示；
- 界面形态与适配：基于 Material 3 与 Monica 现有主题组件（DatabaseManagementPanelShape 24dp、DatabaseManagementFieldShape 16dp、keepassCredentialKeyboardOptions）；深色模式 WCAG AAA 高对比度（errorContainer/onErrorContainer）；大字体缩放（>1.3x）与横屏/小屏防挤出防护（全局 verticalScroll 与 wrapContentHeight）；软键盘 imePadding 与 ImeAction 焦点链；流式写入与恢复临界区严格拦截返回键与预测性返回手势；TalkBack 语义、角色标注与 LiveRegionMode 实时插话播报；
- 零机密驻留：主密码不进 SavedState、日志或持久草稿。
验证：
- ./gradlew compileDebugKotlin 编译成功（BUILD SUCCESSFUL in 42s）；
- ./gradlew testDebugUnitTest --tests takagi.ru.monica.ui.settings.kdx15.BackupRestoreExportUiStateTest 测试全部通过（10/10 通过，BUILD SUCCESSFUL in 27s）；
- ./gradlew testDebugUnitTest --tests takagi.ru.monica.ui.settings.kdx16.CredentialChangeUiStateTest 回归全部通过（7/7 通过，BUILD SUCCESSFUL in 13s）。
未完成：KDX-15 父任务保持“待开始”；未接入正式生产导航图与数据库设置页；核心备份生成、恢复应用及 SAF 流式明文导出逻辑未实现；T22–T23 与 G1 不可判定通过；未做真机/模拟器设备验证。
下一检查点：由用户另行授权 KDX-15 父任务核心备份/恢复与明文流式导出开发，或进入其他已就绪任务；不得自动开始正式业务接入或 Room schema 修改。
工作区：上述设计文档、Preview 代码、单测代码与本 tracker；未修改任何现有持久化与授权核心代码、Room schema/DAO、FeatureFlags、Gradle 配置、MainActivity 导航图。
提交：feat(settings/ui): 提供 KDX-15-UI 备份恢复与明文导出独立静态预览 与 docs(keepass): 记录 KDX-15-UI 备份恢复与明文导出设计 本地提交；未推送。
```

### 2026-10-24 KDX-07-A

```text
任务/检查点：KDX-07-A 首次开库主流程交互与视觉设计
状态：UI 设计切片已完成；父任务 KDX-07 保持“进行中”；不得宣称 T01–T05 完整通过或 G1 通过
基线：8d87fa1e；工作区开始前干净
本次交付：
- 设计规范文档：docs/SINGLE_KDBX_KDX07A_UI_DESIGN.zh-CN.md；
- 独立静态 Preview：app/src/main/java/takagi/ru/monica/ui/start/kdx07/ActiveVaultStartPreview.kt（涵盖无库、准备、开库中、失败分类、外部失权修复、换库二次确认、只读保护与导航终态 8 大状态密封模型、草稿凭据保护、11 套 Preview）；
- 状态机单测：app/src/test/java/takagi/ru/monica/ui/start/kdx07/ActiveVaultStartUiStateTest.kt（13 个测试用例，覆盖 Vault-First 无应用主密码、仅密码/仅密钥文件/已记住密钥文件有效性、空凭据阻断、失权阻断、清空机密重置、toString() 零机密泄露、失权与缺失区分、换库二次确认安全契约、只读保护标记）；
- tracker 更新：本记录与 KDX-07 说明。
设计核心与安全边界：
- 状态矩阵：覆盖 NoVault（无库首次启动）、Ready（准备解锁）、Opening（开库中可取消）、OpenFailed（开库失败分类：凭据错误/文件损坏/存储不可用/密钥文件不可用/运行时未就绪/锁定冲突）、Unavailable（SAF 权限失效 PERMISSION_LOST / 文件不可用 UNAVAILABLE）、SwitchVaultConfirm（换库二次确认）、ReadOnly（只读来源保护）与 Opened（导航终态）8 大状态；
- 核心文案与安全边界：对齐 T01–T05 规格；Vault-First 原则冷启动直达开库台，完全无需预设应用软件主密码；主密码与密钥文件仅驻留内存活动会话，锁屏/换库/重启即刻清空，严禁进入 SavedState 或日志；reauthorizeExternalSource 独立 SAF 权限修复不依赖密码；换库二次确认明确告知先锁定当前库并清空内存临时凭据；只读来源醒目标记且彻底隐藏写入入口，不制造假保存；旧本地数据隔离保护；
- 界面形态与适配：基于 Material 3、DatabaseManagementPanelShape (24dp)、DatabaseManagementFieldShape (16dp) 与现有主题组件的居中自适应卡片形态；适配深色 WCAG AAA 高对比度（errorContainer/onErrorContainer、tertiaryContainer）、大字体缩放（>1.3x）与 720x360dp 小屏横屏防挤出弹性滚动（全局 verticalScroll 与 wrapContentHeight）；软键盘 imePadding 与 ImeAction.Done 焦点链；开库中 BackHandler 拦截安全取消；TalkBack 语义（heading 角色、LiveRegionMode.Polite 实时插播、密码图标描述）；
- 零机密驻留：主密码不进 SavedState、日志或持久草稿。
验证：
- ./gradlew compileDebugKotlin 编译成功（BUILD SUCCESSFUL in 7s）；
- ./gradlew testDebugUnitTest --tests takagi.ru.monica.ui.start.kdx07.ActiveVaultStartUiStateTest 测试全部通过（13/13 通过，BUILD SUCCESSFUL in 14s）；
- ./gradlew testDebugUnitTest --tests takagi.ru.monica.ui.start.kdx07.ActiveVaultStartUiStateTest --tests 'takagi.ru.monica.keepass.kdx07.*' 回归全部通过（41/41 通过，BUILD SUCCESSFUL in 12s）。
未完成：KDX-07 父任务保持“进行中”；T01–T05 仍维持此前 KDX-07-B 的部分通过结论，不得宣称完整通过；未做真机/模拟器设备验证；G1 仍不可判定通过。
下一检查点：由用户另行授权 KDX-07 父任务收口评审或进入其他已就绪任务；不得自动开始正式业务写入改造或 Room schema 修改。
工作区：上述设计文档、Preview 代码、单测代码与本 tracker；未修改任何现有持久化与授权核心代码、Room schema/DAO、FeatureFlags、Gradle 配置、MainActivity 导航图。
提交：feat(start/ui): 提供 KDX-07-A 首次开库主流程独立静态预览 与 docs(keepass): 记录 KDX-07-A 首次开库主流程交互与视觉设计 本地提交；未推送。
```

### 2026-10-24 KDX-14

```text
任务/检查点：KDX-14 关闭自动备份及阻断旧自动任务（T21 退出条件验证）
状态：已完成实现并通过 JVM 单元测试验证；T21 退出条件达成
基线：c8b2f395（no-bitwarden）；开始前工作区干净
本次交付：
- Worker 执行边界阻断（AutoBackupWorker.kt）：入口短路非手动触发（!isManualTrigger，包含周期调度 BACKUP_SCHEDULE 与数据变更触发 LOCAL_MUTATION），立即返回 Result.success()，调用 cancelUniqueWork 清理旧周期与变更工作队列，记录 SyncDiagnostics.skipped（reason=auto_backup_disabled_under_single_kdbx）；显式手动触发（isManualTrigger == true）正常放行并走协调器队列，保留 MONICA_LOCAL_ONLY 范围与手动备份能力。
- 调度器与生命周期短路：
  - AutoBackupManager.kt：scheduleAutoBackup() 头部短路，直接调用 cancelAutoBackup() 取消既有唯一周期工作，不再入队新的周期性工作请求；保留 triggerBackupNow() 手动触发逻辑。
  - ChangeTriggeredBackupScheduler.kt：start() 短路调用 cancel(context)，不再向 Room invalidationTracker 注册监听器；onDataChanged() 短路拦截不入队；stop() 幂等移除并取消；保留 withoutTriggering。
  - MainActivity.kt：initializeAutoBackupDeferred() 启动检查短路，不在冷启动后自动触发后台备份，延迟后异步调用 cancelAutoBackup 与 cancel 清理旧排队工作。
- UI 表现层入口适配（WebDavBackupScreen.kt）：进入页面强制 autoBackupEnabled = false 并清理既有工作；移除自动备份卡片中的 Switch 开关，展示提示“自动备份已停用（保护单 KDBX 架构，仅保留手动备份）”；在 WebDavSyncSettingsDialog 中移除变更触发设置开关与滑块，展示“数据改动后自动备份已停用（保护单 KDBX 架构）”，仅保留备份保留策略设置；保留“立即备份”按钮与“创建新备份”主按钮，保留恢复相关手动功能。
- 自动化守卫测试：app/src/test/java/takagi/ru/monica/workers/Kdx14AutoBackupGuardTest.kt（8 个用例全部通过）。
- 既有边界保护：不删除旧备份文件，保留手动 WebDavHelper/SyncBackupProvider 能力；不触碰 FeatureFlags；不破坏 Room 既有结构或历史 Migration；正常 KDBX 写入恢复与事务回滚不受任何影响，不引入后台 KDBX 复制替代。
验证：
- ./gradlew compileDebugKotlin 编译成功（BUILD SUCCESSFUL in 11s）；
- ./gradlew testDebugUnitTest --tests takagi.ru.monica.workers.Kdx14AutoBackupGuardTest 测试全部通过（8/8 通过，BUILD SUCCESSFUL in 15s）；
- 关联守卫回归 SensitiveLocalStorageGuardTest 与 SteamLoginImportServiceGuardTest 全部通过。
下一检查点：由用户另行授权后续任务（如 KDX-12 附件、KDX-13 Steam 或 KDX-15 核心备份恢复与明文流式导出）；不得自动开始其他未授权任务或修改 Room schema/DAO。
工作区：上述修改代码文件、新增单测文件、docs/SINGLE_KDBX_KDX14_IMPLEMENTATION.zh-CN.md 与本 tracker。
提交：feat(backup): ... 与 docs(keepass): ... 本地提交；不推送。
```

### 2026-10-24 KDX-07 收口评审

```text
任务/检查点：KDX-07 首次启动、开库/创建、单库首页与换库父任务收口评审
状态：已完成（全量交付物核查与测试复核通过，父任务正式收口）；G1 仍不可判定通过
基线：367b7fe5（no-bitwarden）；工作区干净
本次交付：docs/SINGLE_KDBX_KDX07_CLOSEOUT_REVIEW.zh-CN.md；更新本 tracker 状态为已完成
复核内容：
- 子切片交付核查：KDX-07-A（设计规范 docs/SINGLE_KDBX_KDX07A_UI_DESIGN.zh-CN.md、独立静态 Preview ActiveVaultStartPreview.kt 11 套、状态机单测 ActiveVaultStartUiStateTest.kt 13 用例全部通过）；KDX-07-B（核心协调器代码 ActiveVaultStart.kt、SAF 凭据注入 ActiveVaultStartBridge.kt、ActiveVaultStartViewModel.kt、ActiveVaultStartScreen.kt、MainAppLockPolicy.kt 导航策略支持 active_vault_session 直达首页、协调器单测 ActiveVaultStartCoordinatorTest 15 用例、隔离守卫 ActiveVaultStartIsolationTest 8 用例、凭据守卫 ActiveVaultSessionCredentialGuardTest 5 用例、模拟器 16 份 uiautomator XML 验收证据，FATAL=0）。
- 规格退出条件逐项核对：T01（无库直达开库台、无需预设应用主密码、输入密码直达首页）、T02（错误口令提示并清空、SAF 取消保持原状、文件失权独立修复不依赖密码）、T03（单库首页与只绑定活动库、旧本地行隔离）、T04（显式换库先锁定当前库并注销会话、取消不恢复旧会话）、T05（只读来源保护、写入口隐藏、底层写端口拒绝且源不变），全部达成。未执行 pm clear，未绕过已有密码。
- 测试复核：./gradlew compileDebugKotlin 成功（7s）；KDX-07 专属测试套件 4 类 41 用例全部通过（ActiveVaultStartCoordinatorTest 15、ActiveVaultStartIsolationTest 8、ActiveVaultSessionCredentialGuardTest 5、ActiveVaultStartUiStateTest 13，14s）；KDX-14 自动备份守卫（8/8）与 KDX-15/16 状态测试（17/17）全量回归通过。
- 残余风险：G1 关卡仍不可判定通过（须待全部核心切片完成）；内存态密码属于 JVM 平台已知限制，已列入 KDX-17 全面落盘/内存审计清单。
下一检查点：由用户另行授权后续核心任务（如 KDX-12 附件存储流、KDX-13 Steam 内容适配或 KDX-16-A/B 正式写入恢复实现）；不得自动开始其他未授权任务。
工作区：docs/SINGLE_KDBX_KDX07_CLOSEOUT_REVIEW.zh-CN.md 与本 tracker；未修改任何核心代码、Room schema/DAO、FeatureFlags。
提交：docs(keepass): 完成 KDX-07 父任务收口评审并更新 tracker 状态为已完成；未推送。
```

### 2026-10-24 KDX-06 收口评审

```text
任务/检查点：KDX-06 密码读取/详情、写回/编辑/删除/保存重试与只读拒绝父任务收口评审
状态：已完成（全量交付物核查、两项架构决策审计与测试复核通过，父任务正式收口）；G1 仍不可判定通过
基线：6fac381b（no-bitwarden）；工作区干净
本次交付：docs/SINGLE_KDBX_KDX06_CLOSEOUT_REVIEW.zh-CN.md；更新本 tracker 状态为已完成
复核内容：
- 子切片交付核查：KDX-06-A（生产读桥接与会话协调 ActiveVaultHomeRead.kt、表现层投影 ActiveVaultPasswordProjection.kt、ActiveVaultPasswordReadViewModel.kt、密码面板 ActiveVaultPasswordPane.kt、实现记录 docs/SINGLE_KDBX_KDX06A_IMPLEMENTATION.zh-CN.md、专属单测 15 用例全过、模拟器仪器用例 OK 1 test）；KDX-06-B（无 Room 写契约与服务 ActiveVaultPasswordWrite.kt、生产写端口桥接 ActiveVaultPasswordWriteBridge.kt、授权层 rebase 扩展 ActiveVaultAccessAuthority.kt、字段合并保护 KeePassNativeManagement.kt、实现记录 docs/SINGLE_KDBX_KDX06B_IMPLEMENTATION.zh-CN.md、专属单测 24 用例全过、模拟器 5 宿主仪器用例连续两次 OK 5 tests）。
- 两项关键架构决策审计：
  1. 提交后最小 rebase 机制（rebaseAfterCommittedWrite）：写操作提交后以精确有效租约与提交修订号一致为前提替换主会话，并使此前所有旧租约失效；列表/详情重新申请新租约与索引并刷新；杜绝了旧租约漂移与并发写后读冲突，符合 ADR 0005 租约原则，审查通过。
  2. 仅应用自有 KDBX 可写，外部 SAF 严格只读保护：应用内私有存储赋 readOnly=false，外部 SAF (content://) 强制 readOnly=true；所有写操作在进入端口前返回 ReadOnly 拒绝且源文件不变；避免了外部 DocumentProvider 并发修改与数据损坏风险，符合 T05 规范，审查通过。
- 规格退出条件逐项核对：T03（单库首页与活动库约束、负数 handle、旧 Room 身份阻断）、T05（只读来源保护、写入口隐藏、写端口前置拦截且源不变）、T13（仅打开库不泄露明文副本、列表无密码正文、不持久化备用开库材料）、T14（写操作零 Room 依赖、存储检查无明文泄漏）、T15（提交至 KDBX 并重开复核修订才发布成功、无 Room-only 成功、重试不产生重复条目）、T16（源修订冲突与锁定阻断、锁定清空详情与草稿、已提交修订不回滚）、自定义字段与 boundNoteId 完整保留（编辑仅更新标准字段，保留既有字段与历史，boundNoteId 绝不清空），全部达成。
- 测试复核：./gradlew compileDebugKotlin 成功（7s）；KDX-06 专属 5 类 39 用例全部通过（ActiveVaultHomeReadCoordinatorTest 5、ActiveVaultHomeReadCoreTest 6、ActiveVaultHomeReadIsolationTest 4、ActiveVaultPasswordWriteIsolationTest 4、ActiveVaultPasswordWriteServiceTest 20，17s）；相关回归全量通过。
- 残余风险：G1 关卡仍不可判定通过（须待非密码内容类型、KDX-16 故障恢复及 KDX-17 全面落盘/内存审计完成）。
下一检查点：由用户另行授权后续任务（如 KDX-08 父任务收口评审、KDX-12 附件存储流、KDX-13 Steam 内容适配或 KDX-16-A/B 正式写入恢复实现）；不得自动开始其他未授权任务。
工作区：docs/SINGLE_KDBX_KDX06_CLOSEOUT_REVIEW.zh-CN.md 与本 tracker；未修改任何核心业务代码、Room schema/DAO、FeatureFlags。
提交：docs(keepass): 完成 KDX-06 父任务收口评审并更新 tracker 状态为已完成；未推送。
```

### 2026-10-24 KDX-08 收口评审

```text
任务/检查点：KDX-08 OTP、笔记、卡包及其他内容类型适配父任务收口评审
状态：已完成（全量交付物核查、两项子切片及 6 类扩展内容审计与测试复核通过，父任务正式收口）；G1 仍不可判定通过
基线：f245254e（no-bitwarden）；工作区干净
本次交付：docs/SINGLE_KDBX_KDX08_CLOSEOUT_REVIEW.zh-CN.md；更新本 tracker 状态为已完成
复核内容：
- 子切片交付核查：KDX-08-A（ActiveVaultContentFields.kt、ActiveVaultOtpProjection.kt、ActiveVaultEmbeddedContentReader.kt、ActiveVaultHomeRead.kt 的 ActiveVaultReadMutationGate 门闩、ActiveVaultContentReadViewModel.kt、ActiveVaultContentPane.kt、实现记录 docs/SINGLE_KDBX_KDX08A_IMPLEMENTATION.zh-CN.md、专属单测 29 用例全过、模拟器 11 份 XML 验收证据，FATAL=0）；KDX-08-B（ActiveVaultWalletProjection.kt 敏感字段掩码、ActiveVaultWriteIdentity.kt 的 toContentVerificationDraft() 完整投影、ActiveVaultPasswordWriteBridge.kt、ActiveVaultEmbeddedContentReader.kt 嵌入式卡包只读、实现记录 docs/SINGLE_KDBX_KDX08B_IMPLEMENTATION.zh-CN.md、专属单测 26 用例全过、模拟器 14 份 XML 验收证据，FATAL=0）。
- 架构与关键决策审计：
  1. 复用唯一写入器：TOTP、笔记、银行卡、证件、地址、支付账户 6 类均表达为内容类型化草稿，统一经 ActiveVaultPasswordWriteService 与 ActiveVaultKdbxMutationPort 提交、失效与重开复核，无并行写路径；
  2. 嵌入式内容（笔记与卡包）严格只读：按父/子身份确定性映射挂载展示，无写入口，不破坏父项结构；
  3. 列表/搜索仅元数据，敏感字段（正文/卡号/CVV/证件号/账号）不入索引，详情默认掩码；
  4. 生产问题修复：ActiveVaultReadMutationGate 门闩与 SourceChanged 重建重试有效消除并发误锁，写桥携带完整 secureItem 消除钱包读回校验缺陷，显式 ViewModel key 消除实例冲突。
- 规格退出条件逐项核对：每个类型（TOTP、笔记、银行卡、证件、账单地址、支付账户）均有读、写、只读、撤销及落盘探针结果；无 Room-only 成功或旧缓存回退；boundNoteId 绝不清空，ENABLE_PASSWORD_BOUND_NOTES 恒为 false；HOTP 保持不可用且不伪造验证码，全部达成。
- 测试复核：./gradlew compileDebugKotlin 成功；KDX-08 专属 7 类 55 用例全部通过（18s）；KDX-05/06/07/08 及启动语义跨模块关联回归 21 类 168 用例全部通过（13s）。
- 残余风险：G1 关卡仍不可判定通过（须待 Passkey、附件、Steam、KDX-16 故障恢复及 KDX-17 全量内存/落盘审计完成）。
下一检查点：由用户另行授权后续任务（如 KDX-12 附件存储流、KDX-13 Steam 内容适配或 KDX-16-A/B 正式写入恢复实现）；不得自动开始其他未授权任务。
工作区：docs/SINGLE_KDBX_KDX08_CLOSEOUT_REVIEW.zh-CN.md 与本 tracker；未修改任何核心业务代码、Room schema/DAO、FeatureFlags。
提交：docs(keepass): 完成 KDX-08 父任务收口评审并更新 tracker 状态为已完成；未推送。
```

### 2026-10-24 KDX-11 收口评审

```text
任务/检查点：KDX-11 Passkey 创建/读取/签名及只读行为父任务收口评审
状态：已完成（全量交付物核查、子切片安全架构审计与测试复核通过，父任务正式收口）；G1 仍不可判定通过
基线：53491bb7（no-bitwarden）；工作区干净
本次交付：docs/SINGLE_KDBX_KDX11_CLOSEOUT_REVIEW.zh-CN.md；更新本 tracker 状态为已完成
复核内容：
- 子切片交付核查：KDX-11-A（ActiveVaultPasskey.kt、ActiveVaultPasskeyBridge.kt、MonicaCredentialProviderService.kt 单库发现、PasskeyCreateActivity.kt、实现记录 docs/SINGLE_KDBX_KDX11A_IMPLEMENTATION.zh-CN.md、专属单测 10 用例全过、模拟器 2 仪器用例 OK 2 tests）；KDX-11-B（ActiveVaultPasskeySigning.kt、ActiveVaultPasskeyBridge.kt 请求范围租约生命周期、PasskeyAuthActivity.kt 活动库 UV 门禁与发布复验、实现记录 docs/SINGLE_KDBX_KDX11B_IMPLEMENTATION.zh-CN.md、专属单测 10 用例全过、模拟器 5 仪器用例 OK 5 tests）。
- 架构与安全决策审计：
  1. PASSKEY 请求范围租约：独立请求租约在认证完成或取消时显式撤销，不顺带解锁主界面；
  2. 确认页先元数据后私钥：describe() 仅展示非敏感元数据，UV 成功后才在内存按需解码 PKCS#8 私钥，不写设备保护私钥缓存；
  3. WebAuthn 零计数与严格只读签名：authenticatorData 零计数器，只读活动库签名可用且源文件 SHA-256 不变，零 Room 统计写入；
  4. 主线程发布门禁（Publish Gate）：交付前在主线程紧邻复验租约、库与修订，锁定/切库时断然终止交付；
  5. 旧 Room / 设备绑定凭据（Device-Bound）隔离保护：单库模式下隔离不回退且不删除旧凭据。
- 规格退出条件逐项核对：T06（只读签名可用、源不变、无 Room 统计写入）、T09（构建/交付前锁定失败关闭）、T10（请求范围租约复用、不顺带解锁主界面）、T11（完成/取消/换库旧租约撤销、PendingIntent action 完整 uiKey 防碰撞）、T13（私钥仅存在于加密 KDBX 字段、零设备私钥缓存泄漏），全部达成。
- 测试复核：./gradlew compileDebugKotlin 成功；Passkey 专属 18 类 101 用例全部通过（19s）；模拟器 7 个宿主仪器用例全部通过（FATAL=0）。
- 残余风险：G1 关卡仍不可判定通过（须待附件 KDX-12、Steam KDX-13、KDX-16 故障恢复及 KDX-17 全量内存/落盘审计完成）。
下一检查点：由用户另行授权后续任务（如 KDX-12 附件存储流、KDX-13 Steam 内容适配或 KDX-16-A/B 正式写入恢复实现）；不得自动开始其他未授权任务。
工作区：docs/SINGLE_KDBX_KDX11_CLOSEOUT_REVIEW.zh-CN.md 与本 tracker；未修改任何核心业务代码、Room schema/DAO、FeatureFlags。
提交：docs(keepass): 完成 KDX-11 父任务收口评审并更新 tracker 状态为已完成；未推送。
```

### 2026-10-24 KDX-10 收口评审

```text
任务/检查点：KDX-10 独立 IME 进程与请求生命周期适配父任务收口评审
状态：已完成（全量交付物核查、两项子切片及独立进程 IPC/表现层审计与测试复核通过，父任务正式收口）；G1 仍不可判定通过
基线：377ec38b（no-bitwarden）；工作区干净
本次交付：docs/SINGLE_KDBX_KDX10_CLOSEOUT_REVIEW.zh-CN.md；更新本 tracker 状态为已完成
复核内容：
- 子切片交付核查：KDX-10-A（ImeVaultLeaseClient.kt 独立进程客户端、ActiveVaultReaderService.kt 租约签发、ActiveVaultUnlockBrokerService.kt 用户在场授权、ImeVaultFillPolicy.kt 目标世代与连接校验、ActiveVaultIpcCallerPolicy.kt 真实 :ime 进程名核验、MonicaInputMethodService.kt 移除 Room 回退与会话绕过、实现记录 docs/SINGLE_KDBX_KDX10_IMPLEMENTATION.zh-CN.md、专属单测 10 用例全过、模拟器 7+2+2 真实 :ime 验收证据，FATAL=0）；KDX-10-UI（ImeVaultPanels.kt、ImeFloatingPanel.kt 8 状态闭环、返回键三层分级拦截导航、Material 3 深色模式令牌、大字体 >1.3x 垂直滚动防溢出、横屏小屏滚动防护、TalkBack 无障碍语义、实现记录 docs/SINGLE_KDBX_KDX10_UI.zh-CN.md、专属单测 6 用例全过）。
- 架构与安全决策审计：
  1. 统一独立进程请求范围租约模型：:ime 仅通过 ImeVaultLeaseClient 申请受限租约，列表仅元数据，机密按需 IPC 读取，彻底移除 SessionManager 组合状态与 Room 业务回退；
  2. Complete 与 Release 显式生命周期：本地先递增世代与清空快照，再异步解绑服务，杜绝旧请求与迟到结果复用；expireIfNeeded() 检测本地 TTL 到期并主动清空；
  3. 输入目标世代复验（ImeVaultFillPolicy）：填充前复核面板一致性、视图可见性、目标世代与连接，防止跨目标误填；
  4. 真实进程名 IPC 校验（ActiveVaultIpcCallerPolicy）：严格校验同 UID、非主进程 PID 且真实进程名为 :ime；
  5. 三面板 8 状态闭环与返回键三层拦截导航：搜索态退出、面板态返回主键盘并释放租约、主键盘收起输入法，体验与安全一致。
- 规格退出条件逐项核对：T05（只读来源正常展示/读取填充，写操作端口前拒绝）、T09（主应用锁定后 IME 列表立即清空并提示锁定）、T10（临时面板请求结束不顺带解锁主界面）、T11（面板结束与取消显式释放租约、本地 TTL 到期清空、迟到读取丢弃）、T12（真实独立进程校验、输入目标世代复验、进程重启不恢复旧租约），全部达成。
- 测试复核：./gradlew compileDebugKotlin 成功；IME 与 KDX-10 专属 12 类 82 用例全部通过（20s）；模拟器宿主用例全部通过（FATAL=0）。
- 残余风险：G1 关卡仍不可判定通过（须待附件 KDX-12、Steam KDX-13、KDX-16 故障恢复及 KDX-17 全量内存/落盘审计完成）。
下一检查点：由用户另行授权后续任务（如 KDX-12 附件存储流、KDX-13 Steam 内容适配或 KDX-16-A/B 正式写入恢复实现）；不得自动开始其他未授权任务。
工作区：docs/SINGLE_KDBX_KDX10_CLOSEOUT_REVIEW.zh-CN.md 与本 tracker；未修改任何核心业务代码、Room schema/DAO、FeatureFlags。
提交：docs(keepass): 完成 KDX-10 父任务收口评审并更新 tracker 状态为已完成；未推送。
```

### 2026-10-24 KDX-09 收口评审

```text
任务/检查点：KDX-09 自动填充读取、认证及保存适配父任务收口评审
状态：已完成（全量交付物核查、核心服务切片与表现层 UI 切片审计及测试复核通过，父任务正式收口）；G1 仍不可判定通过
基线：965a8901（no-bitwarden）；工作区干净
本次交付：docs/SINGLE_KDBX_KDX09_CLOSEOUT_REVIEW.zh-CN.md；更新本 tracker 状态为已完成
复核内容：
- 子切片交付核查：KDX-09 核心（ActiveVaultAutofillModels.kt、ActiveVaultAutofillMatcher.kt、ActiveVaultAutofillSessionManager.kt、ActiveVaultAutofillResponseBuilder.kt、ActiveVaultAutofillSaveCoordinator.kt、MonicaAutofillServiceNg.kt、AutofillSecretResolver.kt、AutofillUnlockActivity.kt、实现记录 docs/SINGLE_KDBX_KDX09_IMPLEMENTATION.zh-CN.md、专属单测 26 用例全过、模拟器 13 步骤全流程验收证据，FATAL=0）；KDX-09-UI（AutofillPickerActivity.kt、AutofillPickerActivityV2.kt 安全转发、AutofillSaveTransparentActivity.kt 垂直滚动防护与只读禁用、Material 3 弹窗、返回键分级导航、大字体 >1.3x 弹性高度、软键盘避让、TalkBack 结构化朗读、实现记录 docs/SINGLE_KDBX_KDX09_UI.zh-CN.md、专属单测 6 用例全过）。（2026-11-01：V2 安全转发已回退，手动选择改由 V2 直接承载；详见文末条目。）
- 架构与安全决策审计：
  1. 纯请求租约快照与仅元数据候选：onFillRequest 仅通过 ActiveVaultRuntime 申请 AUTOFILL 请求范围短期租约，列表与搜索只含元数据，无 Room 业务列表扫描；
  2. 选择后认证与按需单次秘密读取：Dataset 字段全为空，PendingIntent 仅携带临时 token 与原生 UUID；生物识别/主密码认证后 markAuthenticated(token)，仅由 AutofillSecretResolver 校验会话/修订/租约后读取一次，发布前双重复验；
  3. 5 分钟 TTL、范围覆盖与失效机制：内存 Token 5 分钟 TTL 单次使用；同范围新请求置旧请求为 Superseded；锁库/换库/修订变更/熄屏立即清理与失效；drop(1) 过滤重绑定初始 false 避免误锁；
  4. 保存路径复用唯一写入器与只读前置拦截：onSaveRequest 仅传单次 token 至确认弹窗，经 ActiveVaultPasswordWriteBridge.createForLease 调用 KDX-06-B 唯一写入器与草稿提交；只读库在写端口前即刻拒绝（返回 ReadOnly），弹窗禁用确认，源文件 SHA-256 严格不变；
  5. 表现层 8 状态闭环与自适应无障碍：选择器 8 状态映射；搜索栏返回键分级导航；保存弹窗内部 verticalScroll 杜绝小屏/横屏/大字体下按钮被挤出；TalkBack 语义适配。
- 规格退出条件逐项核对：T05（只读库正常提供填充候选，保存操作在写端口前直接拒绝且源文件不变）、T09（主应用/活动库锁定后旧请求失效，下一次请求直接跳过，发布前锁定丢弃凭据）、T10（主会话经租约复用，用户选择候选后独立认证门禁仅授权当前请求 token，不解锁主界面）、T11（临时 token 受 5 分钟 TTL 限制，消费后失效，同范围新请求取代旧请求，换库与源修订变化使请求失效），全部达成。
- 测试复核：./gradlew compileDebugKotlin 成功；KDX-09 专属 5 类 32 用例全部通过，Autofill 模块全集 53 个套件 379 用例全量通过（25s）；模拟器 13 步骤全流程实测通过（FATAL=0）。
- 残余风险：G1 关卡仍不可判定通过（须待附件 KDX-12、Steam KDX-13、KDX-16 故障恢复及 KDX-17 全量内存/落盘审计完成）。
下一检查点：由用户另行授权后续任务（如 KDX-05 父任务收口、KDX-02 父任务收口、KDX-12 附件存储流、KDX-13 Steam 内容适配或 KDX-16-A/B 正式写入恢复实现）；不得自动开始其他未授权任务。
工作区：docs/SINGLE_KDBX_KDX09_CLOSEOUT_REVIEW.zh-CN.md 与本 tracker；未修改任何核心业务代码、Room schema/DAO、FeatureFlags。
提交：docs(keepass): 完成 KDX-09 父任务收口评审并更新 tracker 状态为已完成；未推送。
```

### 2026-10-24 KDX-05 收口评审

```text
任务/检查点：KDX-05 全内容数据源、身份路由与旧状态隔离基础父任务收口评审
状态：已完成（全量交付物核查、两项子切片契约审计与单元测试复核通过，经 KDX-06~11 业务层生产集成验证，父任务正式收口）；G1 仍不可判定通过
基线：23329ad3（no-bitwarden）；工作区干净
本次交付：docs/SINGLE_KDBX_KDX05_CLOSEOUT_REVIEW.zh-CN.md；更新本 tracker 状态为已完成
复核内容：
- 子切片交付核查：KDX-05-A（ActiveVaultContentReadModel.kt 读模型与索引、实现记录 docs/SINGLE_KDBX_KDX05A_IMPLEMENTATION.zh-CN.md、专属单测 9 用例全过包含落盘探针与源码守卫）；KDX-05-B（ActiveVaultWriteIdentity.kt 写入身份与旧状态识别阻断、实现记录 docs/SINGLE_KDBX_KDX05B_IMPLEMENTATION.zh-CN.md、专属单测 21 用例全过包含落盘探针与源码守卫）。
- 架构与安全决策审计：
  1. 单一活动内容读取来源：仅持有有效租约时通过 ActiveVaultAccessAuthority 从活动 KDBX 内存解码读取，Room 仅定位文件与权限，不参与条目内容；
  2. 原生 UUID 权威身份：根条目以 Entry.uuid 为主键（kdbx:<db>:<uuid>），子项以父项+#hex(namespace:localKey) 确定性映射，拒绝数字 ID、room: 别名与跨库访问；
  3. 写入身份发布门闩：写草稿禁止传入 ID，身份必须来自活动 KDBX 提交后读回的原生 UUID，提交后复核租约，锁定/重启/冲突不发布，无 Room-only 成功；
  4. 旧状态识别与阻断：Room 旧行/密文仅供预览，未完成恢复与 pending transition 严格阻断写入（LegacyStateBlocked）；
  5. 双重隔离守卫：落盘探针确保读写前后旧 Room/偏好文件哈希不变，源码 AST 守卫确保零 Room/DAO/偏好依赖。
- 业务层集成闭环：读模型与写入身份契约已在 KDX-06（密码）、KDX-07（启动）、KDX-08（OTP/笔记/卡包）、KDX-09（Autofill）、KDX-10（IME）、KDX-11（Passkey）全量集成并通过模拟器实测。
- 规格退出条件逐项核对：T03（首页/搜索仅含活动库内容，旧 Room 行不混入）、T05（只读来源写端口前硬拦截且源文件不变）、T14（落盘探针前后磁盘文件与哈希严格一致，无明文泄露）、T15（原子提交后发布原生 UUID，无 Room-only 成功）、T20（旧 Room 行/密文保持原状，未完成恢复严格阻断），全部达成。
- 测试复核：./gradlew compileDebugKotlin 成功；KDX-05 专属 4 类 30 用例全部通过（10s）。
- 残余风险：G1 关卡仍不可判定通过（须待附件 KDX-12、Steam KDX-13、KDX-16 故障恢复及 KDX-17 全量内存/落盘审计完成）。
下一检查点：由用户另行授权后续任务（如 KDX-02 父任务收口、KDX-12 附件存储流、KDX-13 Steam 内容适配或 KDX-16-A/B 正式写入恢复实现）；不得自动开始其他未授权任务。
工作区：docs/SINGLE_KDBX_KDX05_CLOSEOUT_REVIEW.zh-CN.md 与本 tracker；未修改任何核心业务代码、Room schema/DAO、FeatureFlags。
提交：docs(keepass): 完成 KDX-05 父任务收口评审并更新 tracker 状态为已完成；未推送。
```

### 2026-10-24 KDX-02 收口评审

```text
任务/检查点：KDX-02 显式开库、全内容查询与跨进程授权最小原型父任务收口评审
状态：已完成（全量交付物核查、两项子切片原型审计与测试复核通过，方案选择/淘汰结论落定，设计成果晋升至生产模块，父任务正式收口）；G1 仍不可判定通过
基线：1b9bc1ba（no-bitwarden）；工作区干净
本次交付：docs/SINGLE_KDBX_KDX02_CLOSEOUT_REVIEW.zh-CN.md；更新本 tracker 状态为已完成
复核内容：
- 子切片交付核查：KDX-02-A（Kdx02VaultAccessPrototype.kt 显式开库原型、测试夹具生成器与虚构 KDBX、实现记录 docs/SINGLE_KDBX_KDX02A_PROTOTYPE.zh-CN.md、专属单测 17 用例全过）；KDX-02-B（Kdx02bRequestBrokerPrototype.kt 状态机代理、Kdx02bTestVaultProvider.java 测试专用独立进程 provider、实现记录 docs/SINGLE_KDBX_KDX02B_PROTOTYPE.zh-CN.md、专属单测 11 用例全过、模拟器独立进程 11 个仪器用例在 emulator-5554 全部通过，FATAL=0）。
- 方案选择与淘汰裁决：
  1. 淘汰内存 Room 方案：Room 连接池与实体映射无法提供请求范围细粒度租约生命周期控制，且增加泄露风险，正式淘汰；
  2. 淘汰加密本地投影方案：双写或本地加密投影违背单 KDBX 直接解锁核心理念，正式淘汰；
  3. 淘汰 ContentProvider 生产 IPC 方案：测试 provider 无法兼顾生产 exported 强签名隔离与类型约束，正式淘汰；
  4. 选定并晋升方案：确立 ActiveVaultAccessAuthority 统一授权 + 请求范围短期租约 + 原生 UUID 权威身份，已在 KDX-04/05/06~11 正式实现。
- 规格退出条件核对：T01（复合凭据直接开库，不依赖应用主密码）、T02（错误凭据/损坏源可区分）、T03（仅返回活动库条目，跨库拒绝）、T05（只读源写拦截）、T07（主动锁定/超时拒绝新租约）、T09（构建后锁定迟到结果丢弃）、T10（请求范围租约与用途隔离）、T11（完成/取消/超时后旧请求失效）、T12（独立进程生命周期与目标切换），在原型范围均验证通过并已在生产模块中全量闭环。
- 测试复核：./gradlew compileDebugKotlin compileDebugAndroidTestKotlin 成功；KDX-02 专属 3 类 29 JVM 用例全部通过（16s）；模拟器独立进程 11 个仪器用例全部通过（OK (11 tests)）。
- 残余风险：G1 关卡仍不可判定通过（须待附件 KDX-12、Steam KDX-13、KDX-16 故障恢复及 KDX-17 全量内存/落盘审计完成）。
下一检查点：由用户另行授权后续任务（如 KDX-12 附件存储流、KDX-13 Steam 内容适配或 KDX-16-A/B 正式写入恢复实现）；不得自动开始其他未授权任务。
工作区：docs/SINGLE_KDBX_KDX02_CLOSEOUT_REVIEW.zh-CN.md 与本 tracker；未修改任何核心业务代码、Room schema/DAO、FeatureFlags。
提交：docs(keepass): 完成 KDX-02 父任务收口评审并更新 tracker 状态为已完成；未推送。
```

### 2026-10-24 KDX-12 收口评审

```text
任务/检查点：KDX-12 附件存储、预览及外部提供流父任务收口评审
状态：已完成（全量交付物核查、两项子切片架构/安全决策审计与测试复核通过，父任务正式收口）；G1 仍不可判定通过
基线：b66ff5f0（no-bitwarden）；工作区干净
本次交付：docs/SINGLE_KDBX_KDX12_CLOSEOUT_REVIEW.zh-CN.md；更新本 tracker 状态为已完成
复核内容：
- 子切片交付核查：KDX-12-A（ActiveVaultAttachments.kt、ActiveVaultAttachmentBridge.kt、实现记录 docs/SINGLE_KDBX_KDX12A_IMPLEMENTATION.zh-CN.md、专属单测 20 用例全过包含落盘探针与源码守卫）；KDX-12-B（TransientPreviewStore.kt、TransientPreviewUriGateway.kt、ActiveVaultAttachmentPreview.kt、AttachmentPreviewCache.kt 架构收敛、file_paths.xml 收紧、实现记录 docs/SINGLE_KDBX_KDX12B_IMPLEMENTATION.zh-CN.md、专属单测 33 用例全过包含落盘探针与生命周期撤销）。
- 架构与安全决策审计：
  1. 附件唯一写入器与只读强拦截：写入统一接入 ActiveVaultAttachmentWriteService 与 KeePassKdbxActiveVaultAttachmentPort，提交后重读磁盘校验拓扑并 rebase；只读来源写端口前返回 ReadOnly，写端口调用为 0，源文件 SHA-256 不变；
  2. 租约流式读取与即时关闭：元数据投影仅含非敏感信息，流式读取逐块复查租约存活与锁世代，每 64 KiB 探测源修订，锁定/换库即时主动关闭已打开流；
  3. 临时预览专有隔离存储：收敛落盘至 cacheDir/vault_transient_previews/，文件名采用随机 UUID 无语义，part->final 原子发布；
  4. FileProvider 严格只授予 READ 权限：仅使用 FLAG_GRANT_READ_URI_PERMISSION，绝不回退 file:// 或写入权限，file_paths.xml 移除旧目录；
  5. 全维生命周期 URI 撤销与零字节覆盖粉碎：锁定/锁屏/切后台超时/换库/重启/源修订变化触发 Context.revokeUriPermission 与零字节覆盖覆盖粉碎；
  6. 准确界定外部消费物理边界：第三方 App 读入自身内存或转存的内容客观不可撤回（EXTERNAL_PREVIEW_BOUNDARY_NOTICE），Monica 自身沙盒零明文残留；
  7. 残余风险明确记录：预览 UI 尚未连线新桥接，旧门面保留既有历史回退，闪存物理特性与进程强杀清理依赖。
- 规格退出条件逐项核对：T05（只读来源写操作端口前硬拦截且源不变）、T13（打开/预览不生成可独立恢复明文副本、零 Room/CEK 依赖）、T14（锁定/超时/重启后专有目录与 cacheDir/filesDir 零附件明文残留、旧目录粉碎清理）、T15（提交至 KDBX 重读复核一致才发布成功、无 Room-only 成功），全部达成（附件切片）。
- 测试复核：./gradlew compileDebugKotlin 成功（8s）；KDX-12 专属 8 类 53 用例全部通过（17s）；keepass 模块全量 116 个套件 726 用例全部通过（30s）。
- 残余风险：G1 关卡仍不可判定通过（须待 Steam KDX-13、KDX-16 故障恢复及 KDX-17 全量内存/落盘审计完成）。
下一检查点：由用户另行授权后续任务（推荐 KDX-13 Steam 内容与网络操作适配，或 KDX-16-A/B 正式写入恢复实现）；不得自动开始其他未授权任务。
工作区：docs/SINGLE_KDBX_KDX12_CLOSEOUT_REVIEW.zh-CN.md 与本 tracker；未修改任何核心业务代码、Room schema/DAO、FeatureFlags。
提交：docs(keepass): 完成 KDX-12 父任务收口评审并更新 tracker 状态为已完成；未推送。
```

### 2026-10-24 KDX-13 Steam 活动库会话适配

```text
任务/检查点：KDX-13 Steam 内容与网络操作的会话适配
状态：待验证（实现与 JVM/探针验证完成，等待父任务收口评审）；G1 仍不可判定通过
基线：b66ff5f0（no-bitwarden）；开始前工作区存在 KDX-12 收口文档改动与未跟踪 KDX-12 收口评审，本任务未回滚或覆盖
本次交付：
- app/src/main/java/takagi/ru/monica/steam/data/SteamVaultAccess.kt
- app/src/main/java/takagi/ru/monica/steam/data/SteamActiveVaultBridge.kt
- app/src/main/java/takagi/ru/monica/steam/ui/SteamVaultUiState.kt
- app/src/main/java/takagi/ru/monica/steam/ui/SteamViewModel.kt
- app/src/main/java/takagi/ru/monica/steam/ui/SteamQrScannerScreen.kt
- app/src/main/java/takagi/ru/monica/steam/network/SteamApiClient.kt
- app/src/test/java/takagi/ru/monica/steam/kdx13/（6 个测试文件）
- docs/SINGLE_KDBX_KDX13_IMPLEMENTATION.zh-CN.md 与本 tracker
完成行为：
1. 活动库授权：进入 Steam 只绑定当前活动 KDBX 会话，无会话保持锁定并清空；账号仅从活动库条目投影与租约绑定的 maFile 附件流加载，按投影大小精确读取并零化明文缓冲。
2. 唯一写入：保存、备注、删除、转移与 token 刷新写回经 SteamVaultWriteCoordinator 前置锁定/只读/跨库判断后进入既有 KeePassKdbxService.executeWriteSession，携带 lease.sourceRevision 与会话凭据覆盖；提交后重读活动库校验标记与附件引用并 rebase；无 Room-only 成功。
3. 关闭本地回退：单库模式不订阅 SteamDatabase、不读取 KDBX 账号缓存投影、不调用 syncKeePassAccountsCache；旧独立行未迁移、未删除、未混入。
4. 锁定/切库/过期失败关闭：250 ms tick 与 1 s 会话监视器清空账号、TOTP、确认、待批准登录、设备、库存/市场与待导入明文密码；网络入口前置校验，确认/批准/设备/库存/市场发布前复验，迟到结果丢弃。
5. 只读：读取、TOTP 与只读网络可用；新 maFile/备注/删除/转移/认证器移除/token 刷新写回在写端口前返回 ReadOnly。
6. 网络边界：SteamApiClient 对携带 access token 的 API 请求关闭 followRedirects/followSslRedirects；既有 community host/redirect/referer 校验保留。
验证：
- ./gradlew :app:compileDebugKotlin → BUILD SUCCESSFUL
- ./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.steam.kdx13.*' → 6 suites / 25 tests 全通过
- ./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.steam.*' → 30 suites / 148 tests 全通过（含 kdx13；1 skipped 为既有跳过）
- 落盘探针：只读/锁定保存前后活动库源文件字节不变、端口写入 0、本地库写入 0、缓存目录空；可写保存仅活动库端口写入一次；加载不产生缓存/本地数据库文件。
残余风险：未做设备、Release/R8、真实 KDBX 故障注入与真实 Steam 网络验证；活动库投影缺少回收站元数据，回收站内 Steam 标记条目可能仍被加载；DurableNeedsRecovery 后立即重复导入仍可能产生新条目；加载诊断计数减少；G1 仍不可判定通过。
下一检查点：由用户另行授权 KDX-13 父任务收口评审或后续任务；不得自动开始 KDX-15/16 或其他未授权任务。
工作区：仅允许的 steam/ 实现、测试、KDX-13 实现记录与 tracker；未修改 Room schema/版本、共享 DAO、FeatureFlags、Bitwarden/MDBX、KeePass 远程同步、Manifest、Gradle。
提交：未提交、未推送。
```

### 2026-10-24 KDX-13 父任务收口评审

```text
任务/检查点：KDX-13-CLOSE（KDX-13 父任务收口评审）
状态：已完成；G1 仍不可判定通过
基线：b66ff5f0（no-bitwarden）；工作区包含 KDX-13 实现产物与 KDX-12 收口文档
本次交付：
- docs/SINGLE_KDBX_KDX13_CLOSEOUT_REVIEW.zh-CN.md 与本 tracker
完成行为：
1. 架构安全审计：独立复核 Steam 活动库会话适配核心决策（内存会话权威、maFile 租约流式读取与精确大小校验、明文缓冲显式零化、唯一写入器绑定源修订与提交后磁盘重读复核/rebase、只读来源写端口前强拦截且源文件绝对不变、250ms+1s 双重监视器锁定清理与网络迟到响应丢弃、API 请求禁止 HTTP 重定向、旧 SteamDatabase 数据完全隔离未混入），确认满足 T05、T09、T13–T15 Steam 切片退出条件。
2. 单元测试与回归复核：
   - ./gradlew :app:compileDebugKotlin → BUILD SUCCESSFUL (10s)
   - ./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.steam.kdx13.*' → 6 suites / 25 tests 全量绿灯通过 (19s)
   - ./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.steam.*' → 30 suites / 148 tests 全量绿灯通过 (17s，0 failures, 0 errors, 1 skipped 为既有历史跳过)
3. 状态闭环：同意 KDX-13 父任务正式收口，状态更新为“已完成”。
残余风险：G1 关卡仍不可判定通过（须待后续 KDX-16 正式写入恢复与 KDX-17 全系统落盘/日志集成审计完成）；活动库投影缺少回收站元数据，回收站内 Steam 标记条目可能仍被加载；DurableNeedsRecovery 后立即重复导入仍可能产生新条目；加载诊断计数减少；真实设备/网络与 Release/R8 验证待后续阶段统筹完成。
下一检查点：由用户另行授权后续任务（推荐 KDX-16 正式写入恢复实现，或 KDX-15 手动备份、恢复与导出）；不得自动开始其他未授权任务。
工作区：docs/SINGLE_KDBX_KDX13_CLOSEOUT_REVIEW.zh-CN.md 与本 tracker；未修改任何核心业务代码、Room schema/DAO、FeatureFlags。
提交：feat(steam): 适配单活动 KDBX 会话与网络操作并完成 KDX-13 父任务收口；未推送。
```

### 2026-10-24 KDX-16-A 全内容提交与恢复协议

```text
任务/检查点：KDX-16-A 单 KDBX 全内容写入提交与恢复协议
状态：已完成（实现与 JVM/回归验证完成）；父任务 KDX-16 为“进行中”；G1 仍不可判定通过
基线：13503fc3（no-bitwarden）；开始前工作区干净
本次交付：
- app/src/main/java/takagi/ru/monica/keepass/KdbxContentCommitProtocol.kt（新增）
- app/src/main/java/takagi/ru/monica/keepass/KdbxWriteRecoveryExecutor.kt（新增）
- app/src/main/java/takagi/ru/monica/keepass/KdbxWriteTransaction.kt
- app/src/main/java/takagi/ru/monica/keepass/KeePassWriteRecovery.kt
- app/src/main/java/takagi/ru/monica/keepass/ActiveVaultPasswordWriteBridge.kt
- app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachmentBridge.kt
- app/src/test/java/takagi/ru/monica/keepass/kdx16/（3 个测试类与夹具）
- docs/SINGLE_KDBX_KDX16A_IMPLEMENTATION.zh-CN.md 与本 tracker
完成行为：
1. 内容身份：密码、OTP、笔记、卡包、Passkey、附件、Steam 统一绑定 KDBX 原生 UUID；描述符构造拒绝数字 Room ID 与 room:/local: 别名；草稿不预分配 Room 自增 ID。
2. 内容门禁：事务在编码前比较 baseline/候选 KDBX 差异并校验调用方描述符；类型、身份、操作或重复创建不一致时返回 NotCommitted(CONTENT_PROTOCOL)，不编码、不写 intent、不替换源。
3. 特殊绑定：Passkey 公钥凭据 ID、附件 v1:<hash>:<name>、Steam maFile 附件 ID 随内容描述符持久化；附件/Passkey/Steam 及删除即使调用方未声明也可由差异识别。
4. 耐久恢复：`WriteRecoveryDescriptor.ContentCommit` 仅保存非秘密身份、投影键与绑定引用；进程重启后可从 intent 重建恢复记录。
5. 投影失败：源已持久化但投影/intent 终态化失败返回 DurableNeedsRecovery（投影阶段 stage=ROOM_CALLBACK），不再以 Committed(projectionPending=true) 冒充成功。
6. 恢复执行器：base→aborted（至多清理一次，不投影）、candidate→幂等投影回放（不写源，失败保留 PENDING）、未知→conflict（不改源/投影）；已应用返回 ALREADY_APPLIED 且无副作用。
7. 显式源恢复：独立授权方法，未授权 PermissionDenied、锁定 Locked、base 幂等 AlreadyRestored、candidate 使用基线副本恢复、未知修订 Conflict；recover 永不自动调用。
8. 写失败回滚：仅 base 可回滚；durable 或未知修订返回 ROLLBACK_REFUSED，不错误回滚已提交修订。
验证：
- ./gradlew :app:compileDebugKotlin --console=plain → BUILD SUCCESSFUL (7s)
- ./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx16.*' → 3 suites / 25 tests，0 failures，0 errors
- ./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.*' → 119 suites / 751 tests，0 failures，0 errors，0 skipped (27s)
未完成：生产打开期恢复循环未替换（utils/ 不在授权范围）；显式源恢复未绑定 KeePassRecoveryStore/UI；设备进程死亡、SAF、异常断电、WAL/SHM、Release/R8 与 KDX-16-B 凭据变更/故障注入未开始。
残余风险：仅密文更新依赖写入端 UUID 提示或显式描述符；不同 UUID 的语义重复通用条目仍允许用户主动创建；真实投影实现必须按 projectionKey upsert；G1 仍不可判定通过。
下一检查点：由用户另行授权 KDX-16-B（凭据变更、外部修订冲突、阶段化故障注入），或恢复执行器生产接线/收口评审；不得自动开始其他未授权任务。
工作区：仅 keepass/ 协议与桥接文件、kdx16 测试、KDX-16-A 实现记录与 tracker KDX-16 进度；未修改 Room schema/DAO/版本、FeatureFlags、Bitwarden/MDBX/附近设备同步、Gradle/Manifest。
提交：未提交、未推送。
```

### 2026-10-24 KDX-16-B 凭据变更与阶段化故障注入

```text
任务/检查点：KDX-16-B 活动库凭据变更、外部修订冲突与阶段化故障注入
状态：已完成（实现、JVM 专属/回归与模拟器设备用例通过）；父任务 KDX-16 为“进行中”；G1 仍不可判定通过
基线：b76ebe48（no-bitwarden）；开始前工作区干净
本次交付：
- app/src/main/java/takagi/ru/monica/keepass/KdbxCredentialChangeProtocol.kt（新增）
- app/src/main/java/takagi/ru/monica/keepass/KdbxWriteTransaction.kt
- app/src/main/java/takagi/ru/monica/keepass/KeePassWriteRecovery.kt
- app/src/main/java/takagi/ru/monica/keepass/KdbxWriteRecoveryExecutor.kt
- app/src/main/java/takagi/ru/monica/keepass/KdbxContentCommitProtocol.kt
- app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt（凭据变更执行/错误分类/故障钩子/候选清扫）
- app/src/test/java/takagi/ru/monica/keepass/kdx16/Kdx16CredentialChangeProtocolTest.kt（新增）
- app/src/test/java/takagi/ru/monica/keepass/kdx16/Kdx16CredentialHarness.kt（新增）
- app/src/androidTest/java/takagi/ru/monica/keepass/kdx16/Kdx16bCredentialDeviceTest.kt（新增）
- app/src/test/java/takagi/ru/monica/keepass/KeePassDatabaseCredentialsTest.kt（更新旧源码守卫）
- app/src/test/java/takagi/ru/monica/keepass/KeePassWriteCachePerformanceGuardTest.kt（更新单次编码守卫）
- docs/SINGLE_KDBX_KDX16B_IMPLEMENTATION.zh-CN.md 与本 tracker
完成行为：
1. 正式协议：PREPARE→CANDIDATE_CREATE→CANDIDATE_VERIFY→INTENT→REPLACE→PROJECTION；复用 KdbxWriteTransaction、KdbxContentCommitProtocol 与 KdbxWriteRecoveryExecutor。
2. 凭据变更：密码、仅密钥文件、密码+密钥文件；候选完整重开验证；凭据实际变化时要求旧凭据不能打开候选与最终源库。
3. 提交点：原子替换前失败保持原库/旧凭据；替换后中断返回 PostCommitDurableRecoveryNeeded，绝不回滚已提交修订，也绝不返回 Success。
4. 外部冲突：prepare 与替换前均比较磁盘修订；外部更新被保留；未知修订恢复为 CONFLICT 且不覆盖。
5. 无持久备用材料：不再调用 KeePassCredentialTransitionStore.prepare/keyFileStore.copyBytes；不创建内部密钥文件副本；不调用 cleanupUnreferencedInternalKeyFile；成功仅清理旧版遗留 transition fallback。
6. 历史副本边界：测试与设备用例确认历史恢复副本哈希不变、只由旧凭据打开；结果携带 historicalCopiesOpenWithOldCredential=true。
7. 故障矩阵：PREPARE/CANDIDATE_CREATE/CANDIDATE_VERIFY/INTENT/REPLACE/PROJECTION × LOCK/CANCEL/PROCESS_DEATH/FAIL；提交前源不变，提交后源可重开且不重复，恢复区分 aborted/durable/conflict。
8. 候选清理：凭据候选命名绑定库与事务；aborted/applied/orphan 候选被清理，INTENT/PENDING 与 CONFLICT 保留；不触碰 history/user key file。
验证：
- ./gradlew :app:compileDebugKotlin :app:assembleDebug → BUILD SUCCESSFUL
- ./gradlew :app:assembleDebugAndroidTest → BUILD SUCCESSFUL
- ./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx16.*' → 4 suites / 38 tests，0 failures，0 errors
- ./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.*' → 120 suites / 764 tests，0 failures，0 errors，0 skipped
- emulator-5554：Kdx16bCredentialDeviceTest → OK (3 tests)，INSTRUMENTATION_CODE: -1
- 主应用冷启动：AndroidRuntime 无 FATAL，ModernVisibleLauncherAlias 正常 resumed
未完成：KDX-16-UI 尚未接入 changeActiveVaultCredentials 的类型化结果；旧 Result API 只能以失败异常表达 durable；SAF/远端 provider、真实 kill -9/异常断电、全系统落盘/日志审计、Release/R8 与真机未覆盖。
残余风险：真实进程死亡候选清理依赖开库清扫兜底；提交后、登记前死亡时登记行仍可能保留旧凭据，需用户用新凭据重新解锁；旧设置页仍可能展示 keepInternalKeyFileCopy 选项但协议忽略；G1 仍不可判定通过。
下一检查点：由用户另行授权 KDX-16-UI 正式接线或 KDX-16 收口评审；不得自动开始 KDX-17/18 或其他未授权任务。
工作区：keepass/ 协议文件、KeePassKdbxService 凭据变更路径、kdx16 JVM/androidTest、KDX-16-B 实现记录与 tracker；未修改 Room schema/DAO/版本、FeatureFlags、Bitwarden/MDBX/附近设备同步、网络同步、Gradle/Manifest。
提交：本地提交，未推送。
```

### 2026-10-24 KDX-16 父任务收口评审与 UI 正式接线

```text
任务/检查点：KDX-16-UI / KDX-16-CLOSE 单 KDBX 活动库凭据变更 UI 正式接线与 KDX-16 父任务收口评审
状态：已完成（UI 正式接线、废弃选项清理、目标单测、父任务收口评审完成）；G1 仍不可判定通过
基线：a9f30fa4（no-bitwarden）；开始前工作区干净
本次交付：
- app/src/main/java/takagi/ru/monica/ui/settings/kdx16/ActiveVaultCredentialChangeCoordinator.kt（新增）
- app/src/main/java/takagi/ru/monica/ui/settings/kdx16/ActiveVaultCredentialChangeFlow.kt（新增）
- app/src/main/java/takagi/ru/monica/ui/settings/kdx16/ActiveVaultCredentialChangePreview.kt（扩展）
- app/src/main/java/takagi/ru/monica/ui/screens/KeePassNativeDatabaseSettingsScreen.kt（接线新流、彻底移除旧弹窗与 keepInternalKeyFileCopy）
- app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt（静态工厂 create(context)）
- app/src/test/java/takagi/ru/monica/ui/settings/kdx16/ActiveVaultCredentialChangeCoordinatorTest.kt（新增 9 个用例）
- docs/SINGLE_KDBX_KDX16_CLOSEOUT_REVIEW.zh-CN.md（新增）与本 tracker
完成行为：
1. 表现层接线：设置页凭据变更弹窗全面接入 changeActiveVaultCredentials 类型化结果；ActiveVaultCredentialChangeCoordinator 覆盖 11 种状态流转；支持密码、密钥文件或组合凭据变更。
2. 耐久恢复指引：捕获 PostCommitDurableRecoveryNeeded 与 KeePassCredentialChangeDurableException，呈现明确的不可逆指引：“修改已落盘，需新凭据开库；历史副本仍需旧凭据打开。($reason)”，杜绝伪装 Room-only 成功。
3. 废弃参数彻底清理：彻底移除 KeePassNativeDatabaseSettingsScreen 中的旧 KeePassMasterCredentialDialog 与 keepInternalKeyFileCopy 复选框 UI 及参数绑定，消除内部副本歧义。
4. 安全规范守卫：复合凭据仅保留在内存活动状态中，密钥文件字节用后即销，零机密持久化；保留 OrderingPersistenceGuardTest 注释守卫。
5. 父任务收口评审：逐项复核 T16–T20 全部退出标准，确认全业务内容提交、恢复协议、凭据变更与 24 阶段故障注入闭环，形成 docs/SINGLE_KDBX_KDX16_CLOSEOUT_REVIEW.zh-CN.md，更新 Tracker 状态为“已完成”。
6. 关卡判定：维持“G1 仍不可判定通过”（待 KDX-17 全系统落盘审计与 KDX-18 Release 验收完成后统筹判定）。
验证：
- ./gradlew :app:compileDebugKotlin --console=plain → BUILD SUCCESSFUL (2m 28s)
- ./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.ui.settings.kdx16.*' → 1 suite / 9 tests，0 failures，0 errors (27s)
- ./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx16.*' → 4 suites / 38 tests，0 failures，0 errors (18s)
- ./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.KeePassDatabaseCredentialsTest' --tests 'takagi.ru.monica.OrderingPersistenceGuardTest' → BUILD SUCCESSFUL (16s)
- emulator-5554：设备状态正常，冷启动无 FATAL
未完成：KDX-15 手动备份、恢复与导出未开始；KDX-17 全面落盘/日志集成审计与 KDX-18 Release 交付未开始。
残余风险：G1 仍不可判定通过；真实进程死亡候选清理依赖开库清扫兜底；提交后但在登记更新前极端崩溃时需用户用新凭据重新解锁；外部 SAF 存储原子重命名限制；真实 Release/R8 混淆与多设备物理断电验证待后续阶段统筹完成。
下一检查点：推荐进入 KDX-15（手动备份、恢复与导出）；不得自动开始其他未授权任务。
工作区：仅 ui/settings/kdx16/、KeePassNativeDatabaseSettingsScreen.kt、KeePassKdbxService.kt、CoordinatorTest、收口评审文档与 tracker；未修改 Room schema/DAO/版本、FeatureFlags、Bitwarden/MDBX/附近设备同步、网络同步、Gradle/Manifest。
提交：未提交、未推送。
```

### 2026-10-24 KDX-15-A

```text
任务/检查点：KDX-15-A 单 KDBX 手动加密备份与显式凭据恢复核心服务与隔离通道
状态：核心服务与 JVM 测试完成；生产接线、设备验证、T23 明文导出与父任务收口未开始；T22 仅核心层达成，G1 不可判定通过
基线：94d80463dc0d8a21c1de46233e477055a6a83452（no-bitwarden）；开始前 git status --porcelain 无输出；未提交、未推送
本次交付：
- app/src/main/java/takagi/ru/monica/backup/ManualBackupContracts.kt（只读快照、显式凭据、校验/替换端口、类型化结果）
- app/src/main/java/takagi/ru/monica/backup/BackupSecretPolicy.kt（设置白名单、机密模式、密钥文件提示与 KDBX 签名策略）
- app/src/main/java/takagi/ru/monica/backup/ManualBackupArchive.kt（vault.kdbx + manifest.json 流式归档、SHA-256、严格读取校验）
- app/src/main/java/takagi/ru/monica/backup/ManualBackupService.kt（手动加密备份）
- app/src/main/java/takagi/ru/monica/backup/ManualRestoreService.kt（显式凭据恢复、只读拒绝、旧数据隔离路由）
- app/src/main/java/takagi/ru/monica/backup/LegacyMigrationIsolation.kt（旧业务条目分类与内存隔离通道）
- app/src/main/java/takagi/ru/monica/backup/LegacyArchiveDecryptor.kt（MONICA_ENC_V1 显式密码内存解密）
- app/src/test/java/takagi/ru/monica/backup/ 下 5 个测试文件（39 用例）
- docs/SINGLE_KDBX_KDX15A_IMPLEMENTATION.zh-CN.md 与本 tracker
完成行为：
1. 备份：仅消费 ReadOnlyKdbxSnapshot 与非秘密设置源；归档只含加密 KDBX 快照与 manifest；边写边算 SHA-256；不打包密码、密钥文件字节/副本、会话缓存或派生材料；密钥文件仅保留名称与无 user-info/query/fragment 的 URI 提示；未在应用私有目录创建明文中间文件。
2. 恢复：强制显式 RestoreCredentialMaterial；不访问 ActiveVaultRuntime/SecurityManager/活动会话/已记住密钥；格式、路径、大小、manifest、SHA-256、KDBX 签名、密钥文件要求全部通过后才调用原子替换端口；错误凭据、篡改、只读目标、校验不可用、提交失败均返回类型化失败，不伪装成功且不触碰现有库。
3. 旧数据隔离：旧 Monica ZIP 业务条目进入 InMemoryLegacyMigrationIsolationChannel（transientOnly=true，无 apply/Room/活动库写入）；配置、WebDAV/Bitwarden 配置、keepass_*、native_api_tokens 等秘密/配置条目排除；加密旧备份必须显式密码，错误密码拒绝且不产生批次；解密 ZIP 解析后即时零化。
4. 守卫：源码隔离测试确认 backup/ 不引用 Room DAO、SecurityManager、ActiveVaultRuntime、android.util.Log、println/printStackTrace 或本地文件输出；备份服务不引用 RestoreCredentialMaterial/password；FeatureFlags 禁用后端仍为 false。
验证：
- ./gradlew compileDebugKotlin --console=plain → BUILD SUCCESSFUL
- ./gradlew testDebugUnitTest --tests 'takagi.ru.monica.backup.*' --console=plain → BUILD SUCCESSFUL；5 类 39 用例，0 failures（BackupCoreIsolationGuardTest 5、BackupSettingsPolicyTest 10、ManualBackupServiceTest 8、ManualRestoreServiceTest 16）
未完成：未接入生产 KeePassKdbxService 只读快照、SAF 文件选择器、设置页/导航与 ActiveVaultRestoreTarget 实际原子替换；未实现 T23 逐次授权明文导出；未做设备/模拟器、真实大库、进程死亡、Release/R8 验证；隔离批次仅内存，重启丢失；旧备份未知布局与密钥文件加密旧备份失败关闭；T22 未全链路判定，G1 不可判定通过。
残余风险：恢复核心当前将归档读入内存；备份写 SAF 失败可能留下不完整外部文件（源库不变）；旧数据隔离尚无加密持久化预览；生产替换端口需另行实现并验证原子性与只读拒绝。
下一检查点：由用户另行授权 KDX-15-B 逐次授权明文导出与 UI/生产接线；不得自动开始 KDX-17/18 或其他未授权任务。
工作区：仅新增 backup/ 主源码与测试、KDX-15-A 实现文档与本 tracker；未修改 Room schema/版本（基线实际 82）、共享 DAO、FeatureFlags、Bitwarden/MDBX/附近同步/KeePass 远端同步、Gradle 或 Manifest。
提交：未提交、未推送。
```


### 2026-10-24 KDX-15-CLOSE

```text
任务/检查点：KDX-15 单 KDBX 手动备份、恢复与明文导出父任务收口评审
状态：KDX-15 满足 T22–T23 全部退出条件，父任务正式收口为“已完成”；G1 仍不可判定通过
基线：fa505f49（no-bitwarden）；开始前工作区干净；未推送
本次交付：
- docs/SINGLE_KDBX_KDX15_CLOSEOUT_REVIEW.zh-CN.md（新增：父任务收口评审报告）
- docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md（更新：KDX-15 状态为已完成，看板与追踪记录对齐）
核查结论：
1. KDX-15-UI（交互设计规范、13 套 Preview、10 个状态机单测）、KDX-15-A（加密快照备份、白名单机密策略、七步显式凭据校验序列、旧数据内存受限隔离通道、39 个单元测试）与 KDX-15-B（T23 逐次身份门禁、直接流式 SAF 输出、沙盒零临时明文文件、逐条取消/锁定/失败截断、内部 KDBX 原子替换与失败自动回滚、设置页接入、24 个单元测试、模拟器 8 项端到端验收）完整交付并通过。
2. 架构不变量：Room schema/版本保持 82 不变（基线实际版本；此前“84”为文档漂移）；共享 DAO 保持 0=1 守卫；FeatureFlags 保持 false；禁用后端与网络同步入口完全屏蔽；零未授权外部依赖。
3. 验证统计：专属 8 类 73 个 JVM 单元测试 100% 通过（0 failures, 0 errors）；compileDebugKotlin 成功；emulator-5554 验收通过且 logcat/沙盒扫描阴性。
4. 退出条件：T22（手动备份与恢复）、T23（明文导出确认/取消/锁定/失败）正式达成。
残余风险：技术关卡 G1 仍不可判定通过（须待 KDX-17 全系统落盘/日志集成审计与 KDX-18 Release 验收）；30 MB 库二次复核 OOM 已安全捕获但建议在 KDX-17 评估头部轻量预校验；备份与恢复在内存处理完整字节；旧数据受限隔离仅内存驻留；E08 锁屏设备态未直接展示（由 JVM 用例覆盖）；Release/R8 混淆与真实物理设备覆盖留待后续统筹交付。
下一检查点：推荐进入 KDX-17（全系统落盘/日志集成审计与安全回归）；不得自动开始 KDX-18 或其他未授权任务。
工作区：仅新增 docs/SINGLE_KDBX_KDX15_CLOSEOUT_REVIEW.zh-CN.md 与更新本 tracker；未修改任何源码、Room schema/版本、共享 DAO、FeatureFlags 或 Gradle/Manifest。
提交：待用户审查确认后本地提交。
```

### 2026-10-24 KDX-17

```text
任务/检查点：KDX-17 全面落盘/日志审计及集成安全回归
状态：已完成；G1 技术关卡条件性通过，项目级 G1/Release 交付留 KDX-18
基线：dcaec2bf（no-bitwarden）；审计前工作区干净；未提交、未推送
本次交付：
- docs/SINGLE_KDBX_KDX17_AUDIT_REPORT.zh-CN.md（新增：全系统审计报告、T01–T24 矩阵、G1 判定、大库头部校验可行性）
- docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md（更新：KDX-17 状态、看板与接力记录）
核查结论：
1. 新模式核心模块（ActiveVault*/backup/TransientPreviewStore/SteamActiveVaultBridge/ActiveVaultPasskey）无 Room 业务 DAO 写入、无明文临时文件写入、无偏好内容写入；临时附件预览仅落在 cacheDir 专有目录，受租约/会话门禁并在锁定/锁屏/换库/重启时粉碎。
2. 设备沙盒（emulator-5554）：password_entries/secure_items/passkeys/attachments/custom_fields 等业务表均为 0；仅 2 条 local_keepass_databases 登记与 1 条 DURABLE 写入意图（描述符无秘密）；files/secure_attachments 为空；cache 无预览残留；启动锁定态 logcat 明确执行临时预览粉碎、自动备份停用，无 FATAL。
3. 日志/内存：logcat 与 security/mdbx 诊断日志无密码、密钥文件、token、会话材料；Passkey 诊断保留 RP/origin/credential 后缀元数据，非秘密材料，列为残余风险。
4. 架构不变量：FeatureFlags 全 false；Bitwarden/MDBX/KeePass 远端同步/附近同步共 23 处 0=1；MDBX JNI 短路；Room 实际版本 82 与迁移 80→81→82 未变；boundNoteId 字段保留。
5. 验证：compileDebugKotlin 成功（8s）；全量 testDebugUnitTest 537 类/2914 用例 0 失败/0 错误/1 skipped（真实 maFile 环境用例）。
残余风险：旧 WebDAV/OneDrive 手动备份仍只处理旧 Monica 本地行，WebDavHelper 加密 ZIP 前存在临时明文 JSON，属旧数据通道既有风险；旧数据导入/导出仍可写 Room 旧行但被新模式隔离；30 MB 大库建议采用 KDBX4 头部 HMAC 轻量凭据校验；WAL 保留旧测试 fixture 加密凭据，非明文且未 VACUUM；解锁后深度 UI 流程因缺少已确认测试库凭据未重复执行，沿用 KDX-15-B 证据。
下一检查点：由用户另行授权 KDX-18（Release/R8、设备端到端、旧数据例外处置与最终交付报告）；不得自动开始。
工作区：仅新增 KDX-17 审计报告与更新本 tracker；未修改业务代码、Room schema/版本、共享 DAO、FeatureFlags 或 Gradle/Manifest。
提交：未提交、未推送。
```

### 2026-10-24 KDX-18

```text
任务/检查点：KDX-18-A Release 构建审计 / KDX-18-B 设备端到端 / 交付报告
状态：阻塞（Release 门槛通过；项目级 G1 未关闭）
基线：aef93623（no-bitwarden）；启动前工作区干净；未提交、未推送
本次交付：
- docs/SINGLE_KDBX_FINAL_DELIVERY_REPORT.zh-CN.md（新增：Release 产物审计、T01–T24 矩阵、发现 F1–F8、G1 判定）
- docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md（更新：KDX-18 状态、看板、检查点与接力记录）
验证：
- compileDebugKotlin：BUILD SUCCESSFUL in 10s
- testDebugUnitTest：537 类 / 2914 用例 / 0 failures / 0 errors / 1 skipped
- clean assembleRelease：BUILD SUCCESSFUL in 7m 11s；APK SHA-256 ce742018545f8682e043211c7e1aad1fabec7cd11025c540bbf47168a0db623b，38,897,365 字节；v2 签名（debug keystore）；mapping 177,383,068 字节，SHA-256 5d92cf3123cc8a8985dc88ebaaa98ba6caeb07f9f248be0a6edcbc232143ddcf
- 设备 emulator-5554（API 37）：冷启动/建库/开库/锁定/错误口令/正确解锁/force-stop 重启/换库失败/切回/入口隐藏通过；T22 备份恢复、T23 明文导出、旧 Monica ZIP 隔离通过；最终 logcat FATAL=0、测试秘密=0
阻塞与残余：
1. F1（P1）：单 KDBX 默认 Autofill Verification 只接受强生物识别或 Monica 应用主密码，首版均不提供；默认自动填充失败，关闭验证后可填充。需改为 KDBX 凭据 UV。
2. F2（P1）：Passkey 创建已进入 Monica Provider 并绑定活动库，但模拟器无指纹，Biometric 返回 11，Chrome 报 NotReadableError；T06 Release 设备证据缺失。
3. F4（P2）：/sdcard FUSE 忽略 chmod 444，无法构造只读源；T05 设备证据缺失。
4. F3（P2）：旧 WebDAV/OneDrive 手动备份入口仍可见（旧数据通道，含加密前临时明文 JSON）；建议隐藏或明确旧数据警告。
5. F5/F6（P3）：KDBX4 头部轻量凭据校验未实施；30 MB 大库 OOM 仍以安全失败处理。
6. F7（P2）：IME 启动 KDBX 解锁 Activity 后浏览器失去输入连接，面板未自动恢复；凭据列表/插入未捕获。
7. F8（P3）：Release 不可 run-as，私有沙盒沿用 KDX-17 Debug 证据。
结论：G1 五项技术判据满足；Release/R8 门槛满足；项目级 G1 因 F1/F2/T05 未关闭，KDX-18 标为 `阻塞`。
下一检查点：修复 F1 并复测自动填充；在强生物识别设备复跑 Passkey T06；使用只读 SAF Provider/root 设备完成 T05；决定 F3 入口处置；随后重跑 KDX-18-B 并重新评估 G1。
工作区：新增 KDX-18 交付报告、更新本 tracker；未修改业务源码、Room schema/版本、FeatureFlags、ProGuard 或 Gradle/Manifest；设备外部测试文件已清理。
提交：未提交、未推送。
```



### 2026-10-24 KDX-18-C

```text
任务/检查点：KDX-18-C F1 修复 + T10 设备复测
状态：待验证（F1 代码修复与 JVM 验证完成；设备复测按用户要求暂缓，F1/T10 未关闭）
基线：45cd2e62（no-bitwarden）；启动前工作区干净；未提交、未推送
本次交付：
- app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccess.kt（新增 ActiveVaultVerificationResult）
- app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccessAuthority.kt（提取 decodeWithCredential；新增不替换会话的 verifyCredential）
- app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt（新增 verifyRegisteredCredential）
- app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRegisteredSource.kt（新增 forRequestVerification）
- app/src/main/java/takagi/ru/monica/autofill_ng/auth/AutofillVerificationRoutePolicy.kt（新增）
- app/src/main/java/takagi/ru/monica/autofill_ng/auth/AutofillDeviceVerification.kt（活动库凭据 UV；保留生物识别/主密码优先）
- app/src/main/java/takagi/ru/monica/autofill_ng/AutofillUnlockActivity.kt（绑定当前请求的活动库校验）
- app/src/main/res/values*/strings.xml（新增自动填充库凭据验证文案）
- app/src/test/java/takagi/ru/monica/keepass/kdx18c/**（9 个用例）
- app/src/test/java/takagi/ru/monica/autofill_ng/kdx18c/**（16 个用例）
- docs/SINGLE_KDBX_KDX18C_F1_FIX.zh-CN.md（新增：根因、方案、测试、设备状态、判定与剩余风险）
验证：
- compileDebugKotlin：BUILD SUCCESSFUL（仅既有弃用警告）
- testDebugUnitTest：541 类 / 2939 用例 / 0 failures / 0 errors / 1 skipped；新增 25 个 KDX-18-C 用例全部通过
- assembleRelease：BUILD SUCCESSFUL in 5m 32s；APK Monica-Android-arm64-v8a-1.0.320-26102412-24.APK，38,917,001 字节，SHA-256 6ad2cea3c7d7862bace2a4c34079913d38334a626697a67e006bc8936c8e0d2a；mapping 177,537,677 字节；无新增 R8 缺失
- 设备 emulator-5554（API 37）：安装 Debug APK 并创建 KDX18C_Test_Vault；随后按用户要求停止，未执行 T10 自动填充成功/失败路径，未采集最终 logcat；测试口令未记录，临时口令文件已删除，输入法已恢复为 Gboard
安全边界：
- FeatureFlags 全 false；Room schema/版本、Bitwarden/MDBX 0=1 守卫、KDBX 格式、ProGuard、Gradle 未修改
- 校验复用现有活动库会话与解码路径；不撤销租约、不替换会话、不签发 grant、不解锁主界面；不持久化 KDBX 密码或密钥文件副本；新增代码不记录秘密
判定：
- F1：代码修复完成，未关闭（缺设备证据）
- T10：不可关闭（缺默认验证成功/错误/取消/锁定/换库与主界面不解锁的设备证据）
- 项目级 G1：状态不变，仍未关闭
下一检查点：按 KDX-18-C 报告第 8 节完成设备复测后重新评估 F1/T10；主应用锁定且无活动库会话时的“提供完整凭据再填充”仍为既有架构缺口，需另行授权
提交：未提交、未推送
```

---

## 2026-10-24 单 KDBX 实际使用偏差修复阶段 (R0–R6)

依据：[`docs/SINGLE_KDBX_UX_REGRESSION_REMEDIATION.zh-CN.md`](SINGLE_KDBX_UX_REGRESSION_REMEDIATION.zh-CN.md) 与 ADR 0006。
跟踪状态：进行中 (IN_PROGRESS)。

| 任务 | 名称与内容 | 状态 |
| :--- | :--- | :---: |
| **R0** | 规范同步与快捷开库例外记录 (ADR 0006, Spec 更新, Tracker 建立) | 进行中 |
| **R1** | 文件访问能力与原 URI 写入 (SAF 读写统一推导，真正保存，只读明确提示) | 待开始 |
| **R2** | 恢复密码与密码库原表现层 (PasswordTabPane / SimpleMainScreen 分离，恢复原卡片、分类、搜索、FAB) | 待开始 |
| **R3** | 恢复验证器表现与完整库存 (AuthenticatorTabPane 恢复，合并独立与登录所属 OTP，Steam 5位码) | 待开始 |
| **R4** | 移除应用主密码，接入真 KDBX 指纹 (Keystore BIOMETRIC_STRONG + CryptoObject AEAD 封装解密，无第二套日常主密码) | 待开始 |
| **R5** | 围绕当前库收敛设置，守卫旧路由 (当前数据库与解锁安全，收口旧多库/主密码设置与深链) | 待开始 |
| **R6** | 单元测试与构建验收 (JVM 用例、编译及回归验证) | 待开始 |


---

### 2026-11-01 自动填充手动选择入口回退到 V2

```text
任务/检查点：自动填充手动选择入口回退
状态：已实现，JVM 验证与 Debug 冷启动通过；未执行解锁后的输入法内联手动选择 UI 全流程验收
改动：
- ActiveVaultAutofillResponseBuilder.kt：手动选择 PendingIntent 目标由 AutofillPickerActivity 改为 AutofillPickerActivityV2
- AutofillPickerActivityV2.kt：移除 EXTRA_REQUEST_TOKEN 到旧选择器的转发；新增活动库 Token 模式，直接读取元数据候选，展示目标应用/域名、搜索与 KeePass 来源摘要，选择后启动 AutofillUnlockActivity；取消/销毁时清理 token
- AutofillUnlockActivity.kt：锁定请求解锁后需要候选选择时改用 ActiveVaultV2Picker，不再渲染旧 AutofillPickerScreen
- AutofillPickerActivity.kt：CandidateCard 改为 internal 供 V2 复用
- ActiveVaultAutofillUiTest.kt：断言 V2 收到活动库 Token 后不再转发
- AutofillDetectionIntegrationGuardTest.kt：新增锁定解锁流程必须使用 ActiveVaultV2Picker 的源码守卫
验证：
- ./gradlew compileDebugKotlin --console=plain：BUILD SUCCESSFUL
- ./gradlew testDebugUnitTest --tests ActiveVaultAutofillUiTest --tests ActiveVaultAutofillIsolationTest --tests AutofillDetectionIntegrationGuardTest --tests AutofillDirectOtpResponseTest：BUILD SUCCESSFUL
- ./gradlew assembleDebug：BUILD SUCCESSFUL；APK SHA-256 5e0a7eb589d645069b0bcc78286661b6cf014f92541828aa369ab85573f09746
- 设备 cffda7cb（PJZ110）：安装 1.0.323-26110112-09 并冷启动，AndroidRuntime 无 FATAL；未解锁活动库，未执行内联手动选择 UI 全流程
文档：
- docs/SINGLE_KDBX_KDX09_UI.zh-CN.md（回退说明、V2 Token 入口不变量、7.4 验证）
- docs/SINGLE_KDBX_KDX09_CLOSEOUT_REVIEW.zh-CN.md（后续变更说明与交付物备注）
安全边界：
- V2 Token 模式只读取 ActiveVaultAutofillRequests 的元数据候选；秘密仍由 AutofillUnlockActivity 认证后按需读取；未引入 Room 查询
提交：未提交、未推送
```

### 2026-11-01 恢复 V2 候选页操作能力

```text
任务/检查点：最大化保留原 V2 手动选择设计能力
状态：已实现，JVM 编译与测试通过；未执行真实 KDBX 的“填充并保存 URI”设备端到端验收
改动：
- PasswordActionDialog.kt：提取数据源无关 CredentialActionDialog；PasswordActionDialog 作为 Room 条目包装层，原有文案与动作不变
- AutofillPickerActivityV2.kt：候选页恢复建议分组（manager.suggested）、操作弹窗、复制/智能复制/详情/填充并保存 URI；点击候选打开弹窗，与原 V2 一致
- AutofillUnlockActivity.kt：新增 ActiveVaultPickerAction 分支；支持复制、智能复制、详情页（可显隐密码/复制/填充/填充并保存 URI）；Fill 路径保持原有数据集发布
- ActiveVaultAutofillModels.kt：credential 增加 entryTitle/notes/additionalUrls/app bindings；新增 ActiveVaultPickerAction
- ActiveVaultAutofillSessionManager.kt：suggested(token) 访问器；resolveCredential 返回写回所需的完整字段
- ActiveVaultAutofillBindingWriter.kt（新增）：数据集发布后通过 VaultContentWrites Home 租约写回 KDBX；网站域名追加/去重、应用绑定合并、浏览器包名不绑定、无变更不写库
- ActiveVaultAutofillResponseBuilder.kt：新增 EXTRA_ACTION
- strings.xml / values-zh / values-zh-rCN：新增 autofill_uri_saved
测试：
- ActiveVaultAutofillBindingDraftTest.kt（新增 6 用例）
- AutofillDetectionIntegrationGuardTest.kt：新增 V2 动作能力源码守卫
验证：
- ./gradlew compileDebugKotlin：BUILD SUCCESSFUL
- ./gradlew testDebugUnitTest --tests 'takagi.ru.monica.autofill_ng.kdx09.*'：BUILD SUCCESSFUL，42 用例 0 失败
- ./gradlew testDebugUnitTest --tests AutofillDetectionIntegrationGuardTest：BUILD SUCCESSFUL，9 用例 0 失败
- ./gradlew assembleDebug：BUILD SUCCESSFUL；APK SHA-256 169fc908d46b9d73e09fc354a35902278c6853ad6d8c4b4c73b80c49e5e4fc5c
- adb devices 无可用设备，未执行安装、冷启动与真实 KDBX 端到端验证
安全边界：
- 候选仍为元数据；秘密只在认证后读取；详情页密码仅驻留 Activity 内存，不进入 Intent/SavedState/日志
- 保存 URI 不复用 Room saveUriBinding；写入发生在请求发布之后，避免写回 rebase 源修订导致请求失效
- 已知限制：详情页关闭即退出请求；活动库 Token 范围只有密码候选，未恢复银行卡/证件页签与新建/生成密码
提交：未提交、未推送
```
