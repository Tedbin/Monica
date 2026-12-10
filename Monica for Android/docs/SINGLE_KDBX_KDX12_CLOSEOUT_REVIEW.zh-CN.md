# 单 KDBX：KDX-12 附件存储、预览及外部提供流父任务收口评审

- **任务 ID**：`KDX-12`（附件存储、元数据、租约流式读取、唯一写入器、临时预览落盘、FileProvider 只读授权与生命周期粉碎清理）
- **评审日期**：2026-10-24
- **评审结论**：**KDX-12 满足全部退出条件，正式收口为 `已完成`**；**风险关卡 G1 仍不可判定通过**。
- **分支与基线**：`no-bitwarden`，基线 commit `b66ff5f0`。

---

## 1. 评审背景与子任务交付核查

KDX-12 负责单 KDBX 架构下附件完整生命周期的重构与安全隔离，彻底淘汰旧 Room 附件持久化、设备加密键（CEK）以及无租约明文缓存。本父任务划分为两个前后衔接的纵向切片：
1. **`KDX-12-A`（活动库附件核心存储、元数据与读写契约）**：活动库二进制池索引投影、纯元数据列表/详情暴露、基于有效租约的流式按块读取与源修订探测、唯一写入器（复用既有 `executeWriteSession` 与 kotpass）提交后重读校验与最小 rebase、只读来源端口前强拦截且源文件哈希严格不变、无应用侧持久明文副本；
2. **`KDX-12-B`（临时预览存储、FileProvider 只读授权与生命周期粉碎清理）**：隔离专有目录 `cacheDir/vault_transient_previews/`、不透明随机文件名、租约/会话绑定落盘守卫（按块复查 + epoch 防清理竞态）、FileProvider 严格只读授权（`FLAG_GRANT_READ_URI_PERMISSION`，绝不回退 `file://` 或写入权限）、多维生命周期全量撤销（主动锁定/锁屏/切后台超时/换库/重启/源修订变化触发 `Context.revokeUriPermission` 与零字节覆盖覆盖粉碎）、外部消费物理边界明确定义、落盘探针验证零明文残留。

### 1.1 子切片交付物核查表

| 子切片 | 交付物类别 | 具体文件 / 产物路径 | 状态 / 提交验证 |
| :--- | :--- | :--- | :--- |
| **KDX-12-A** | 核心数据结构与契约 | [`ActiveVaultAttachments.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachments.kt)（元数据、MIME 推导、租约流式读取、提交后磁盘校验、唯一写服务） | 已交付 (`27cc6af0`) |
| | 生产 KDBX 写桥接 | [`ActiveVaultAttachmentBridge.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachmentBridge.kt)（生产端口适配、提交后重读、主进程请求范围租约） | 已交付 (`27cc6af0`) |
| | 授权层与运行时扩展 | [`ActiveVaultAccessAuthority.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccessAuthority.kt)、[`ActiveVaultRuntime.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt) | 已交付 (`27cc6af0`) |
| | 实现记录文档 | [`docs/SINGLE_KDBX_KDX12A_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX12A_IMPLEMENTATION.zh-CN.md) | 已交付 (`27cc6af0`) |
| | 专属测试与探针 | `Kdx12AttachmentReadTest` (7)、`Kdx12AttachmentWriteTest` (10)、`Kdx12AttachmentIsolationTest` (3) | **20/20 passed** |
| **KDX-12-B** | 临时预览专有存储 | [`TransientPreviewStore.kt`](../app/src/main/java/takagi/ru/monica/attachments/storage/TransientPreviewStore.kt)（专有隔离目录、UUID 随机名、按块租约守卫、epoch 竞态防护、零字节覆盖粉碎） | 已交付 (`b66ff5f0`) |
| | FileProvider 只读网关 | [`TransientPreviewUriGateway.kt`](../app/src/main/java/takagi/ru/monica/attachments/util/TransientPreviewUriGateway.kt)（仅 READ 授权、URI 登记、全量撤销、旧目录历史 URI 撤销） | 已交付 (`b66ff5f0`) |
| | 预览服务与桥接 | [`ActiveVaultAttachmentPreview.kt`](../app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAttachmentPreview.kt)（活动库预览生命周期、显式丢弃、后台超时调度、外部消费边界文案） | 已交付 (`b66ff5f0`) |
| | 架构收敛与旧门面守卫 | [`AttachmentPreviewCache.kt`](../app/src/main/java/takagi/ru/monica/attachments/storage/AttachmentPreviewCache.kt)（活动库授权门闩、接入专有目录、无授权直接拒绝落盘） | 已交付 (`b66ff5f0`) |
| | 路径白名单收紧 | [`file_paths.xml`](../app/src/main/res/xml/file_paths.xml)（收紧为 `vault_transient_previews/`，移除旧 `attachment_preview/`） | 已交付 (`b66ff5f0`) |
| | 生命周期深度接线 | `ActiveVaultAccessAuthority.kt`（撤销监听）、`ActiveVaultLifecycleCoordinator.kt`（后台截止时间监听）、`ActiveVaultRuntime.kt`（启动清理与撤销装配） | 已交付 (`b66ff5f0`) |
| | 实现记录文档 | [`docs/SINGLE_KDBX_KDX12B_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX12B_IMPLEMENTATION.zh-CN.md) | 已交付 (`b66ff5f0`) |
| | 专属测试与探针 | `TransientPreviewStoreTest` (7)、`TransientPreviewLifecycleTest` (10)、`TransientPreviewUriGatewayTest` (5)、`TransientPreviewStorageProbeTest` (6)、`TransientPreviewSourceGuardTest` (5) | **33/33 passed** |

---

## 2. 核心架构与安全决策专项审计

### 2.1 关键架构决策审计表

1. **附件写入唯一接入生产写会话与 kotpass，只读来源在端口前严格拒绝**：
   - 附件上传、替换、删除统一接入 `ActiveVaultAttachmentWriteService` 与 `KeePassKdbxActiveVaultAttachmentPort`，复用既有 `executeWriteSession` 和 kotpass，禁止旁路写入；
   - 提交后立刻重读磁盘源文件，严格校验修订号和 entry/binary 拓扑一致性后才判定成功并执行 rebase；
   - 针对只读活动库（`readOnly = true`，如外部 SAF 来源），在写端口调用前严格返回 `ReadOnly`，测试证实底层写端口调用次数恒为 0，源文件 SHA-256 哈希绝对不变。**审查通过**。
2. **附件流式读取逐块复查租约存活与源修订，锁定/切库即时关闭**：
   - 元数据索引从当前活动 KDBX 内存解码对象投影，仅暴露非敏感元数据（`v1:<hash>:<name>` 稳定引用、文件名、MIME、明文字节数），不暴露字节；
   - 内容读取强制持有 `ActiveVaultPurpose.ATTACHMENT` 或 `HOME` 租约，流式读取在**每个读取块**重新检查锁世代、会话存活与过期时间，且每 64 KiB 探测一次源修订；
   - 一旦触发主动锁定、换库或租约失效，所有已打开流被主动关闭，后续读取抛出 `ActiveVaultAttachmentRevokedException`。**审查通过**。
3. **临时预览仅落盘到专有目录，文件名随机且无用户语义**：
   - 预览明文收敛落盘到专属沙盒目录 `cacheDir/vault_transient_previews/`；
   - 文件名采用标准 `UUID.randomUUID().<ext>` 格式，原始文件名与条目信息完全不进入文件名与路径；
   - 采用 `<uuid>.<ext>.part` 先写后原子 `ATOMIC_MOVE` 发布机制，确保磁盘上不存在半成品损坏文件。**审查通过**。
4. **FileProvider 严格只授予 READ 权限，绝不回退 `file://` 或写权限**：
   - `TransientPreviewUriGateway` 严格使用 `Intent.FLAG_GRANT_READ_URI_PERMISSION`；
   - `createReadOnlyViewIntent` 解析目标应用组件后显式 `grantUriPermission`，无有效查看器时返回 null，绝不生成或回退 `file://` URI，严防外部写入或越权访问；
   - `file_paths.xml` 白名单仅保留 `vault_transient_previews/`，旧目录配置彻底移除。**审查通过**。
5. **全维生命周期 URI 撤销与多轮覆盖粉碎（Shredding）**：
   - 接入统一生命周期：主动锁定、锁屏（`ACTION_SCREEN_OFF`）、后台超时、换库、主任务滑除、进程重启、提交后源修订变化，均触发 `revokeAll()`；
   - 撤销机制：首先同步失效 epoch 防止并发发布，调用 `Context.revokeUriPermission` 撤销所有已登记分发 URI 及目录现有文件 URI；
   - 粉碎机制：单线程后台执行器逐个文件执行**零字节覆盖写入 + `fd.sync()` + unlink/delete**，启动时自动执行 `purgeStaleOnStartup()` 与旧目录 `purgeDirectory()` 清理。**审查通过**。
6. **准确界定外部消费（第三方 App 复制）不可撤回的物理边界**：
   - 在架构与代码中准确界定沙盒边界：Monica 只能严格保证自己沙盒内的临时预览文件在锁定/撤销时被粉碎，并撤销 FileProvider 的 URI 授权；
   - 外部第三方应用一旦已经将字节读入其自身进程内存、保存至其私有存储或同步至其云端，客观上属于 Monica 沙盒外的操作系统物理边界，无法由 Monica 强制撤回；
   - 明确定义并导出了用户告知常量 `EXTERNAL_PREVIEW_BOUNDARY_NOTICE`，杜绝给用户虚假的安全承诺，同时不以“外部不可撤回”为由在 Monica 沙盒内残留明文副本。**审查通过**。
7. **残余风险与旧门面隔离**：
   - 预览 UI 尚未接入新桥接 `ActiveVaultAttachmentPreviewBridge`（留待后续 UI 切片接入）；
   - 旧门面 `AttachmentPreviewCache` 已通过 `TransientPreviewAuthorizationGate` 实施活动库授权门闩，无活动会话时直接拒绝落盘，且共享同一隔离目录与锁定粉碎机制。**审查通过**。

---

## 3. 规格 T05、T13、T14、T15 退出条件逐项核对

依据单 KDBX 跟踪表与规格文档中针对附件切片的要求：

| 规格编号 | 规格要求 | 实施与实现策略 | 验证证据与结论 |
| :--- | :--- | :--- | :--- |
| **T05** | **只读文件全部入口保护** | 只读来源（`readOnly = true`）附件上传、替换、删除在写端口前明确拒绝；只读流式读取与预览可用；不复制成可写库。 | **通过（附件切片）**。<br>• 架构守卫：`verifyWritableAttachmentLease` 在调用写入端口前拦截并返回 `ReadOnly`。<br>• JVM 证据：`Kdx12AttachmentWriteTest` 验证只读来源的三种写操作均被拒绝，写端口调用为 0，源文件 SHA-256 不变。 |
| **T13** | **仅打开库、附件预览不生成独立可恢复明文或设备密钥副本** | 附件元数据无明文字节；仅打开库不落盘附件；预览仅在活动库会话与有效租约存活时生成；文件名无语义；锁定后粉碎清理；无本地 CEK 或 Room 附件行。 | **通过（附件切片）**。<br>• 架构守卫：`ActiveVaultAttachments.kt` 零 Android/Room/文件落盘依赖；`TransientPreviewStore` 按块检查租约。<br>• 落盘探针证据：`Kdx12AttachmentIsolationTest` 与 `TransientPreviewStorageProbeTest` 证实打开与读取不增加文件，预览后仅专有目录有文件，锁定后 `cacheDir` 与 `filesDir` 零残留，明文标记扫描阴性。 |
| **T14** | **存储与诊断检查（临时附件与沙盒清理）** | 检查临时附件专有目录、`cacheDir` 与 `filesDir`；主动锁定、锁屏、后台超时、换库与重启后明文标记搜索阴性；历史旧目录清理。 | **通过（附件切片）**。<br>• 架构守卫：`revokeAll()` 覆盖所有锁定与失效路径；启动自动清空遗留文件；历史 `attachment_preview` 目录被清空粉碎并撤销历史 URI。<br>• 探针证据：6 个存储探针用例验证锁定/超时/重启后目录为空，明文标记彻底消失；旧门面随锁世代撤销。 |
| **T15** | **KDBX 创建/更新/失败/桥接缺失** | 附件上传/替换/删除成功必须来自 KDBX 持久化并重新解码校验一致；无 Room-only 成功；失败不发布新身份。 | **通过（附件切片）**。<br>• 架构守卫：`ActiveVaultAttachmentWriteService` 提交后重读磁盘并校验条目与二进制池拓扑；rebase 成功才发布。<br>• JVM 证据：`Kdx12AttachmentWriteTest` 验证无写入提交、陈旧修订、端口拒绝均不返回成功。 |

> [!NOTE]
> 说明：T13、T14 的全系统级最终验收（涵盖 Steam、Passkey、Room/WAL/SHM、全局偏好与设备密钥恢复探针）属于跨模块全局审计，将由 KDX-17 最终统筹完成；在 KDX-12 附件领域范围内，T13 与 T14 的退出条件已完备达成。

---

## 4. 全量测试与回归验证

本次收口复核运行了全部 KDX-12（A 与 B 切片）专属测试类，以及 keepass 全量套件，确认 100% 绿色通过：

### 4.1 JVM 专属单元测试（8 个测试类 53 用例，0 失败，0 错误）

- **KDX-12-A 核心存储与读写契约套件（3 类 20 用例全部通过）**：
  - `takagi.ru.monica.keepass.kdx12.Kdx12AttachmentReadTest`：**7 passed**（元数据映射、详情/列表、流式逐块读取、只读读取、锁定断流、源修订探测、换库撤销、租约过期）；
  - `takagi.ru.monica.keepass.kdx12.Kdx12AttachmentWriteTest`：**10 passed**（上传/替换/删除提交读回校验、只读三操作端口前拒绝且源哈希不变、锁/换库/修订冲突前置拒绝、无写入提交/陈旧修订/端口拒绝防误发布）；
  - `takagi.ru.monica.keepass.kdx12.Kdx12AttachmentIsolationTest`：**3 passed**（上传/读取前后文件集合严格一致、缓存目录文件数为 0、明文探针标记阴性、元数据类无内容字段、核心契约零 Room/缓存依赖）。
- **KDX-12-B 临时预览与生命周期套件（5 类 33 用例全部通过）**：
  - `takagi.ru.monica.keepass.kdx12b.TransientPreviewStoreTest`：**7 passed**（隔离目录/随机文件名、按块中断粉碎、tracked/untracked 清理、租约过期扫描、启动清理、清理与写入 epoch 竞态防护、旧目录粉碎）；
  - `takagi.ru.monica.keepass.kdx12b.TransientPreviewLifecycleTest`：**10 passed**（主动锁定清理、锁屏广播联动、后台截止时间超时、换库撤销、提交后 rebase 撤销、显式 discard、租约过期拒绝、锁定后授权拒绝、只读 Intent 标志）；
  - `takagi.ru.monica.keepass.kdx12b.TransientPreviewUriGatewayTest`：**5 passed**（只读 Intent 构造、`Context.revokeUriPermission` 触发记录、旧目录 URI 形状撤销、无查看器不授权、真实 FileProvider 路径与目录外拒绝）；
  - `takagi.ru.monica.keepass.kdx12b.TransientPreviewStorageProbeTest`：**6 passed**（解锁期唯一落盘位置验证、锁定后 `cacheDir`/`filesDir` 零残留、后台超时与重启清理、外部消费副本边界模拟、旧门面无授权拒绝、旧门面随锁世代撤销）；
  - `takagi.ru.monica.keepass.kdx12b.TransientPreviewSourceGuardTest`：**5 passed**（FileProvider 白名单收敛、零写权限/零 `file://` 回退、零旧 CEK/Room/文件写入依赖、authority 撤销触发点完整性、runtime 启动清理与后台撤销接线）。
- **KDX-12 专属套件小计：53/53 全部通过**（执行耗时约 17s）。

### 4.2 KeePass 模块全量回归验证（116 个套件 726 用例，0 失败，0 错误）
- 运行命令：`./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.*'`
- 结果：**116 suites, 726 tests, failures=0, errors=0, skipped=0**（执行耗时 30s）。

### 4.3 编译与静态检查
- `./gradlew :app:compileDebugKotlin`：`BUILD SUCCESSFUL`（耗时 8s，仅既有 Compose 图标/分割线弃用警告，零错误）。

---

## 5. 残余风险与前瞻审计项（明确记录）

1. **风险关卡 G1 判定**：
   - **结论：风险关卡 G1 仍不可判定通过**。
   - 依据：G1 作为整个单 KDBX 架构的核心技术关卡，要求全量业务领域（包含 Steam 凭据与网络操作 KDX-13、正式写入恢复协议 KDX-16、全系统落盘/日志集成审计 KDX-17 等）全面闭环。附件切片的圆满收口属于阶段性里程碑，不能越权替代全局关卡裁决。
2. **预览 UI 接入尚未连线新桥接**：
   - 目前 `ActiveVaultAttachmentPreviewBridge` 已就绪且通过完整单元测试，但现有附件详情页面（`AttachmentFacade.openForPreview`）尚未切换到该新桥接；
   - 旧门面 `AttachmentPreviewCache` 虽然已通过活动库授权门闩与专有目录收紧，且在锁库时执行粉碎，但在切换 UI 之前，旧门面内部仍存在 `Uri.fromFile` 的既有历史回退（仅在 FileProvider 异常时触发）。后续表现层切片接入新桥接后应彻底移除该旧路径。
3. **外部消费者的物理沙盒边界**：
   - 系统级 `ACTION_VIEW` 启动外部第三方查看器（如 PDF 阅读器、图片查看器）后，第三方应用在进程生命周期内可能将文件数据驻留内存、保存或缓存。Monica 无法也不应承诺“能撤销第三方沙盒内已读取的内容”。Monica 的安全保障严格限定在：自身的明文副本在锁定/超时时物理粉碎，FileProvider 的读授权被立刻撤销。
4. **闪存物理擦除的硬件局限**：
   - `TransientPreviewStore` 采用覆盖零字节 + `fsync` + `unlink` 的尽力而为（best-effort）软件粉碎方案；由于现代移动设备闪存（UFS/eMMC）磨损均衡（Wear Leveling）机制，软件层无法对物理闪存颗粒提供绝对消除承诺。此项符合行业通行安全工程现实。
5. **异常强杀（SIGKILL / 异常断电）后的清理依赖**：
   - 若进程被底层内核直接强杀（如极度激进的系统 OOM 终止），内存回调无法执行；Monica 通过进程启动时的 `purgeStaleOnStartup()`、旧目录清理以及历史 URI 撤销机制实现确定性自愈闭环。

---

## 6. 收口裁决

综合上述审查事实与证据：
- **KDX-12-A 与 KDX-12-B 交付物完备，代码设计优雅，架构不变量与安全守卫严密**；
- **核心架构决策经受了完备的 JVM 单元测试与落盘探针校验，53 个专属用例全量通过，KeePass 全套件 726 用例全绿回归**；
- **彻底消除了旧 Room 附件持久化、CEK 依赖与无租约明文预览；FileProvider 最小读权限与多维生命周期粉碎清理机制闭环运行**；
- **准确界定了外部消费物理边界，明确记录了预览 UI 尚未连线等残余风险**；
- **未修改 Room schema、未触碰共享 DAO、未改动 FeatureFlags、未破坏 0=1 守卫**；
- **裁决结果**：**同意 KDX-12 父任务正式收口，状态更新为 `已完成`**；**下一建议任务为 KDX-13（Steam 内容与网络操作适配）**。
