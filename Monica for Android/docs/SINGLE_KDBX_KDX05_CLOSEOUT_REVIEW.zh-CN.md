# 单 KDBX：KDX-05 全内容数据源、身份路由与旧状态隔离基础父任务收口评审

- **任务 ID**：`KDX-05`（全内容数据源、活动库范围、原生 UUID 与界面身份映射、写入发布门闩与旧状态识别/阻断）
- **评审日期**：2026-10-24
- **评审结论**：**KDX-05 满足全部退出条件，正式收口为 `已完成`**；**风险关卡 G1 仍不可判定通过**。
- **分支与基线**：`no-bitwarden`，基线 commit `23329ad3`。

---

## 1. 评审背景与子任务交付核查

KDX-05 是单 KDBX 直接开库体系的数据源与身份基石，负责确立“活动内容唯一来源为当前活动 KDBX 内存解码”、“内容主键权威身份唯一为 KDBX 原生 UUID”，并为所有业务模块（密码、OTP、笔记、卡包、Autofill、IME、Passkey）建立统一的数据索引契约、父子关系确定性映射、写入身份发布门闩以及旧状态（Room 旧行/旧密文/未完成恢复/pending transition）的隔离与阻断规范。

本任务划分为两个协同切片：
1. **`KDX-05-A`（全内容数据源与最小读模型/索引切片）**：
   - 确立唯一活动内容来源为当前活动 KDBX 在 `ActiveVaultAccessAuthority` 会话内解码出的内存条目；
   - 建立绑定 `sessionId + leaseId + databaseId + sourceId + sourceRevision + lockGeneration` 的无秘密元数据快照索引（`ActiveVaultContentIndex`）；
   - 定义权威身份原生 UUID（`Entry.uuid`）与界面 Key 编解码规范（`kdbx:<databaseId>:<nativeUuid>`），强制拒绝 Room 数字 ID、`room:`/`local:` 别名及跨库访问；
   - 9 个专用 JVM 用例（包含落盘探针与源码依赖守卫测试全部通过）。
2. **`KDX-05-B`（写入身份、关系映射与旧状态隔离切片）**：
   - 确立写入草稿无调用方预分配 ID，身份必须来自活动 KDBX 提交后读回的原生 UUID；
   - 建立原子提交后的租约复核与身份发布门闩（`ActiveVaultWriteIdentityService`）；
   - 建立根条目与嵌入式子项（`embedded-note`、`embedded-wallet`）的确定性映射（`#hex("<namespace>:<localKey>")`）；
   - 建立只读旧状态识别（Room 业务行/密文预览、pending transition 与未完成写入恢复严格阻断）；
   - 21 个专用 JVM 用例（包含落盘探针与源码依赖守卫测试全部通过）。

### 1.1 子切片交付物核查表

| 子切片 | 交付物类别 | 具体文件 / 产物路径 | 状态 / 提交 SHA |
| :--- | :--- | :--- | :--- |
| **KDX-05-A** | 核心读模型与索引 | [`ActiveVaultContentReadModel.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentReadModel.kt) | 已交付 (`7bfe2fdd`) |
| | 读模型实现记录 | [`docs/SINGLE_KDBX_KDX05A_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX05A_IMPLEMENTATION.zh-CN.md) | 已交付 (`66e2dd2f`) |
| | 读模型单元测试 | `ActiveVaultContentReadModelTest` (7)、`ActiveVaultContentProjectionIsolationTest` (2) | **9/9 passed** |
| **KDX-05-B** | 写入身份与关系映射 | [`ActiveVaultWriteIdentity.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultWriteIdentity.kt) | 已交付 (`ebec909d`) |
| | 写入与隔离实现记录 | [`docs/SINGLE_KDBX_KDX05B_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX05B_IMPLEMENTATION.zh-CN.md) | 已交付 (`090ab213`) |
| | 写入身份与旧状态测试 | `ActiveVaultWriteIdentityTest` (18)、`ActiveVaultWriteProjectionIsolationTest` (3) | **21/21 passed** |
| **全量生产验证** | 业务模块集成接入 | KDX-06（密码读写）、KDX-07（启动开库）、KDX-08（OTP/笔记/卡包）、KDX-09（Autofill）、KDX-10（IME）、KDX-11（Passkey） | **已全量闭环集成并通过验收** |

---

## 2. 核心架构与安全决策专项审计

### 2.1 架构决策审计
1. **单一活动内容来源与零 Room 业务依赖（Single Active Content Source）**：
   - 活动内容仅在持有有效会话租约时通过 `ActiveVaultAccessAuthority` 从解密的活动 KDBX 内存解码；
   - Room 仅保留数据库登记行（`LocalKeePassDatabase`）以定位文件路径和 URI 权限，不存储、不缓存、不持久化任何条目内容；
   - 生产环境密码、OTP、笔记、卡包读写全面依托该读模型与索引，彻底消除了“先写 Room 分配 ID”或“Room 业务表兜底”的设计缺陷。**审查通过**。
2. **权威原生 UUID 与界面 Key 规范化（Native UUID Authority & Deterministic Keys）**：
   - 根条目唯一权威身份为 KDBX `Entry.uuid`（小写 36 字符规范化字符串）；
   - 界面 Key 格式为 `kdbx:<databaseId>:<nativeUuid>`，跨库校验防止跨库串流；
   - 子项映射采用父 Key 拼接 `#hex("<namespace>:<localKey>")`，子项缺失直接返回 `EntryNotFound`，绝不回退至父条目或旧 Room 行；
   - 严格拒绝数字 Room ID、`room:`/`local:` 别名、非法字符与大小写混乱的 Key。**审查通过**。
3. **写入身份发布门闩（Write Identity Publication Gate）**：
   - `ActiveVaultCreateDraft` 严禁调用方预设或传入 ID，彻底剥离“预分配 ID”旁路；
   - 身份必须来自写入端口 `ActiveVaultKdbxCreatePort` 真实提交并读回的原生 UUID；
   - 提交后进行严格租约复核：锁定、换库、进程重启、源修订冲突、重复 UUID 或旧状态阻断时，拒绝发布身份；
   - 失败绝不产生 Room-only 成功。**审查通过**。
4. **旧状态识别与阻断/预览边界（Legacy State Isolation & Blocking）**：
   - `ActiveVaultLegacyStateSnapshot` 明确区分各类旧状态：
     - 旧 Room 业务行与密文行标记为 `PREVIEW_ONLY`，新架构不读取、不覆盖、不删除；
     - 旧登记凭据标记为 `IGNORED`，新架构不使用 `encryptedPassword` 或内部密钥副本；
     - 未完成写入恢复与 pending credential transition 标记为 `BLOCKING`，在写端口前直接阻断写入（返回 `LegacyStateBlocked`），杜绝脏状态下并发写入破坏数据。**审查通过**。
5. **落盘与源码依赖双重隔离守卫（Projection Isolation & AST Guards）**：
   - 落盘探针实测：临时目录内预置的旧 Room 风格数据库与 SharedPreferences 文件在读写尝试前后哈希（SHA-256）严格一致，无新凭据明文泄露；
   - 源码 AST 守卫实测：`ActiveVaultContentReadModel.kt` 与 `ActiveVaultWriteIdentity.kt` 严禁导入 Room/DAO/`PasswordEntry`/`SecureItem`/偏好/DataStore/文件写入。**审查通过**。

---

## 3. 规格退出条件逐项核对

依据实施计划与跟踪表退出条件要求：
> “退出：新模式数据源没有旧本地/其他库混入，实例失效后无法从设备缓存恢复新内容；不触碰旧行、旧密钥或共享维护能力。”

| 规格编号 | 规格要求 | 实施与实现策略 | 验证证据与结论 |
| :--- | :--- | :--- | :--- |
| **T03** | **首页、分类、搜索、原生浏览隔离** | 索引绑定当前活动库，各视图仅消费当前活动 KDBX 内存解码内容，旧本地行及其他登记库不混入。 | **通过**。<br>• 单元测试：`kdx05a` 验证仅包含当前库条目，跨库条目拒绝构建并抛出 `CrossVaultRejected`，数字 ID 拒绝；<br>• 业务集成：KDX-06、KDX-08 模拟器实测列表与搜索无旧 Room 数据混入。 |
| **T05** | **只读来源保护与写拦截** | 只读活动库正常构建读模型与索引；写端口前检测只读状态并阻断提交。 | **通过**。<br>• 单元测试：`ActiveVaultWriteIdentityTest` 验证只读来源阻断；<br>• 业务集成：KDX-06-B、KDX-08-B、KDX-09、KDX-11 验证写端口前拒绝，源文件不变。 |
| **T14** | **落盘与存储探针检查** | 读写操作不生成明文可恢复的条目副本，旧持久化文件保持不变。 | **通过**。<br>• 单元测试：`ActiveVaultContentProjectionIsolationTest` 与 `ActiveVaultWriteProjectionIsolationTest` 验证前后磁盘文件与 SHA-256 完全一致，磁盘无明文泄露。 |
| **T15** | **KDBX 提交与原子身份发布** | 成功绑定已提交原生 UUID，无 Room-only 成功，重试不制造重复或歧义。 | **通过**。<br>• 单元测试：`ActiveVaultWriteIdentityTest` 验证提交前无 ID、提交后发布、锁定/重启/冲突时不发布；<br>• 业务集成：KDX-06-B 模拟器实测新增/编辑/删除后重新开库校验原生 UUID。 |
| **T20** | **旧状态隔离与不迁移保护** | 旧 Room 行、密文、未完成恢复与 pending transition 保持原状，不删除、不清空、不覆盖。 | **通过**。<br>• 单元测试：`legacy state blocks write and retains snapshot` 验证阻断与快照保持原状；<br>• 架构守卫：未修改 Room schema，未清空或删除旧表行。 |

---

## 4. 全量测试与集成验证

### 4.1 JVM 专属单元测试（4 类 30 用例，0 失败，0 错误）
- `ActiveVaultContentReadModelTest`：**7 passed**（全内容数据源、密码/笔记/OTP/分类解析、失效与跨库拒绝）；
- `ActiveVaultContentProjectionIsolationTest`：**2 passed**（落盘探针、源码 AST 零持久化依赖守卫）；
- `ActiveVaultWriteIdentityTest`：**18 passed**（写草稿无 ID、原子提交后发布、根/子项映射、旧状态识别与阻断）；
- `ActiveVaultWriteProjectionIsolationTest`：**3 passed**（写入落盘探针、失败探针、源码 AST 零持久化依赖守卫）。
- **KDX-05 专属小计：30/30 全部通过**（执行耗时约 10s）。

### 4.2 生产业务层集成验证
KDX-05 交付的读模型与写入身份契约已在后续全部业务切片中获得完全闭环验证：
- **KDX-06**（密码）：读桥接接入 `ActiveVaultContentReader`，写桥接接入 `ActiveVaultWriteIdentityService` 与生产写端口；
- **KDX-07**（启动）：基于统一会话凭据直接开库，通过原生身份索引直达首页；
- **KDX-08**（OTP/笔记/卡包）：全面接入 6 类独立业务内容与 2 类嵌入式子项（`embedded-note`、`embedded-wallet`）；
- **KDX-09**（Autofill）：基于 `ActiveVaultContentIndexBuilder` 生成仅元数据候选，复用写入身份；
- **KDX-10**（IME）：跨进程 `:ime` 租约快照基于 KDX-05 索引分发，按需读取原生身份；
- **KDX-11**（Passkey）：基于原生身份管理可迁移 Passkey，私钥存入加密字段，零 Room 统计写入。

### 4.3 编译状态
- `./gradlew compileDebugKotlin`：`BUILD SUCCESSFUL`，零错误。

---

## 5. 残余风险与前瞻审计项

1. **风险关卡 G1 判定**：
   - **结论：G1 仍不可判定通过**。
   - 依据：全系统关卡 G1 要求覆盖附件存储流（KDX-12）、Steam 内容与网络操作（KDX-13）、正式写入恢复与中断协议（KDX-16）及全量内存/落盘审计（KDX-17）。数据源与身份模块收口不能替代整体架构的安全裁决。
2. **旧数据受限导出/迁移通道说明**：
   - 依据实施计划，旧 Room 本地数据的受限通道保留给后续导出/迁移流程（KDX-15/17），在日常业务视图中保持隔离。

---

## 6. 收口裁决

综合上述审计事实：
- **KDX-05-A（全内容数据源与读模型）与 KDX-05-B（写入身份与旧状态隔离）均已完整达成设计契约与质量标准**；
- **T03、T05、T14、T15、T20 退出条件在专属单元测试、落盘探针与全量业务集成中获得充分证明**；
- **彻底杜绝 Room-only 成功与预分配 ID 旁路，根/子项映射清晰，旧状态严格阻断/隔离**；
- **未修改 Room schema、未触碰 FeatureFlags、未破坏 0=1 守卫、未删除旧数据**；
- **裁决结果**：**同意 KDX-05 父任务正式收口，状态更新为 `已完成`**。
