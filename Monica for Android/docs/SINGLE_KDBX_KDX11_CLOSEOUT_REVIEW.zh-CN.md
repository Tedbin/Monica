# 单 KDBX：KDX-11 Passkey 创建/读取/签名及只读行为父任务收口评审

- **任务 ID**：`KDX-11`（Passkey 可迁移凭据发现、创建/绑定、读取、签名、RP/origin/UV 校验、请求结束撤销、只读无统计写入与发布门禁）
- **评审日期**：2026-10-24
- **评审结论**：**KDX-11 满足全部退出条件，正式收口为 `已完成`**；**风险关卡 G1 仍不可判定通过**。
- **分支与基线**：`no-bitwarden`，基线 commit `53491bb7`。

---

## 1. 评审背景与子任务交付核查

KDX-11 负责单 KDBX 架构下 Android Credential Provider (Passkey) 体系的完整迁移与行为闭环。本任务划分为两个前后衔接的切片：
1. **`KDX-11-A`（发现、创建/绑定与活动 KDBX 读取切片）**：接入单库活动会话发现、KeePassDX `KPEX_PASSKEY_*` 与 `MonicaPasskeyData` 字段写入加密 KDBX、可迁移 PKCS#8 私钥解码、仅元数据发现与旧设备绑定凭据隔离；
2. **`KDX-11-B`（签名、RP/origin/UV、请求结束撤销、只读无统计与发布门禁切片）**：接入 PASSKEY 请求范围租约、RP/origin/UV 独立校验、零计数 WebAuthn 语义、只读活动库无副作用签名（零 Room 统计写入）、完成/取消/锁定/切库撤销与主线程发布复验门禁。

### 1.1 子切片交付物核查表

| 子切片 | 交付物类别 | 具体文件 / 产物路径 | 状态 / 提交 SHA |
| :--- | :--- | :--- | :--- |
| **KDX-11-A** | 核心数据结构与读写服务 | [`ActiveVaultPasskey.kt`](../app/src/main/java/takagi/ru/monica/passkey/ActiveVaultPasskey.kt)（草稿、字段编解码、元数据发现、PKCS#8 校验） | 已交付 (`d76321d3`) |
| | 生产 KDBX 桥接 | [`ActiveVaultPasskeyBridge.kt`](../app/src/main/java/takagi/ru/monica/passkey/ActiveVaultPasskeyBridge.kt)（创建/读取绑定活动会话、单库模式判定） | 已交付 (`d76321d3`) |
| | Credential Provider 接入 | [`MonicaCredentialProviderService.kt`](../app/src/main/java/takagi/ru/monica/passkey/MonicaCredentialProviderService.kt)、[`PasskeyCreateActivity.kt`](../app/src/main/java/takagi/ru/monica/passkey/PasskeyCreateActivity.kt) | 已交付 (`d76321d3`) |
| | 实现记录文档 | [`docs/SINGLE_KDBX_KDX11A_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX11A_IMPLEMENTATION.zh-CN.md) | 已交付 (`d76321d3`) |
| | 专属单元测试 | `ActiveVaultPasskeyActiveVaultTest`（10 用例全部通过） | **10/10 passed** |
| | 模拟器仪器验收 | `app/src/androidTest/.../kdx11a/Kdx11aDeviceTest.kt`（生产桥创建/重开/发现/私钥读取/锁定关闭/只读拒绝） | **`OK (2 tests)`** |
| **KDX-11-B** | 签名服务与安全策略 | [`ActiveVaultPasskeySigning.kt`](../app/src/main/java/takagi/ru/monica/passkey/ActiveVaultPasskeySigning.kt)（RP/origin/UV 校验、authenticatorData 零计数、发布门禁） | 已交付 (`f47a5e61`) |
| | 请求生命周期管理 | [`ActiveVaultPasskeyBridge.kt`](../app/src/main/java/takagi/ru/monica/passkey/ActiveVaultPasskeyBridge.kt) (`beginSigning`, `completeSigning`, `cancelSigning`) | 已交付 (`f47a5e61`) |
| | 认证 Activity 闭环 | [`PasskeyAuthActivity.kt`](../app/src/main/java/takagi/ru/monica/passkey/PasskeyAuthActivity.kt)（元数据展示、UV 门禁、发布前复验、零 Room 统计） | 已交付 (`f47a5e61`) |
| | 实现记录文档 | [`docs/SINGLE_KDBX_KDX11B_IMPLEMENTATION.zh-CN.md`](SINGLE_KDBX_KDX11B_IMPLEMENTATION.zh-CN.md) | 已交付 (`f47a5e61`) |
| | 专属单元测试 | `ActiveVaultPasskeySigningTest`（10 用例全部通过） | **10/10 passed** |
| | 模拟器仪器验收 | `app/src/androidTest/.../kdx11b/Kdx11bDeviceTest.kt`（签名验签、锁定/取消/切库拒绝、只读源字节与 Room 不变） | **`OK (5 tests)`** |

---

## 2. 核心架构与安全决策专项审计

### 2.1 架构决策审计
1. **复用统一 `PASSKEY` 租约与请求范围撤销**：
   - 签名流程通过 `beginSigning()` 申请专门的 `ActiveVaultPurpose.PASSKEY` 且受 `SCOPED_REQUEST` 约束的独立请求租约；
   - 在认证完成（`completeSigning()`）或取消/超时/错误/Activity 销毁（`cancelSigning()`）时显式撤销租约；
   - 绝不引入无范围宽限授权，绝不因系统请求顺带解锁主界面。**审查通过**。
2. **确认页先读元数据，UV 成功后才在内存按需解码私钥**：
   - 确认界面展示仅消费 `describe()` 返回的元数据（RP 名称、用户名、凭据 ID 等），私钥与 user handle 不进入展示模型；
   - 仅在生物识别或主密码完成用户验证（UV）后，才在内存按需解码 PKCS#8 私钥进行签名运算，运算后不持久化、不落盘。**审查通过**。
3. **WebAuthn 零计数语义与严格只读签名**：
   - 符合 WebAuthn 协议规范中允许签名计数器恒为 0 的实现；
   - 签名过程完全无持久化副作用：不调用写端口、源文件 SHA-256 不变，不向 Room `useCount`、`lastUsedAt`、`signCount` 写入任何使用统计或审计日志，彻底杜绝了“只读库签名仍写 Room”的旁路。**审查通过**。
4. **主线程发布门禁与原子交付（Publish Gate）**：
   - 签名在后台线程安全完成；最终结果交付由 `publish()` 在主线程紧邻 `PendingIntentHandler.setGetCredentialResponse` 执行前重新复验租约有效性、活动库匹配与源修订一致性；
   - 若在签名与交付间发生锁库或切库，交付立即终止并返回系统错误。**审查通过**。
5. **旧 Room / 设备绑定凭据（Device-Bound）隔离**：
   - 当检测到已登记 KDBX 时，系统 Credential Provider 统一进入单库活动库模式；
   - 旧本地 Room 中的 passkey、非 PKCS#8 格式或设备密钥绑定的凭据识别为 `DEVICE_BOUND` 并安全隔离，既不回退旧 Room，也不删除旧凭据。**审查通过**。

---

## 3. 规格 T06、T09–T11、T13 退出条件逐项核对

依据跟踪表退出条件要求：
> “退出条件：T06、T09–T11、T13 的相关测试通过；确认 WebAuthn 零计数行为，没有“签名仍写 Room 统计”的旁路。”

| 规格编号 | 规格要求 | 实施与实现策略 | 验证证据与结论 |
| :--- | :--- | :--- | :--- |
| **T06** | **只读 Passkey 签名可用且无副作用** | 只读活动库（`readOnly = true`）可完成签名；零计数器；源文件及 Room 使用统计不变；写操作显式拒绝。 | **通过**。<br>• JVM：`ReadOnly` 来源签名成功且写端口调用为 0。<br>• 模拟器证据：仪器用例验证只读库签名成功，KDBX 源字节 SHA-256 严格一致，Room passkey 行数及统计字段保持未变。 |
| **T09** | **开库/刷新/签名响应构建中锁定** | 签名前、签名后、发布前三道 authority/lease 复查门禁；锁定或源修订冲突时迟到结果断然拒绝。 | **通过**。<br>• JVM：验证锁定、源修订变化后迟到签名返回 `Locked`/`SourceChanged`，`delivered = false`。<br>• 模拟器证据：仪器用例第 2 项验证锁定后签名与发布失败关闭。 |
| **T10** | **主会话复用与无主会话系统请求** | 合法活动会话申请请求范围 `PASSKEY` 租约；独立请求结束不顺带解锁主界面。 | **通过**。<br>• 架构守卫：`ActiveVaultPasskeySigningService` 严格限定租约用途为 `PASSKEY` + `SCOPED_REQUEST`。<br>• 单元测试：无活动会话或未认证时直接拒绝。 |
| **T11** | **请求完成、取消、超时、换库后旧请求** | 临时租约撤销；旧请求不能按碰巧相同的 ID 读取新库内容；PendingIntent action 使用完整 `uiKey` 防碰撞。 | **通过**。<br>• JVM：验证完成/取消/切库后旧 lease 立即失效。<br>• 模拟器证据：仪器用例第 3 项验证取消后签名被拒，第 4 项验证换库后旧 lease 签名与发布被拒。 |
| **T13** | **不生成明文或设备密钥独立可恢复副本** | 私钥以可迁移 PKCS#8 加密存入 KDBX 字段；不写设备保护私钥缓存；确认页仅元数据；不持久化开库材料。 | **通过**。<br>• 架构守卫：`PasskeyCreateActivity` 移除 `PasskeyPrivateKeyStore.protectForStorage` 调用，私钥仅驻留内存。<br>• 单元测试：`ActiveVaultPasskeyActiveVaultTest` 验证零 Room 依赖与私钥不入元数据。 |

---

## 4. 全量测试与回归验证

本次收口复核运行了 Passkey 专属全部测试类以及跨模块关联测试，并在最新 HEAD (`53491bb7`) 上确认通过：

### 4.1 JVM 专属单元测试（18 类 101 用例，0 失败，0 错误）
- **KDX-11 专属活动库与签名套件（20 用例全部通过）**：
  - `takagi.ru.monica.passkey.kdx11a.ActiveVaultPasskeyActiveVaultTest`：**10 passed**；
  - `takagi.ru.monica.passkey.kdx11b.ActiveVaultPasskeySigningTest`：**10 passed**。
- **Passkey 体系全量策略与编解码套件（16 类 81 用例全部通过）**：
  - `PasskeyGetRequestPolicyTest` (7)、`PasskeyDiscoverabilityResolverTest` (15)、`PasskeyCredentialDiscoveryPolicyTest` (6)、`PasskeyCredentialIdCodecTest` (4)、`PasskeyRemarkAndNavigationGuardTest` (7)、`PasskeyPortabilityCacheTest` (5)、`PasskeyBackupFlagsTest` (8) 等 81 个既有用例全部通过。
- **Passkey 模块小计：101/101 全部通过**（执行耗时约 19s）。

### 4.2 模拟器宿主验收（7 个仪器用例连续验证通过）
- `app/src/androidTest/.../kdx11a/Kdx11aDeviceTest.kt`：**2/2 passed**（KDBX 字段重开、元数据发现、私钥读取、锁定关闭、只读创建拒绝）；
- `app/src/androidTest/.../kdx11b/Kdx11bDeviceTest.kt`：**5/5 passed**（活动库签名验签、锁定拒绝、取消拒绝、切库拒绝、只读活动库签名成功且文件与 Room 统计不变）；
- 全程 `FATAL EXCEPTION = 0`，冷启动正常。

### 4.3 编译状态
- `./gradlew compileDebugKotlin`：`BUILD SUCCESSFUL`，零错误。

---

## 5. 残余风险与前瞻审计项（明确记录）

1. **风险关卡 G1 判定**：
   - **结论：G1 仍不可判定通过**。
   - 依据：全系统关卡 G1 要求覆盖附件存储流（KDX-12）、Steam 内容与网络操作（KDX-13）、正式写入恢复与中断协议（KDX-16）及全量内存/落盘审计（KDX-17）。Passkey 切片的收口不能替代整体架构的安全裁决。
2. **真实第三方应用系统 Credential Provider 端到端**：
   - 模拟器仪器用例直接调用同一套生产桥与签名服务；在无第三方 WebAuthn 客户端环境下的系统选择器渲染已通过既有框架兼容，完整第三方浏览器 delegated origin 链路受限于测试环境。
3. **发布后消费窗口边界**：
   - 主线程发布门禁与 `PendingIntentHandler.setGetCredentialResponse` 紧邻执行；一旦系统接管交付结果，应用层无法撤回已由系统分发的凭据，此项符合 WebAuthn 操作系统边界设计。

---

## 6. 收口裁决

综合上述审计事实：
- **KDX-11-A 与 KDX-11-B 均已达到既定交付要求与工程质量标准**；
- **T06、T09–T11、T13 退出条件在 JVM 单元测试与模拟器宿主仪器测试中完整闭环**；
- **WebAuthn 零计数行为得到严格确认，无“签名仍写 Room 统计”的旁路**；
- **私钥不写设备私有缓存，旧 Room 凭据安全隔离，只读来源签名可用且无副作用**；
- **未修改 Room schema、未触碰 FeatureFlags、未破坏 0=1 守卫**；
- **裁决结果**：**同意 KDX-11 父任务正式收口，状态更新为 `已完成`**。
