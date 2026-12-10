# 单 KDBX：KDX-02 开库、数据源与跨进程授权最小原型父任务收口评审

- **任务 ID**：`KDX-02`（显式开库、全内容查询与跨进程授权最小原型：复合凭据开库、解锁期受限查询、独立进程受限读取与撤销契约验证）
- **评审日期**：2026-10-24
- **评审结论**：**KDX-02 满足全部退出条件，正式收口为 `已完成`**；**风险关卡 G1 仍不可判定通过**。
- **分支与基线**：`no-bitwarden`，基线 commit `1b9bc1ba`。

---

## 1. 评审背景与子任务交付核查

KDX-02 是单活动 KDBX 直接解锁架构的探索与概念验证原型任务，旨在向生产架构提供关键设计验证与安全基线证据：
1. 证明无需预设应用主密码，依托显式复合凭据（密码、密钥文件、组合凭据）直接开库的可行性；
2. 证明不读取旧 `encryptedPassword`、内部密钥文件副本或调用既有 `DeveloperVerificationPolicy` 默认放行；
3. 证明基于请求范围租约与锁世代的短期凭据模型，在独立进程、锁定、超时、面板结束及进程重启时能够安全失败关闭；
4. 证明数据源不是共享明文持久库，通过落盘探针验证零明文泄露。

本任务划分为两个协同探索切片：
1. **`KDX-02-A`（显式复合凭据开库、解锁期查询与锁定最小原型）**：
   - 验证密码库、仅密钥文件库、密码+密钥文件库的显式复合凭据解码与错误区分；
   - 注入 `Kdx02LegacyFallbackProbe` 证明旧凭据与默认放行调用计数恒等于 0；
   - 验证单会话单活动库隔离、跨库拒绝（`CrossVaultRejected`）与锁定/超时/修订变化失效；
   - 验证只读来源写拦截（返回 `ReadOnly`，源文件哈希严格不变）；
   - 17 个原型单元测试全部通过。
2. **`KDX-02-B`（独立进程受限读取与撤销最小原型）**：
   - 实现纯 Kotlin 状态机代理 `Kdx02bRequestBrokerPrototype`，验证调用方 UID/PID/进程名、调用令牌、请求范围与双重二次校验；
   - 实现测试专用独立进程 provider（`takagi.ru.monica.test:kdx02b_vault`），在真实 Binder 边界校验身份与生命周期；
   - 在 `emulator-5554`（Android 15 / API 35）上通过真实独立进程执行 11 个仪器用例（`OK (11 tests)`），覆盖活动库读取、跨库隔离、锁定失效、迟到结果丢弃、完成/取消、超时、面板结束、目标切换、源修订变化与 provider 进程死亡重建；
   - 11 个 JVM 单元测试与 11 个模拟器独立进程仪器测试全部通过。

### 1.1 子切片交付物核查表

| 子切片 | 交付物类别 | 具体文件 / 产物路径 | 状态 / 提交 SHA |
| :--- | :--- | :--- | :--- |
| **KDX-02-A** | 显式开库与查询原型 | [`Kdx02VaultAccessPrototype.kt`](../app/src/test/java/takagi/ru/monica/keepass/kdx02/Kdx02VaultAccessPrototype.kt) | 已交付 (`d90ac63e`) |
| | 测试夹具与生成器 | `app/src/test/resources/kdx02/`（7 类虚构 KDBX/密钥文件）、`Kdx02FixtureGeneratorTest.kt` | 已交付 (`d90ac63e`) |
| | 原型实现记录 | [`docs/SINGLE_KDBX_KDX02A_PROTOTYPE.zh-CN.md`](SINGLE_KDBX_KDX02A_PROTOTYPE.zh-CN.md) | 已交付 (`d90ac63e`) |
| | 目标单元测试 | `Kdx02VaultAccessPrototypeTest`（17 用例全部通过） | **17/17 passed** |
| **KDX-02-B** | 状态机请求代理原型 | [`Kdx02bRequestBrokerPrototype.kt`](../app/src/test/java/takagi/ru/monica/keepass/kdx02b/Kdx02bRequestBrokerPrototype.kt) | 已交付 (`de4c243a`) |
| | 独立进程测试 Provider | `Kdx02bTestVaultProvider.java`（运行于 `:kdx02b_vault` 进程） | 已交付 (`de4c243a`) |
| | 原型实现记录 | [`docs/SINGLE_KDBX_KDX02B_PROTOTYPE.zh-CN.md`](SINGLE_KDBX_KDX02B_PROTOTYPE.zh-CN.md) | 已交付 (`de4c243a`) |
| | JVM 原型测试 | `Kdx02bRequestBrokerPrototypeTest`（11 用例全部通过） | **11/11 passed** |
| | 模拟器独立进程仪器测试 | `Kdx02bIpcInstrumentedTest`（`emulator-5554` 11 用例全通） | **`OK (11 tests)`** |

---

## 2. 核心架构探索与方案淘汰裁决审计

依据跟踪表与实施计划的退出条件要求：
> “退出：保存原型说明、选择/淘汰的方案、目标测试和落盘探针结果。内存 Room、加密投影或代理形式均不得仅因实现方便直接定案。”

### 2.1 方案选择与淘汰裁决
1. **淘汰方案 1：内存 Room 方案（In-memory Room）**：
   - **淘汰理由**：内存 Room 仍需将解密后的完整凭据转换为实体表结构，无法提供请求范围级别的短期租约细粒度生命周期控制；且 Room 的连接池、缓存策略与查询触发器增加了跨进程状态不一致与泄露风险。
   - **裁定结果**：**正式淘汰**。生产改用“活动 KDBX 内存解码 + 显式租约读取”。
2. **淘汰方案 2：加密本地投影方案（Encrypted Local Projections）**：
   - **淘汰理由**：将 KDBX 数据持久化到任何受保护本地投影数据库（如 SQLCipher、双写本地表），均违背了单 KDBX 直接解锁的核心目标，且引入复杂的版本迁移、多写冲突与密钥同步难题。
   - **裁定结果**：**正式淘汰**。生产严禁双写或本地业务行持久化。
3. **淘汰方案 3：ContentProvider 形式作为生产 IPC（Provider IPC）**：
   - **淘汰理由**：KDX-02-B 原型证明虽然测试专用 provider 可行，但 Android 测试架构与 `exported` 边界导致其无法在生产中以最佳安全边界运行；且 ContentProvider 的 `call` 接口缺乏强类型约束与双向生命周期监听。
   - **裁定结果**：**正式淘汰**。KDX-04-C 正式评审拒绝将测试 provider 晋升为生产 IPC，最终选定主进程唯一运行时 + 同 UID 非导出 AIDL 服务方案。
4. **最终选定并晋升方案**：
   - **选定方案**：**`ActiveVaultAccessAuthority` 统一授权 + 请求范围短期租约（Scoped Lease）+ 严格双重校验 + 原生 UUID 权威身份**。
   - **晋升事实**：该选定方案已在 KDX-04 中完成正式实现（`ActiveVaultAccessAuthority`、`ActiveVaultRuntime`），在 KDX-05 中完成读模型与写入身份落地，并在 KDX-06 至 KDX-11 中全量上线验证。

### 2.2 落盘探针与零明文验证
- **JVM 临时目录落盘探针**：开库、列表、搜索、详情前后，磁盘文件集合不变，明文敏感标记未落盘，单独写入的诱饵文件可正常检出（证明扫描有效）；
- **Provider `cacheDir` / `filesDir` 测试探针**：测试专用独立进程的缓存与文件目录中未检出活动库条目明文，源 KDBX 哈希保持严格一致。

---

## 3. 规格在原型阶段的验证与生产达成对照

| 规格编号 | 规格要求 | KDX-02 原型验证状态 | 生产模块最终闭环状态 |
| :--- | :--- | :--- | :--- |
| **T01** | **复合凭据直接开库，不依赖应用主密码** | **原型通过**（密码、密钥文件、组合凭据成功开库） | **生产闭环**（KDX-07-B 启动状态机、KDX-04-A 显式凭据授权） |
| **T02** | **错误凭据、取消、损坏可区分，无旧内容** | **原型通过**（统一失败分类 `InvalidCredential`、`CorruptedSource` 等） | **生产闭环**（KDX-07-A/B 错误分类界面与即刻清空） |
| **T03** | **各视图仅消费当前活动库** | **原型通过**（跨库访问返回 `CrossVaultRejected`） | **生产闭环**（KDX-05-A 索引绑定会话/库/修订，KDX-06~11 业务隔离） |
| **T05** | **只读来源保护与写拦截** | **原型部分通过**（只读源写操作返回 `ReadOnly`，源文件不变） | **生产全量闭环**（KDX-06-B、08-B、09、11 写端口前硬拦截） |
| **T07** | **主动锁定、超时、进程重启拒绝访问** | **原型通过**（递增锁世代，旧句柄无法申请租约） | **生产闭环**（KDX-04-B 生命周期协调器、真实 LMK 击杀回收） |
| **T09** | **构建后、发布前锁定，迟到结果丢弃** | **原型通过**（JVM 与独立进程双重验证构建后锁定发布失败） | **生产闭环**（KDX-04-A、KDX-09、KDX-10、KDX-11 主线程发布门禁） |
| **T10** | **请求范围租约复用与临时边界** | **原型通过**（独立进程受控读取一个条目，校验用途与身份） | **生产闭环**（KDX-04-D/E 解锁 Broker 与请求租约客户端） |
| **T11** | **完成、取消、超时、换库后旧请求失效** | **原型通过**（同 ID 复用拒绝，完成/取消/超时状态可区分） | **生产闭环**（KDX-04-B/D、KDX-09、KDX-10 `complete()` 释放） |
| **T12** | **独立进程、面板结束与目标切换** | **原型通过**（独立进程 provider 验证面板结束与目标切换拒绝） | **生产闭环**（KDX-10-A/UI 真实 `:ime` 独立进程与世代复验） |

---

## 4. 全量测试与编译验证

### 4.1 JVM 原型单元测试（3 类 29 用例，0 失败，0 错误）
- `takagi.ru.monica.keepass.kdx02.Kdx02FixtureGeneratorTest`：**1 passed**（确定性虚构 KDBX 生成器）；
- `takagi.ru.monica.keepass.kdx02.Kdx02VaultAccessPrototypeTest`：**17 passed**（复合凭据开库、锁定、超时、只读、探针）；
- `takagi.ru.monica.keepass.kdx02b.Kdx02bRequestBrokerPrototypeTest`：**11 passed**（调用令牌、UID/PID、锁世代、面板/目标、源修订）。
- **KDX-02 JVM 小计：29/29 全部通过**（执行耗时约 16s）。

### 4.2 模拟器独立进程仪器测试
- `takagi.ru.monica.keepass.kdx02b.Kdx02bIpcInstrumentedTest`：
  - 在 `emulator-5554`（PHY110、Android 15 / API 35）上通过真实独立进程执行全部 11 个仪器用例（用例 A–J、Z）；
  - 测试结果：**`OK (11 tests)`**，命令退出码 0，全流程 `FATAL EXCEPTION = 0`。

### 4.3 编译状态
- `./gradlew compileDebugKotlin compileDebugAndroidTestKotlin`：`BUILD SUCCESSFUL in 11s`，零错误。

---

## 5. 残余风险与前瞻审计项

1. **风险关卡 G1 判定**：
   - **结论：G1 仍不可判定通过**。
   - 依据：KDX-02 属于概念验证原型，其落盘探针基于测试临时目录与虚构夹具，不能替代生产全系统覆盖（需待 KDX-12、KDX-13、KDX-16 故障恢复与 KDX-17 全量内存/落盘审计完成后统一判定）。
2. **测试专用代码边界说明**：
   - `Kdx02VaultAccessPrototype`、`Kdx02bRequestBrokerPrototype` 与 `Kdx02bTestVaultProvider` 仅保留在 `test` 与 `androidTest` 源码集中作为行为回归基准，严禁被任何生产代码引用。

---

## 6. 收口裁决

综合上述审计事实：
- **KDX-02-A 与 KDX-02-B 均已完整达成原型任务既定探索目标与退出条件**；
- **明确保存了原型说明、淘汰了内存 Room/加密投影/Provider IPC 方案，确立了直接开库与请求范围租约模型**；
- **原型所验证的开库、租约、失效与身份隔离契约已在后续生产模块（KDX-04 至 KDX-11）中全量正式实现并闭环通过**；
- **未修改 Room schema、未触碰 FeatureFlags、未破坏 0=1 守卫、未引入生产旁路**；
- **裁决结果**：**同意 KDX-02 父任务正式收口，状态更新为 `已完成`**。
