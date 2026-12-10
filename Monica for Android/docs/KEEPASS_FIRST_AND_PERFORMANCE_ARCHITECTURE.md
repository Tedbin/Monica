# Monica Android - KeePass-First 架构演进与 KDBX 性能优化权威指南

本文档是指导 `no-bitwarden` 分支在剥离 Bitwarden 后，**将 KeePass (KDBX) 确立为系统第一公民（KeePass-First）**、**消除 MDBX 强依赖**，并**融合 KeePassDX 优秀实践全面优化 KDBX 读写性能**的最高实施规范与行动指南。

> 存储目标更新：采用 [ADR 0004](adr/0004-keepass-only-business-storage.md) 与 [KeePass-Only 实施计划](KEEPASS_ONLY_IMPLEMENTATION_PLAN.zh-CN.md)。本文其余内容作为历史设计参考；涉及 Monica 默认目标、折叠入口、离线草稿或保存成功时点的旧方案，以新计划为准。文档描述不代表代码已实现，性能建议也不构成此次改造范围。

---

## 一、 战略定位与设计哲学

### 1. 从“以 MDBX 为主体”转变为“以 KDBX 为主体”
- **历史局限**：前期架构引入了 MDBX 内部存储引擎，并在去重、CLI 令牌、部分高级视图中强制偏向 MDBX，将 KeePass 降级为外部辅助数据源。但 MDBX 属于私有格式，无法与桌面端（KeePassXC）或移动端生态（KeePassDX）互通。
- **新架构原则（KeePass-First）**：
  1. **KDBX 为一等公民**：日常查看、搜索、自动填充、新建密码、去重合并全部以 KeePass 为核心载体与默认目标。
  2. **Room 保留辅助用途**：保存 KeePass 登记、查询投影、恢复协调和应用元数据；无可写 KDBX 时进入数据库选择/创建/解锁流程。旧 Monica 本地内容仅保留为迁移或导出来源。
  3. **MDBX 降级为可选扩展**：移除所有对 MDBX 的强制绑定与独占入口，使纯 KeePass 用户感受不到 MDBX 的打扰。

---

## 二、 核心场景改造设计与技术规范

### 1. 去重合并引擎（Dedup Engine）全面支持 KDBX 写入

#### 痛点与瓶颈
- 当前 [`DedupModels.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/data/dedup/DedupModels.kt#L24) 中 `DedupMergeTarget` 仅定义了 `MonicaLocal` 和 `MdbxDatabase`。文案写死为“Monica 本地和 MDBX 支持写入；KeePass 与 Bitwarden 只作为来源”。
- 想要整理重复密码的用户，被迫新建 MDBX 数据库才能接收去重结果。

#### 改造规范
1. **扩展模型定义**：
   在 `DedupModels.kt` 的 `DedupMergeTarget` 中新增：
   ```kotlin
   sealed class DedupMergeTarget {
       data object MonicaLocal : DedupMergeTarget()
       data class MdbxDatabase(val databaseId: Long, val label: String) : DedupMergeTarget()
       data class KeePassDatabase(val databaseId: Long, val label: String) : DedupMergeTarget()
   }
   ```
2. **开放目标选择**：
   在 `DedupMergeService.getTargetOptions()` 中查询 `localKeePassDatabaseDao.getAllDatabasesSync()`，将非只读的 KeePass 数据库加入候选目标列表，优先置于前列。
3. **构建目标实体**：
   - `buildTargetEntry()`：当目标为 `KeePassDatabase` 时，设置 `keepassDatabaseId = target.databaseId`，重置其他无关后端字段。
   - `buildTargetItem()`：同理设置 `keepassDatabaseId = target.databaseId`。
   - `DedupPasskeyPlanner.kt`：确保 Passkey 合并计划支持 `DedupMergeTarget.KeePassDatabase`。
4. **底层写入与批量同步**：
   在 `DedupMergeExecutor.kt` 的 `RepositoryDedupMergeWriter` 中：
   - 写入带有 `keepassDatabaseId` 的密码与安全项目时，通过 `KeePassCompatibilityBridge` 调用 `upsertLegacyPasswordEntries` 与 `upsertLegacySecureItems`，确保合并结果安全持久化进 `.kdbx` 文件。
5. **UI 文案与按钮更新**：
   - 更新 `dedup_merge_strings.xml` 文案，表明支持合并到 KeePass 数据库；
   - 目标选择器中提供“选择 KeePass 目标数据库”及快速切换支持。

---

### 2. 密码页面与新建密码交互优化（消除“固定显示 Monica 本地库”）

#### 痛点与瓶颈
- 顶栏与分类抽屉固定把“Monica 本地数据库”置于顶部第一位（即使条目为 0）；
- 默认过滤器为 `CategoryFilter.All`，此时点击新建按钮，`defaultsFromPasswordFilter` 返回空目标，导致条目被误存进本地 Room 库而非 KeePass 库。

#### 改造规范
1. **新建条目默认绑定感知（KeePass-First Binding）**：
   - 在 [`MainScreenHelpers.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/MainScreenHelpers.kt#L108) 的 `defaultsFromPasswordFilter` 中：
     - 若当前过滤器不是特定分组，但系统中存在默认或唯一的活动 KeePass 数据库（且 Monica 本地无数据），默认新建目标直接绑定该 KeePass 数据库（`keepassDatabaseId = defaultKeePassId`），彻底杜绝误存。
2. **分类与筛选栏智能置顶**：
   - 在 [`PasswordDatabaseFiltersSection.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/password/PasswordDatabaseFiltersSection.kt) 中：
     - 若存在已配置的 KeePass 数据库，将其芯片（Chip）排在核心显著位置；
     - 若本地 Monica 库条目为 0，弱化或折叠“Monica 本地”入口，让页面视觉与交互焦点完全落在 KeePass 库上。

---

## 三、 KDBX 性能优化深度设计（融合 KeePassDX 最佳实践）

参考主流开源实现 [KeePassDX (Kunzisoft/KeePassDX)](https://github.com/Kunzisoft/KeePassDX) 的成熟代码实践，针对 Monica 当前的性能短板进行针对性升级：

### 1. KeePassDX 核心工程实践借鉴
1. **Native 加密引擎（C/JNI + SIMD）**：
   - KeePassDX 将核心加解密与 KDF（AES-KDF、Argon2d/Argon2id）全部放在 C/JNI 原生层，利用 CPU 硬件指令（ARMv8 Cryptography Extensions 与 NEON SIMD）执行，避免 JVM 堆内存分配与垃圾回收卡顿。
2. **轻量化最近库元信息（Metadata-Only Display）**：
   - 管理多个数据库时，只读取文件大小、最后修改时间、Room 缓存摘要；**绝对禁止在列表渲染时批量打开并解密多个 KDBX 文件**。
3. **单活动数据库会话（Contextual Database）**：
   - 内存中持有一份已解密的原生 KDBX 树，UI 交互围绕该内存树展开，避免反复跨层转换。
4. **安全原子刷盘与写防抖（Atomic Save with .tmp/.bak & Write Debouncing）**：
   - 快速连续修改只更新内存态，通过协程防抖聚合为单次文件序列化与加密，写入临时文件再原子重命名，既保护闪存又保证数据不损坏。
5. **KDF 参数安全钳位与基准测试（Parameter Clamp & Benchmark）**：
   - 限制过高的内存与并行度参数，防止移动端在解析极端 KDF 配置时触发 ANR 或被系统 OOM Killer 杀掉。

---

### 2. Monica 的四维性能落地改进方案

#### 方案 1：写入防抖与事务批处理（Write Debouncing & Batch Flush）
- **实现机制**：
  在 `KeePassKdbxService` 引入写缓冲池机制。
  - 单条编辑、星标切换、批量移动等操作发生时：
    1. 内存会话（`loadedDatabaseCache`）和本地 Room 投影**瞬间就绪**（UI 毫秒级反馈）；
    2. 真正的底层全库 `keePassDatabase.encode()` 通过协程防抖（例如 400ms）聚合执行。
- **效果**：批量操作（如去重合并 50 条记录）原本需要全量重加密 50 次，优化后仅需重加密 1 次，**写入性能直接飙升 10~20 倍**。

#### 方案 2：利用 Native 引擎（`argon2kt` / `monica-rust-crypto`）加速 KDF 解锁
- **实现机制**：
  - Monica 原先的 `argon2kt` 库仅为 Bitwarden 服务；
  - 改造 `KeePassKdbxService` 解码 KDBX 4.0 头部的 `KdfParameters.Argon2` 流程，拦截并调用 Native C/C++ 动态库预先派生主密钥，替代原本在 JVM 解释执行的 Kotlin 代码。
- **效果**：高安全参数（64MB~256MB 内存）数据库的冷启动解锁时间缩短 60%~80%，并消除 JVM 内存暴涨。

#### 方案 3：大附件与二进制池惰性复用（Lazy Binary Pool Preservation）
- **实现机制**：
  在普通密码/字段修改时，`KeePassChangeSetApplier` 直接复用现有的 `binaryData.hash` 引用，严禁对附件 byte 数组重新解包计算。
- **效果**：带大图片附件的数据库保存时，内存占用减少 70%，消除序列化卡顿。

#### 方案 4：智能增量投影 Diff（Smart Incremental Room Projection）
- **实现机制**：
  在外部文件重载或网盘同步刷新时，比对条目的 `lastModificationTime`，仅对有实质修改的条目更新 Room，不变条目跳过。
- **效果**：拥有 1000+ 条目的大型数据库同步刷新时，主线程完全无卡死与掉帧。

---

## 四、 实施路线图与文件变更计划

| 阶段 | 任务目标 | 核心涉及文件 |
| :--- | :--- | :--- |
| **Phase 1** | **去重合并引擎支持 KDBX 目标** | - [`DedupModels.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/data/dedup/DedupModels.kt)<br>- [`DedupMergeService.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/data/dedup/DedupMergeService.kt)<br>- [`DedupMergeExecutor.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/data/dedup/DedupMergeExecutor.kt)<br>- [`DedupPasskeyPlanner.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/data/dedup/DedupPasskeyPlanner.kt)<br>- [`DedupEngineScreen.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/screens/DedupEngineScreen.kt)<br>- `dedup_merge_strings.xml` |
| **Phase 2** | **密码页与新建交互 KeePass 优先** | - [`MainScreenHelpers.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/MainScreenHelpers.kt)<br>- [`PasswordDatabaseFiltersSection.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/ui/password/PasswordDatabaseFiltersSection.kt) |
| **Phase 3** | **KDBX 批处理写防抖与性能提速** | - [`KeePassKdbxService.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/utils/KeePassKdbxService.kt)<br>- [`KeePassChangeSetApplier.kt`](file:///home/zyj/ClaudeProject/Monica/Monica%20for%20Android/app/src/main/java/takagi/ru/monica/keepass/KeePassChangeSetApplier.kt) |
| **Phase 4** | **全工程编译与质量回归验收** | - `./gradlew compileDebugKotlin` 验证 |

---

## 五、 合规守则

严格执行 `AGENTS.md` 规则：
1. 绝对不删除 `PasswordEntry` / `SecureItem` 中已有的 Room 列与表结构；
2. 绝对不激活 Bitwarden 同步代码，`FeatureFlags.ENABLE_BITWARDEN` 恒为 `false`；
3. 任何改动后必须以 `./gradlew compileDebugKotlin` 编译无报错为准绳。
