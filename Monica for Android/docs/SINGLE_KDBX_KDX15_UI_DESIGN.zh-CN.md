# KDX-15-UI 手动备份、恢复与逐次授权明文导出 UI 设计规范

- **任务 ID**：`KDX-15-UI`（KDX-15 的交互与表现层设计切片）
- **日期**：2026-10-24
- **分支**：`no-bitwarden`
- **基线**：`63504e6c`
- **角色**：Android UX / Compose 设计师（备份/恢复/明文导出交互与视觉）
- **定位**：单 KDBX 架构下手动备份、手动恢复与逐次授权明文导出界面的交互、视觉、文案及可访问性规范，严格对齐规格 T22 与 T23。

---

## 1. 设计背景与核心架构不变量

在 Monica 单 KDBX 架构（遵循 [ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)、[ADR 0004](adr/0004-keepass-only-business-storage.md) 与 [直接解锁规格](SINGLE_KDBX_DIRECT_UNLOCK_SPEC.zh-CN.md)）中，数据库的持久化完全依托外部 KDBX 文件，业务条目全面去除应用本地持久存储。

根据 T22 与 T23 的规格要求，备份、恢复与导出涉及核心安全边界，必须遵守以下不可逾越的架构不变量：

### 1.1 T22 手动备份边界
1. **快照一致性与非机密范围**：
   - 手动备份仅生成当前活动保险库的**一致性加密 KDBX 快照**以及必要的非秘密应用显示偏好设置；
   - **严禁打包开库材料**：绝对不打包主密码、密钥文件明文/二进制副本、会话内存缓存或任何派生密钥。
2. **外部密钥文件绝对隔离与提醒**：
   - 若当前保险库使用了外部密钥文件，备份文件中**绝对不包含该密钥文件副本**；
   - 界面必须醒目提示用户：恢复备份时仍需自行提供原外部密钥文件，用户须自行将密钥文件单独妥善备份至安全离线介质。

### 1.2 T22 手动恢复边界
1. **显式重新提供原凭据**：
   - 恢复流程必须要求用户**显式重新输入原主密码并/或指定原外部密钥文件**；
   - Monica 绝对不会使用当前已打开库的密码或任何系统凭据尝试自动解锁待恢复的备份文件。
2. **旧 Monica 业务条目隔离保护**：
   - 若待恢复的备份属于旧版本 Monica（含旧本地 SQLite/Room 业务行，即 KeePass-Only 实施前旧数据）：
   - 恢复引擎**坚决不将旧本地业务行直接恢复为可编辑本地库**，亦不自动混入活动 KDBX；
   - 界面必须向用户展示“旧条目隔离预览提醒”，明确告知这些旧条目已被放入受限的“历史数据迁移预览”专区，仅供用户按需挑选转存。
3. **只读存储阻断**：
   - 若备份文件来源于只读存储介质，单 KDBX 架构坚决拒绝将其恢复为可写活动库，避免引发不可预期的写失败异常。

### 1.3 T23 逐次授权明文导出边界
1. **逐次身份复核门禁（Per-Action Authentication）**：
   - 明文导出（CSV、JSON、未加密 XML）是极高危操作；
   - **即便当前活动库处于已解锁状态，每次发起导出也必须强制重新复核身份**（生物识别或主密码二次输入），坚决不复用当前开库会话作为导出授权。
2. **零应用侧明文中间文件保证（Zero Temp Files Guarantee）**：
   - 数据通过 Android 存储访问框架（SAF）**直接流式写入用户指定的外部输出流（OutputStream）**；
   - **绝对禁止**在应用私有目录（`cacheDir`、`filesDir`）或公共缓存中创建任何明文中间临时文件。
3. **物理无撤回承诺（No-Retraction Commitment）**：
   - 数据一旦流式写入外部存储，其物理控制权即脱离 Monica；
   - 若用户在导出过程中主动取消，或发生锁屏/超时/任务移除中断，Monica 将立即截断并销毁内存流；
   - 界面必须明确告知：**已落盘至外部文件的部分内容在物理上无法撤回**，用户须自行前往文件管理器手动清理该不完整文件。
4. **事后文件清理强提醒**：
   - 导出完成后，界面必须展示醒目的清理提示卡片，强烈建议用户在使用完毕后立即永久删除该明文文件并清空回收站。

---

## 2. 完整流程与状态动作矩阵

### 2.1 工作流 A：手动备份（Manual Backup 7 态）

```mermaid
flowchart TD
    B01["B01: Idle<br>(备份概览与说明)"] --> CheckKey{"是否绑定外部密钥文件?"}
    CheckKey -- 是 --> B02["B02: KeyFileNotice<br>(密钥文件未打包警示)"]
    CheckKey -- 否 --> B03["B03: SelectingTarget<br>(调起 SAF 文件选择器)"]
    B02 --> B03
    B03 --> B04["B04: PreparingSnapshot<br>(校验一致性锁与生成快照)"]
    B04 --> B05["B05: ExportingSnapshot<br>(流式写入目标 SAF URI, 拦截返回)"]
    B05 -- 写入完成 --> B06["B06: Success<br>(SHA-256 校验和与凭据提醒)"]
    B05 -- 空间不足/权限异常/取消 --> B07["B07: Failed / Aborted<br>(原库未受影响声明)"]
```

| 状态 ID | 状态名称 | 触发条件 / 前置要求 | 允许显示的界面要素 | 可用交互动作 | 返回 / 取消行为 | 恢复入口与安全断言 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **B01** | **Idle (备份概览)** | 活动库处于解锁有效状态，进入备份设置页 | 保险库名称、业务条目数量、是否包含外部密钥文件徽标、T22 安全边界说明卡片 | 点击“选择存储目标并开始备份” | 正常返回上一级设置 | 锁定状态下禁用入口并提示先解锁 |
| **B02** | **KeyFileNotice (密钥文件警示)** | 用户触发备份，且当前库绑定了外部密钥文件 | 红色警示卡片、密钥文件名、离线单独备份提醒、确认按钮、放弃按钮 | 点击“我已备份，继续”、点击“取消” | 点击取消安全返回 B01 | 明确备份不包含密钥文件副本 |
| **B03** | **SelectingTarget (SAF 选择)** | 用户确认密钥文件提醒，系统调起 `CreateDocument` | 居中等待指示器、提示用户在系统 SAF 中指定文件名与路径 | 系统文件选择器交互 | 取消选择平滑返回 B01 | 依赖系统 SAF 授权写入路径 |
| **B04** | **PreparingSnapshot (快照准备)** | SAF 目标 URI 已获取，开始校验一致性 | 循环加载指示器、文案“正在校验活动库事务锁并生成一致性快照…” | 无（拦截重复点击） | 允许取消返回 B01 | 确保快照不处于未提交事务脏状态 |
| **B05** | **ExportingSnapshot (快照流式写入)** | 快照校验就绪，正在写入 SAF OutputStream | 线性进度条、百分比、已写入字节数、临界区警告文案、中止按钮 | 点击“中止备份” | **拦截系统返回键与返回手势** | 临界区保护；中止时安全关闭流 |
| **B06** | **Success (备份成功)** | 快照写入完成并通过完整性校验 | 大号成功对勾、目标文件名、大小、**SHA-256 校验和**、凭据恢复提醒卡片 | 点击“完成并返回” | 点击或按返回键返回 B01 / 设置 | 文件由原凭据完整加密，无明文泄露 |
| **B07** | **Failed / Aborted (失败或取消)** | 存储空间不足、SAF 权限丢失、IO 异常或主动取消 | 错误图标、失败原因详情、“原保险库状态未发生改变”声明卡片 | 点击“重试备份”、点击“返回” | 点击返回退至 B01 | 源数据库字节未动，无悬挂临时文件 |

---

### 2.2 工作流 B：手动恢复（Manual Restore 9 态）

```mermaid
flowchart TD
    R01["R01: Idle<br>(选择恢复方式)"] --> R02["R02: SelectingBackupFile<br>(SAF 选取外部备份)"]
    R02 --> R03["R03: InputCredentials<br>(输入原密码 / 挑选外部密钥文件)"]
    R03 --> R04["R04: VerifyingCredentials<br>(解密校验与完整性分析)"]
    R04 -- 包含旧本地条目 --> R05["R05: LegacyEntriesNotice<br>(旧数据隔离与受限迁移审查)"]
    R04 -- 纯 KDBX 备份 --> R06["R06: ConfirmRestore<br>(活动库替换最终确认)"]
    R05 -- 勾选知晓条款 --> R06
    R06 --> R07["R07: Restoring<br>(原子落盘并回放索引, 拦截返回)"]
    R07 -- 恢复成功 --> R08["R08: Success<br>(活动库平滑切换)"]
    R04/R07 -- 密码错误/损坏/只读 --> R09["R09: Failed<br>(分类错误反馈与只读指引)"]
```

| 状态 ID | 状态名称 | 触发条件 / 前置要求 | 允许显示的界面要素 | 可用交互动作 | 返回 / 取消行为 | 恢复入口与安全断言 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **R01** | **Idle (恢复入口)** | 用户从设置中点击“从外部备份恢复” | 恢复格式说明（.monicabackup / .kdbx）、T22 规范说明（需显式提供原凭据、旧本地条目隔离） | 点击“在外部存储中挑选备份文件” | 正常返回上一级设置 | 严禁读取当前库密码冒充恢复凭据 |
| **R02** | **SelectingBackupFile (挑选文件)** | 系统调起 `OpenDocument` | 居中等待指示器、提示用户选择合法备份文件 | 系统文件选择器交互 | 取消选择返回 R01 | 验证 MIME 类型与文件合法性 |
| **R03** | **InputCredentials (输入原凭据)** | 备份文件选取成功，解析 Header | 备份文件名、文件大小、原主密码输入框（带掩码切换）、外部密钥文件选择卡片、错误提示 | 输入密码、切换掩码、点击调起 SAF 挑选密钥文件、点击“校验凭据” | 按返回键提示放弃并回退 R01 | **有效性约束**：密码非空或已选密钥文件至少满足其一 |
| **R04** | **VerifyingCredentials (凭据验证中)** | 用户提交凭据，尝试解密备份头与索引 | 循环进度指示器、文案“正在验证凭据与备份完整性…” | 无 | 允许取消回退 R03 | 凭据错误直接转 R09 |
| **R05** | **LegacyEntriesIsolatedNotice (旧条目隔离审查)** | 备份包含旧版 Monica SQLite 本地业务数据 | 隔离警示卡片、已隔离条目总数、KeePass-Only 不直接恢复为本地库说明、显式知晓复选框 | 阅读条款、勾选复选框、点击“继续” | 按返回键回退至 R03 | **T22 约束**：旧本地条目绝不直接恢复为可编辑本地库 |
| **R06** | **ConfirmRestore (确认切换)** | 凭据合法且旧数据条款已审查 | 来源文件名、KDBX 条目总数、隔离旧条目数、活动库切换影响说明卡片 | 点击“确认恢复”、点击“取消” | 点击取消返回 R03 / R01 | 告知原活动库文件在原位置保持不变 |
| **R07** | **Restoring (原子恢复中)** | 用户确认恢复，核心替换活动库并回放索引 | 模态进度条、“正在原子写入新活动库并回放索引…” | **禁止交互** | **严格拦截返回键与手势** | 临界区保护；确保新库完整落盘 |
| **R08** | **Success (恢复成功)** | 恢复完成，活动库已无缝切换 | 成功大图标、新活动库名称、加载条目总数、旧条目隔离迁移指引 | 点击“进入活动保险库” | 点击或按返回键跳转至主页并刷新 | 内存会话与租约更新，无需冷重启 |
| **R09** | **Failed (恢复失败)** | 凭据错误、备份文件截断损坏，或目标介质只读 | 错误大图标、失败分类标题、详情描述、只读存储另存指导卡片 | 点击“重新输入凭据”、点击“返回” | 点击返回退回 R01 | 只读目标坚决阻断；原库保持原状 |

---

### 2.3 工作流 C：逐次授权明文导出（Plaintext Export 9 态）

```mermaid
flowchart TD
    E01["E01: Idle<br>(高危导出入口)"] --> E02["E02: ConfigureScope<br>(选择范围: 全库/分类/勾选 & 格式: CSV/JSON/XML)"]
    E02 --> E03["E03: HighRiskWarningReview<br>(红框高危审查: 明文暴露 + 物理无撤回双重勾选)"]
    E03 -- 双重勾选通过 --> E04["E04: PerActionIdentityGate<br>(逐次身份复核: 生物识别 / 主密码)"]
    E04 -- 认证成功 --> E05["E05: SelectingTargetFile<br>(SAF 指定外部明文文件)"]
    E05 --> E06["E06: StreamingExport<br>(直接流式写入, 拦截返回, 零本地临时文件)"]
    E06 -- 写入完成 --> E07["E07: SuccessAndCleanup<br>(导出成功 & 立即彻底删除警示)"]
    E06 -- 用户终止 / 锁屏 / 超时 --> E08["E08: AbortedOrLockTerminated<br>(流已截断, 部分外部写入无法撤回提示)"]
    E06/E04 -- 认证失败 / IO 异常 --> E09["E09: Failed<br>(错误详情与重试)"]
```

| 状态 ID | 状态名称 | 触发条件 / 前置要求 | 允许显示的界面要素 | 可用交互动作 | 返回 / 取消行为 | 恢复入口与安全断言 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **E01** | **Idle (明文导出入口)** | 用户从设置-安全中心进入明文导出 | 高危操作醒目标记（红色/橙色 Accent）、库条目总数、格式概述 | 点击“配置导出范围与格式” | 正常返回上一级设置 | 每次进入必须独立授权 |
| **E02** | **ConfigureScope (配置范围与格式)** | 用户确认进入配置 | 范围单选组（全库导出 / 按分类筛选）、分类多选列表、格式 FilterChip（CSV / JSON / KEEPASS_XML） | 选择范围、勾选分类、切换格式、点击“下一步：高危风险审查” | 返回 E01 | **范围约束**：按分类导出时分类不得为空 |
| **E03** | **HighRiskWarningReview (高危审查)** | 范围配置有效，进入风险审查 | **全红框强警示卡片**、预计导出条目数、格式名称、**双重确认复选框**（明文暴露风险、物理无撤回承诺） | 阅读条款、逐项勾选确认、点击“进入身份复核”、点击“放弃导出” | 点击放弃或按返回键安全返回 E02 | **防误触屏障**：必须两项均显式勾选后，“进入身份复核”按钮才激活 |
| **E04** | **PerActionIdentityGate (身份复核)** | 双重勾选完成，发起系统身份复核 | 标题“明文导出二次身份复核”、生物识别认证按钮（指纹/人脸）、主密码输入框（掩码）、核验按钮 | 触发生物识别、输入主密码、点击核验、点击取消 | 点击取消返回 E03 | **T23 核心约束**：不得沿用当前解锁态，必须逐次重新核验身份 |
| **E05** | **SelectingTargetFile (SAF 挑选输出)** | 身份核验通过，调起 SAF 创建文件 | 居中等待指示器、提示用户指定外部明文存储目标 | 系统文件选择器交互 | 取消选择安全返回 E01 | 确保输出直接流向外部 URI |
| **E06** | **StreamingExport (直接流式写入)** | 用户指定 SAF 目标，流式写入中 | 实时进度条、已写入条目计数、总条目数、百分比、“正在直接流式写入外部目标，无本地临时文件”声明、中止按钮 | 点击“立即中止导出并截断写入流” | **严格拦截系统返回键与手势** | **零明文临时文件**：直接向 SAF 输出；中止立即截断 |
| **E07** | **SuccessAndCleanup (导出成功与清理)** | 流式写入完成并刷新落盘 | 成功大图标、目标文件名、导出总条数、格式、**红色清理特别警示卡片**（提醒立即使用并永久彻底删除） | 点击“完成并关闭” | 返回安全中心首页 | 强提示文件未加密，防范外部泄密 |
| **E08** | **AbortedOrLockTerminated (中断终止)** | 用户点击中止，或**检测到锁屏/超时/失权** | 红色警告大图标、终止原因（主动中止 / 锁屏超时终止）、**部分已写入内容物理无法撤回提示**、手动清理指引 | 点击“返回安全中心” | 返回安全中心 | 内存流彻底销毁；引导用户前往目标手动删除部分写入文件 |
| **E09** | **Failed (导出失败)** | 密码复核失败、SAF 权限受限或磁盘写入失败 | 错误大图标、错误描述 | 点击“重试核验”、点击“返回” | 返回 E02 / E01 | 原库安全无损 |

---

## 3. 核心警示与告知文案设计（中英文对照表规范）

针对手动备份、恢复与明文导出的核心安全边界，整理严密的中英文对照表：

| 编号 | 场景 / 键名 | 中文文本（`values-zh-rCN` / `values-zh`） | 英文文本（`values`） | 语义目的与设计考量 |
| :---: | :--- | :--- | :--- | :--- |
| **W01** | **备份不含凭据声明**<br>`backup_risk_no_credentials` | 备份仅包含当前加密的 KDBX 快照与非秘密显示设置。绝不打包主密码、密钥文件明文/二进制副本或开库会话缓存。从备份恢复时必须显式提供原主凭据。 | The backup only includes a consistent encrypted KDBX snapshot and non-secret preferences. Master passwords, key files, and active session caches are NEVER bundled. Original credentials must be provided explicitly upon restore. | 消除用户对备份包包含密码的误解，对齐 T22。 |
| **W02** | **密钥文件不备份声明**<br>`backup_risk_no_keyfile_copy` | 当前保险库绑定了外部密钥文件 [%1$s]。为确保最高安全隔离，生成的备份文件绝对不包含密钥文件的副本。未来从该备份恢复时，您必须自行提供原外部密钥文件。请务必将该密钥文件单独妥善备份！ | This vault is secured by an external key file [%1$s]. The backup archive strictly DOES NOT contain a copy of this key file. You must supply the original external key file when restoring. Please back up your key file separately in a secure medium! | 强化单 KDBX 架构中绝无内部密钥文件副本的铁律。 |
| **W03** | **SHA-256 校验和提示**<br>`backup_success_checksum_hint` | 备份创建成功。建议您核对或记录上述 SHA-256 校验和，以便在未来需要时独立验证备份文件的完整性。 | Backup created successfully. We recommend recording the SHA-256 checksum above to independently verify file integrity in the future. | 提供专业级数据完整性保障指引。 |
| **W04** | **恢复显式凭据要求**<br>`restore_explicit_credentials_required` | 为保障零知识安全，恢复备份必须重新输入该备份加密时使用的原主密码，或重新指定原外部密钥文件。 | To uphold zero-knowledge security, restoring from a backup requires you to explicitly enter the original master password or supply the original key file used to encrypt it. | 明确恢复时不能跳过凭据验证。 |
| **W05** | **旧本地条目隔离说明**<br>`restore_legacy_entries_isolated_title` | 检测到旧版 Monica 本地业务条目（已隔离 %1$d 条） | Legacy Monica Local Entries Detected (%1$d items isolated) | 醒目标识旧版数据。 |
| **W06** | **旧本地条目隔离细则**<br>`restore_legacy_entries_isolated_desc` | 根据 KeePass-Only 单 KDBX 架构规范，旧版本本地库业务数据不再直接恢复为可编辑本地库，亦不会自动混入当前活动 KDBX。恢复完成后，这些条目将在受限的“历史数据迁移预览”中可见，供您按需挑选转存至活动库。 | Under the KeePass-Only Single-KDBX architecture, legacy local database entries are no longer restored as an editable local database, nor merged into the active KDBX. Once restored, these entries will be isolated in a restricted migration preview for manual export. | 明确旧本地数据不落地为本地库，对齐 T22 与 ADR 0004。 |
| **W07** | **旧条目隔离知晓勾选**<br>`restore_legacy_checkbox_acknowledge` | 我已了解旧业务条目将被隔离保护，仅供受限迁移预览。 | I understand that legacy local entries will be isolated and available only in a restricted migration preview. | 强制用户确认知晓数据隔离形态。 |
| **W08** | **活动库替换说明**<br>`restore_confirm_switch_active_vault` | 恢复成功后，应用将立即切换至该库作为当前单活动库。原活动库文件在原外部位置保持不变，不会被删除。 | Upon successful restore, this database will become your single active vault. Your existing active vault file remains untouched at its external location and will not be deleted. | 消除用户对原有外部文件的被删除担忧。 |
| **W09** | **只读恢复阻断说明**<br>`restore_failed_readonly_storage` | 目标存储为只读模式。单 KDBX 架构拒绝将只读备份恢复为可写活动库。请先将文件复制到具备写入权限的存储位置后再重试。 | The destination is in a read-only storage location. Single-KDBX architecture prohibits restoring a read-only backup as a writable active vault. Please copy the file to a writable destination before trying again. | 明确只读拒绝原因。 |
| **W10** | **明文导出高危警告**<br>`export_plaintext_high_risk_badge` | 高危操作：导出的文件完全未加密，任何接触到该文件的人员均可立即查阅所有密码明文！ | HIGH RISK: Exported files are completely unencrypted. Anyone with access to the file can view all passwords in plaintext! | 突出明文暴露风险。 |
| **W11** | **明文暴露风险勾选**<br>`export_plaintext_risk_exposure_checkbox` | 【明文暴露风险】导出的文件不包含任何加密或访问保护，任何读取该文件的人员均可直接查阅密码。Monica 将通过 SAF 直接流式写入，不产生本地私有临时明文文件。 | [Plaintext Exposure Risk] The exported file has no encryption or access control. Anyone with file access can view passwords. Monica streams directly to SAF without creating local temp files. | 风险责任确认项 1。 |
| **W12** | **物理无撤回承诺勾选**<br>`export_plaintext_risk_no_retraction_checkbox` | 【无撤回承诺】内容一旦写入外部存储，其物理访问权即脱离 Monica 控制。即便中途取消导出或设备锁定，已流式落盘的外部文件部分在物理上无法撤回，需您自行前往外部存储手动清理。 | [No-Retraction Commitment] Once data is written to external storage, Monica cannot retract or wipe it. If the export is cancelled or the device is locked, partially written external data cannot be revoked and must be manually deleted. | 风险责任确认项 2，对齐 T23。 |
| **W13** | **逐次身份核验标题**<br>`export_plaintext_identity_gate_title` | 明文导出二次身份复核 | Secondary Identity Verification for Plaintext Export | 明确身份复核场景。 |
| **W14** | **零本地临时文件提示**<br>`export_plaintext_zero_temp_files_desc` | 正在直接流式写入目标 SAF URI，未在应用内部私有目录或缓存区生成任何明文中间文件。 | Streaming directly to user-selected SAF URI. Zero plaintext intermediate files are created in app private storage or cache. | 承诺零临时文件留存。 |
| **W15** | **事后安全彻底清理**<br>`export_plaintext_cleanup_warning` | 该文件包含未经保护的明文凭据。在您完成目标传输或打印后，请立即永久删除该文件，切勿将其长期存留在公用目录或未加密云盘中！ | This file contains unprotected plaintext credentials. After finishing transfer or printing, PERMANENTLY DELETE THIS FILE immediately and empty your trash/recycle bin! | 引导用户事后主动清理明文文件。 |
| **W16** | **中断后手动清理提示**<br>`export_plaintext_interrupted_manual_cleanup` | 导出已因取消或设备锁定而立即终止。为防泄密，应用端写入流已彻底销毁。但此前已写入外部文件的 %1$d 条记录物理上无法撤回，请立即在文件管理器中手动删除该外部文件！ | Export was immediately aborted due to user cancellation or device lock. To prevent leaks, app streams were destroyed. However, the %1$d entries already written to the external file cannot be revoked. Please delete the external file manually! | 应对中断时外部半写文件的处置指引。 |

---

## 4. 界面形态与组件复用规范

### 4.1 界面形态选型

1. **主形态：全屏自适应配置工作流 (`Scaffold` + `TopAppBar`)**：
   - 手动备份全屏工作流：`ActiveVaultBackupScreen`
   - 手动恢复全屏工作流：`ActiveVaultRestoreScreen`
   - 明文导出全屏工作流：`ActiveVaultPlaintextExportScreen`
   - **选型理由**：备份恢复与明文导出均属于多步骤、带有高危风险审查卡片、长篇条款确认、密码与密钥文件复合选择的工作流。在移动端及小屏设备上，全屏页面具备最稳健的垂直滚动承载能力，能够天然结合 `imePadding()` 与系统返回键处理，杜绝弹窗高度受限导致的按钮遮挡或文字截断。
2. **辅助兼容形态：设置中心概览卡片 (`ActiveVaultBackupRestoreHubCard`)**：
   - 嵌入在“设置 -> 同步与备份”或“数据库管理”主列表中，清晰罗列“创建加密快照”、“从外部备份恢复”与“明文数据导出 (高危)”三个操作项，并展示当前库绑定状态与安全徽标。

### 4.2 Monica 现有组件与 Material 3 令牌复用

严格遵守项目既有设计语言，不引入无关通用组件：

1. **容器与圆角**：
   - 面板卡片容器：统一复用 [`DatabaseManagementPanelShape`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/screens/DatabaseManagementComponents.kt#L37) (`RoundedCornerShape(24.dp)`)；
   - 内部子项与输入框：统一复用 [`DatabaseManagementFieldShape`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/screens/DatabaseManagementComponents.kt#L38) (`RoundedCornerShape(16.dp)`)；
   - 背景分层：外层 `surface`，卡片 `surfaceContainerLow`，深层引用卡片 `surfaceContainerHighest`。
2. **密码输入框规范**：
   - 统一复用 [`keepassCredentialKeyboardOptions`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/screens/KeePassCredentialKeyboardOptions.kt#L8)：
     * `keyboardType = KeyboardType.Text`
     * `autoCorrectEnabled = false`（严禁输入法进行联想补全或云端学习）
     * `capitalization = KeyboardCapitalization.None`
   - 默认采用 `PasswordVisualTransformation()` 遮罩；
   - 显式 `IconButton` 切换可见性，并具备完善的“显示密码”/“隐藏密码”无障碍语义。
3. **按钮分级规范**：
   - 主确认动作（如“选择存储目标并开始备份”）：`Button`
   - 次级操作（如“选择密钥文件”）：`FilledTonalButton`
   - 取消或返回动作：`OutlinedButton`
   - 高危操作（如“放弃明文导出”、“中止备份”）：使用 `colorScheme.error` 渲染。

---

## 5. 交互、视觉与无障碍适配规范检查表

### 5.1 深色主题色彩令牌与高对比度规范 (WCAG AA/AAA)

- [x] **色彩令牌严禁硬编码**：
  - 严禁在 Composable 内部硬编码 `#FFFFFF`、`#000000` 或纯灰；
- [x] **高危警示卡片对比度 (WCAG AAA)**：
  - 密钥文件未打包警示（B02）、明文导出高危审查（E03）、事后清理强提醒（E07）以及中断警示（E08）统一采用 `MaterialTheme.colorScheme.errorContainer` 配景与 `MaterialTheme.colorScheme.onErrorContainer` 文字；
  - 在深色模式下，M3 的 `onErrorContainer` 与 `errorContainer` 满足 **7:1 以上的超高对比度**，确保强光或弱视用户均能清晰辨识危险条款；
- [x] **成功状态视觉反馈**：
  - 成功界面（B06、R08、E07）统一采用 `MaterialTheme.colorScheme.primary` 表现大号对勾与核心标题。

### 5.2 大字体缩放 (>1.3x - 2.0x) 与横屏/小屏防挤出防护

- [x] **根容器弹性自适应**：
  - 页面主内容区域最外层全部配置 `Modifier.verticalScroll(rememberScrollState())`；
  - 弃用固定高度 `Modifier.height(xxx.dp)`，改用 `wrapContentHeight()` 或 `heightIn(min = 48.dp)` 弹性尺寸；
- [x] **横屏极限空间测试 (720x360dp, 1.4x 字体)**：
  - 在低高度横屏模式下，审查条款段落与操作按钮平滑滚动，底部确认按钮绝对不被屏幕下边缘裁切；
- [x] **文本折行与截断**：
  - 核心说明文字必须允许自然折行（`maxLines` 设为 `Int.MAX_VALUE`）；
  - 文件路径与长校验和采用 `maxLines = 1` 配合 `TextOverflow.Ellipsis` 或独立卡片等宽排版。

### 5.3 软键盘焦点切换、遮挡避让与掩码开关

- [x] **根部 Padding 注入**：
  - `Scaffold` 配置 `Modifier.imePadding()`；
  - 键盘弹出时，界面滚动视口自动收缩，聚焦的密码输入框自动被推至可视区域上方；
- [x] **ImeAction 链**：
  - 密码输入框指定 `imeAction = ImeAction.Done`，用户点击输入法“完成”按键后自动收起虚拟键盘。

### 5.4 返回键与手势层级 (BackHandler Hierarchy)

- [x] **快照写入与流式导出临界区锁定**：
  - 在 `B05 ExportingSnapshot`、`R07 Restoring`、`E06 StreamingExport` 处于数据流写入磁盘的临界区期间，系统返回键与屏幕边缘手势被拦截：
    ```kotlin
    val isCritical = state is ManualBackupUiState.ExportingSnapshot ||
                     state is ManualRestoreUiState.Restoring ||
                     state is PlaintextExportUiState.Streaming
    BackHandler(enabled = isCritical) { /* 拦截系统返回键 */ }
    ```
  - 顶部 `TopAppBar` 的返回箭头设为 `enabled = false`；
  - 界面提供显式的“中止”按钮，允许用户安全触发受控的流关闭。

### 5.5 TalkBack 屏幕朗读语义、角色标注与实时反馈区域

- [x] **标题语义标记**：
  - 各卡片与小节标题添加 `Modifier.semantics { heading() }`，方便屏幕阅读器快速跳跃浏览；
- [x] **角色标注**：
  - 范围单选按钮配置 `Role.RadioButton`；
  - 责任审查确认项配置 `Role.Checkbox`；
  - 掩码显隐按钮包含准确的无障碍文本描述（“显示密码” / “隐藏密码”）；
- [x] **实时播报区域 (Live Region)**：
  - `B05 ExportingSnapshot` 与 `E06 StreamingExport` 容器配置 `Modifier.semantics { liveRegion = LiveRegionMode.Assertive }`，进度递增或进入临界区时 TalkBack 能够即时插话通知；
  - `B06 Success`、`R08 Success`、`E07 Success` 配置 `LiveRegionMode.Polite`，成功落盘后即时朗读“备份/恢复/导出完成”；
  - `E08 AbortedOrLockTerminated` 配置 `LiveRegionMode.Assertive`，第一时间向视障用户警示部分外部文件无法撤回并播报手动清理指引。

---

## 6. Compose 独立静态预览设计与实现

在 [`takagi.ru.monica.ui.settings.kdx15.ActiveVaultBackupRestoreExportPreview.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/settings/kdx15/ActiveVaultBackupRestoreExportPreview.kt) 中实现了完整的纯 Compose Preview：

1. **状态契约实现**：完整定义了 `ManualBackupUiState`（7 态）、`ManualRestoreUiState`（9 态）、`PlaintextExportUiState`（9 态）、`RestoreCredentialsDraft`、`PlaintextExportDraft`、`ExportScope` 及 `PlaintextExportFormat`；
2. **表现层组件交付**：
   - `ActiveVaultBackupScreen`：手动备份全屏自适应页面；
   - `ActiveVaultRestoreScreen`：手动恢复全屏自适应页面；
   - `ActiveVaultPlaintextExportScreen`：明文导出全屏自适应页面；
   - 涵盖 18 个独立子视图与卡片组件；
3. **13 套静态 Preview 覆盖**：
   - `PreviewBackupIdleLight`（浅色模式手动备份概览）
   - `PreviewBackupIdleDark`（深色模式手动备份概览）
   - `PreviewBackupKeyFileNotice`（外部密钥文件离线不备份警示卡片）
   - `PreviewBackupExporting`（快照流式写入进度与临界区保护）
   - `PreviewBackupSuccess`（备份成功、SHA-256 校验和与恢复凭据提示）
   - `PreviewRestoreInputCredentials`（恢复凭据输入表单）
   - `PreviewRestoreLegacyNotice`（旧版本本地业务条目隔离审查）
   - `PreviewRestoreConfirmSwitch`（活动库切换最终确认）
   - `PreviewPlaintextHighRiskWarning`（明文导出高危风险与双重勾选审查）
   - `PreviewPlaintextIdentityGate`（逐次身份复核门禁）
   - `PreviewPlaintextStreaming`（明文直接流式输出与零本地临时文件提示）
   - `PreviewPlaintextAbortedDueToLock`（因锁屏导致中断的物理无撤回警示）
   - `PreviewLandscapeLargeFont`（横屏 720x360dp、1.4x 大字体防挤出预览）。

---

## 7. 单元测试与状态校验

在 [`takagi.ru.monica.ui.settings.kdx15.BackupRestoreExportUiStateTest.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/test/java/takagi/ru/monica/ui/settings/kdx15/BackupRestoreExportUiStateTest.kt) 中编写了 10 个测试用例，覆盖：
1. 恢复凭据草稿在空密码且无密钥文件时判定无效；
2. 恢复凭据草稿支持仅密码输入；
3. 恢复凭据草稿支持仅密钥文件输入；
4. 恢复凭据草稿准确识别复合凭据；
5. 旧本地条目隔离知晓条款的显式勾选状态校验；
6. 明文导出按分类范围在空列表时判定无效，禁止进入身份复核；
7. 明文导出全库模式范围恒有效，但仍需双重勾选审查；
8. 明文导出双重高危确认（明文完全暴露风险 + 物理无撤回承诺）强校验；
9. 导出中断状态准确保留已部分写入数量与清理指引；
10. 备份成功状态准确保留 SHA-256 校验和与恢复密钥文件要求。

---

## 8. 接力契约与下游开发接口说明

当后续核心会话（KDX-15 业务/平台实现）接入真实逻辑时，表现层与核心业务模块之间的接口契约定义如下：

### 8.1 手动备份接口契约
```kotlin
interface ActiveVaultBackupManager {
    /** 准备备份并校验当前一致性锁 */
    suspend fun prepareBackupSnapshot(vaultId: String): Result<BackupSnapshotMetadata>

    /** 流式输出加密快照到指定 SAF OutputStream */
    suspend fun streamBackupSnapshot(
        vaultId: String,
        outputStream: OutputStream,
        onProgress: (bytesWritten: Long, totalBytes: Long) -> Unit
    ): Result<BackupCompleteReceipt>
}

data class BackupCompleteReceipt(
    val targetFileName: String,
    val totalBytes: Long,
    val sha256Checksum: String,
    val requiresExternalKeyFile: Boolean,
    val keyFileName: String?
)
```

### 8.2 手动恢复接口契约
```kotlin
interface ActiveVaultRestoreManager {
    /** 检查备份文件头，检测是否需要外部密钥文件及是否包含旧本地业务行 */
    suspend fun inspectBackupHeader(backupUri: Uri): Result<BackupHeaderInspection>

    /** 使用用户提供的凭据解密并恢复，将活动库切换至恢复目标 */
    suspend fun restoreAndSwitchActiveVault(
        backupUri: Uri,
        password: CharArray?,
        keyFileUri: Uri?
    ): Result<RestoreResult>
}

data class BackupHeaderInspection(
    val isKdbxFormat: Boolean,
    val containsLegacyLocalRows: Boolean,
    val legacyLocalRowCount: Int,
    val estimatedKdbxEntryCount: Int
)

sealed interface RestoreResult {
    data class Success(val newVaultId: String, val loadedEntries: Int, val isolatedLegacyEntries: Int) : RestoreResult
    data class InvalidCredentials(val message: String) : RestoreResult
    data class CorruptedArchive(val details: String) : RestoreResult
    object DestinationIsReadOnly : RestoreResult
}
```

### 8.3 逐次授权明文导出接口契约
```kotlin
interface ActiveVaultPlaintextExportManager {
    /** 逐次身份复核门禁验证 */
    suspend fun verifyIdentityForPlaintextExport(
        callerActivity: FragmentActivity,
        passwordFallback: CharArray?
    ): Result<Unit>

    /** 直接向 SAF OutputStream 流式输出明文条目 */
    suspend fun streamPlaintextExport(
        scope: ExportScope,
        format: PlaintextExportFormat,
        selectedCategoryIds: Set<String>,
        outputStream: OutputStream,
        onProgress: (current: Int, total: Int) -> Unit
    ): Result<PlaintextExportReceipt>
}

data class PlaintextExportReceipt(
    val exportedCount: Int,
    val format: PlaintextExportFormat
)
```

> [!CAUTION]
> **绝对禁止的反模式（Anti-patterns）**：
> - 严禁在调用 `streamPlaintextExport` 前后于应用缓存（`context.cacheDir`）生成 `.tmp`、`.csv` 或 `.json` 明文文件；
> - 严禁将明文密码或未加密私钥写入系统剪贴板（除非用户在导出后的条目详情中显式单独复制）；
> - 严禁因任何原因将旧备份中的本地业务行写回 `PasswordDatabase` 的业务表。

---

## 9. 残余风险与声明

1. **任务边界严格受限**：
   本工作为纯 UI 与交互设计切片（`KDX-15-UI`），交付物包括规范设计文档、独立静态 Preview 及状态机模型单元测试。未在正式导航图与正式设置界面中接入生产后端；
2. **KDX-15 父任务状态**：
   父任务 `KDX-15` 依旧严格保持为 `待开始` 状态。不得因本次 UI 交互设计完成而宣称规格 T22–T23 或风险关卡 G1 通过；
3. **下一步建议**：
   等待用户授权启动 KDX-15 的核心备份/恢复与明文流式导出开发，或进入其他已就绪任务。
