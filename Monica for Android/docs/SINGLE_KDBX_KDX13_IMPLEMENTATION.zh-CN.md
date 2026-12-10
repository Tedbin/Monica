# 单 KDBX：KDX-13 Steam 内容与网络操作的会话适配

状态：**KDX-13 已实现并通过 25 个 `kdx13` JVM 用例、Steam 全套件 JVM 回归与 Debug 编译；KDX-13 改为 `待验证`，等待父任务收口评审**。T05、T09、T13–T15 仅取得 Steam 模块行为切片证据；尚未做设备、Release/R8、真实用户 KDBX 与真实 Steam 网络验证。G1 仍不可判定通过。

日期：2026-10-24。分支：`no-bitwarden`。基线：`b66ff5f0`。开始前工作区已存在 KDX-12 收口文档改动与未跟踪的 `SINGLE_KDBX_KDX12_CLOSEOUT_REVIEW.zh-CN.md`，本任务未回滚、覆盖或认领这些改动。

## 1. 范围与边界

### 1.1 本切片做什么

- Steam 进入、账号加载、保存、删除与会话 token 刷新统一接入单活动 KDBX 会话；
- 单库模式下不再从 `SteamDatabase`、Room 查询投影或设备兼容加密缓存回退；
- maFile 仍以带 `Monica.Type=steam_mafile_v1` 标记的 KDBX 条目 + maFile 附件持久化；
- 写入只经过既有 `KeePassKdbxService.executeWriteSession` 唯一写入器，携带活动租约源修订，提交后重读磁盘并 rebase；
- 锁定、切库、会话过期时清空 Steam 明文账号、令牌、TOTP、待处理登录与待导入密码；
- 只读来源允许浏览、TOTP 展示和只读网络操作，但新 maFile 保存、备注修改、删除、转移、远程移除认证器与 token 刷新写回明确返回 `ReadOnly`；
- 旧独立 `SteamDatabase` 行保持隔离：不自动迁移、不物理删除、不混入活动库列表；
- Steam API access token 不再跟随 HTTP 重定向到其他地址。

### 1.2 明确不做什么

- 不修改 Room schema/版本、历史迁移、共享 DAO、`FeatureFlags`；
- 不修改 Bitwarden/MDBX 桩化状态或 KeePass 远程同步；
- 不实现 KDX-15/16，不修改其他通用业务类型；
- 不修改 `PasswordDatabase`、`SteamDatabase`、`FeatureFlags`、Manifest 或 Gradle；
- 不删除或迁移旧 SteamDatabase 数据；
- 不承诺锁定后清除已被第三方读取或已进入协程栈的历史字节；本切片只保证 Monica 自身状态与持久化落盘面。

## 2. 关键设计决策

### 2.1 活动库会话是唯一内容与写入权威

新增 `SteamActiveVaultBridge`：

- `snapshot()` 只读取 `ActiveVaultRuntime` 的内存会话（live、databaseId、readOnly），进程重启不会恢复；没有活动会话时返回 `Locked`；
- `loadAccounts()` 先申请 HOME 租约，再通过 `ActiveVaultRuntime.list(lease)` 读取活动库条目投影；maFile 附件只经租约绑定的 `openStream()` 读取，不落到 Room、偏好或缓存目录；
- `upsert()/delete()` 通过 `SteamVaultWriteCoordinator` 先执行锁定/只读/跨库判断，再进入 `RuntimeSteamVaultWritePort`；
- 写入端口复核会话后申请 HOME 租约，并要求租约数据库与页面数据库一致；
- 旧 `SteamAccountRepository` 的 KDBX 缓存同步方法保留给历史兼容/迁移代码，但 Steam 活动库路径不再调用。

### 2.2 maFile 解析与敏感缓冲

新增 `SteamVaultAccountLoader`：

- 只处理带 `SteamExternalMaFileContract.MARKER_VALUE` 标记的条目；
- 附件按 `candidateFileNames` 顺序尝试，大小必须落在 `1..1 MiB`；
- 按活动库元数据声明的明文字节数精确读取，短读或多读均拒绝，避免用陈旧大小夹带额外字节；
- 解析后立即 `fill(0)` 明文字节缓冲；解析出的账号对象只在本次会话内存中返回；
- 任一附件流因锁定/过期/换库撤销时，整个加载返回失败，不会发布部分列表。

### 2.3 唯一写入器与提交后复核

`SteamActiveVaultKdbxWriter` 复用既有写入合同：

1. 从 `ActiveVaultRuntime.sessionCredentialOverride()` 取得当前会话凭据，不读取登记行备用密码；
2. `executeWriteSession(expectedRevisionToken = lease.sourceRevision, passwordOverride, keyFileBytesOverride)`；
3. 在 `ActiveVaultReadMutationGate` 内创建或更新条目、替换 maFile 附件、按 `groupPath` 重定位；
4. 提交后 `invalidateProcessCache` 并用同一凭据重新 `openNativeSession`，核对源修订、标记字段与 `v1:<hash>:<name>` 附件引用；
5. 复核通过后调用 `ActiveVaultRuntime.rebaseAfterCommittedWrite`；
6. 复核失败返回 `DurableNeedsRecovery`，不返回成功；冲突返回 `SourceChanged`，只读返回 `ReadOnly`。

因此不存在 Room-only 成功、本地加密副本成功或未复核的提交成功路径。

### 2.4 锁定、切库与会话过期失败关闭

`SteamViewModel` 在单库模式下：

- 启动时不再自动挑选第一个 Room 登记库，而是绑定当前活动会话；无会话时保持锁定并清空列表；
- 每 250 ms 的 TOTP tick 与每 1 s 的会话监视器检查活动会话；锁定或切库时：
  - 取消加载与登录轮询任务；
  - 清空 `accounts`、`currentCode`、确认、待批准登录、已授权设备、市场/库存状态；
  - 清空 `pendingMaFileSteamIdRequest`（其中包含明文导入密码）与撤销码提示；
- 所有网络入口（登录、验证码提交、QR、确认、登录批准、设备列表、设备撤销、库存、市场）在发起前检查活动会话；
- 确认、登录批准、设备列表、token 刷新与库存/市场更新在发布结果前再次检查；锁定后的迟到结果被丢弃。

### 2.5 只读来源

- `SteamVaultAccessPolicy` 将只读视为写操作的前置拒绝，发生在任何 KDBX 端口调用之前；
- 新 maFile 导入、代码密钥导入、登录结果保存、SteamID 补全、备注修改、删除、转移、远程移除认证器与刷新 token 写回均返回 `ReadOnly`；
- 只读仍允许读取账号、展示 TOTP、浏览确认/库存并执行不改变本地库的网络读取；
- 若访问令牌需要轮换而来源只读，刷新被拒绝并提示只读，不使用未持久化的新令牌继续操作。

### 2.6 网络边界

- `SteamApiClient` 为携带 `access_token` 的 API 请求创建独立 `apiClient`，关闭 `followRedirects` 与 `followSslRedirects`；API 重定向直接按失败处理，不会把 token 转发到其他主机；
- 既有 community 客户端保留固定 `steamcommunity.com`/`*.steamcommunity.com` host 校验、重定向限制与 referer 校验，本切片不放松；
- 未新增自定义代理或绕过路径，继续使用既有 DNS/HTTP 边界。

## 3. 数据流

| 阶段 | 入口 | 校验/动作 |
| --- | --- | --- |
| 进入 Steam | `SteamViewModel.bindActiveVault` | 无活动会话 → 锁定并清空；有会话 → 绑定 `KeePass(databaseId)` |
| 账号加载 | `SteamActiveVaultBridge.loadAccounts` | HOME 租约 → 活动库条目 → 标记过滤 → 租约流式读取 maFile → 精确大小校验 → 解析 → 零化缓冲 → 租约复验 |
| 保存/备注/删除 | `SteamActiveVaultBridge.upsert/delete` | 策略前置拒绝 → 端口复核 → 唯一写入器 → 提交后重读 → rebase |
| token 刷新 | `ensureSteamSession` → `persistRefreshedSession` | 锁定拒绝；只读且需轮换时返回 `ReadOnly`；写入失败不回退 |
| 网络结果发布 | 确认/登录/批准/设备/库存/市场 | 发布前检查活动会话；锁定后丢弃并清空 |
| 锁定/切库 | tick + 会话监视器 | 取消任务 → `clearedForVaultLock` → 无本地回退 |

## 4. 修改文件

新增：

- `app/src/main/java/takagi/ru/monica/steam/data/SteamVaultAccess.kt`
  - `SteamVaultSessionState`、`SteamVaultAccessPolicy`、加载/写入结果类型、`SteamVaultAccountLoader`、`SteamVaultWriteCoordinator`、maFile 附件 ID 计算。
- `app/src/main/java/takagi/ru/monica/steam/data/SteamActiveVaultBridge.kt`
  - 生产会话桥接、租约绑定附件流、唯一 KDBX 写入端口、提交后读回复核与 rebase。
- `app/src/main/java/takagi/ru/monica/steam/ui/SteamVaultUiState.kt`
  - 锁定清理扩展。
- 测试：`app/src/test/java/takagi/ru/monica/steam/kdx13/`
  - `SteamVaultAccessPolicyTest.kt`
  - `SteamVaultWriteCoordinatorTest.kt`
  - `SteamVaultAccountLoaderTest.kt`
  - `SteamVaultUiStateTest.kt`
  - `SteamActiveVaultStorageProbeTest.kt`
  - `SteamKdx13SourceGuardTest.kt`

修改：

- `app/src/main/java/takagi/ru/monica/steam/ui/SteamViewModel.kt`
  - 单库会话绑定、加载、保存、删除、备注、token 刷新、转移、锁定清理、网络前置/发布复验。
- `app/src/main/java/takagi/ru/monica/steam/ui/SteamQrScannerScreen.kt`
  - 单库模式改用活动库加载，不回退本地 Room 账号表。
- `app/src/main/java/takagi/ru/monica/steam/network/SteamApiClient.kt`
  - API 客户端禁止跟随重定向。
- `docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md`
  - 状态与检查点记录。

未修改：Room schema/版本、历史迁移、共享 DAO、`FeatureFlags`、Bitwarden/MDBX 桩化、KeePass 远程同步、`PasswordDatabase`、`SteamDatabase`、Manifest、Gradle、非 Steam 业务。

## 5. 验证结果

```bash
flock -w 1200 /tmp/monica-gradle.lock -c "./gradlew :app:compileDebugKotlin --console=plain"
# BUILD SUCCESSFUL

flock -w 1200 /tmp/monica-gradle.lock -c \
  "./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.steam.kdx13.*' --console=plain"
# BUILD SUCCESSFUL
# 6 suites / 25 tests, failures=0, errors=0, skipped=0

flock -w 1200 /tmp/monica-gradle.lock -c \
  "./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.steam.*' --console=plain"
# BUILD SUCCESSFUL
# Steam 全量回归包含 kdx13；failures=0, errors=0
```

### 5.1 测试覆盖

- `SteamVaultAccessPolicyTest`（5）：锁定拒绝加载/写入/网络；只读允许读取但拒绝写入；只读仅在需要轮换时拒绝 token 刷新；跨库写入拒绝；live 但无 databaseId 仍失败关闭。
- `SteamVaultWriteCoordinatorTest`（4）：只读、锁定、跨库在写端口前拒绝且端口调用为 0；活动会话只调用一次端口且无本地库写入；端口异常返回 `WriteFailed`，不产生本地回退成功。
- `SteamVaultAccountLoaderTest`（6）：标记条目解析；未标记条目忽略；超大附件不打开内容；明文字节数短/长不匹配拒绝；租约撤销中止整个加载；无效 maFile 不产生记录。
- `SteamVaultUiStateTest`（1）：锁定清理账号、TOTP、待处理登录与待导入明文密码。
- `SteamActiveVaultStorageProbeTest`（4）：只读/锁定保存前后活动 KDBX 源文件字节不变、端口写入 0、本地库写入 0、缓存目录为空；可写保存只写入活动 KDBX 端口；进入 Steam 加载不产生缓存/本地数据库文件。
- `SteamKdx13SourceGuardTest`（5）：唯一写入器/租约修订/凭据覆盖/rebase/标记与附件保护；活动桥接不依赖 SteamDatabase、Repository、兼容加密与缓存同步；ViewModel 具备锁定/只读/会话校验；API 禁止重定向；扫码页单库路径先于本地 Room 路径。

### 5.2 落盘探针

探针使用 JUnit `TemporaryFolder` 模拟活动库文件、缓存目录与本地数据库写入计数器：

- 只读/锁定：源文件保持原字节，写端口调用 0，本地库写入 0，缓存目录空；
- 可写：仅活动库端口发生一次写入，本地库写入 0，缓存目录空；
- 加载：只读取附件流并解析，缓存目录与本地数据库文件均不产生。

该探针为模块级证据，不等同于真实设备 `filesDir`/`cacheDir`、Room WAL/SHM、偏好、日志与设备密钥恢复探针；后者仍属 KDX-17/父任务范围。

## 6. 规格覆盖状态

| 规格 | 本切片证据 | 状态 |
| --- | --- | --- |
| T05 只读入口 | 新 maFile/备注/删除/转移/认证器移除/token 刷新写回在写端口前返回 `ReadOnly`；探针确认源文件不变且端口调用 0 | **Steam JVM 切片通过**；未做真实只读 URI/SAF 设备验证 |
| T09 锁定迟到结果 | 网络入口前置会话检查；确认/登录批准/设备/库存/市场发布前复验；锁定清理 UI 与待处理状态 | **Steam JVM 切片通过**；未做真实并发设备注入 |
| T13 进入 Steam | 只读活动库条目与租约附件流；无 Room 投影、兼容加密缓存或内部 key-file 副本 | **Steam JVM 子集通过**；未做全系统日志/偏好/WAL 审计 |
| T14 存储与诊断 | 模块级临时目录探针确认零缓存/本地库写入；不新增加密落盘路径 | **子集通过（模块级）**；真机/Release/全存储面审计待后续 |
| T15 KDBX 写入 | 唯一 `executeWriteSession` + 源修订 + 提交后重读标记/附件 + rebase；失败/冲突/只读/桥接缺失无 Room-only 成功 | **Steam JVM 与源码契约切片通过**；未做真实 KDBX 故障注入 |
| 旧账号隔离 | 单库模式不订阅/读取 `SteamDatabase`，不调用 KDBX 账号缓存同步；旧行不删除、不迁移 | **通过（模块级）** |
| 网络边界 | API 重定向关闭；community host/redirect/referer 既有校验保留 | **通过（模块级）** |

因此 **KDX-13 改为 `待验证`，等待父任务收口评审**；本文不得被引用为 T05、T09、T13–T15、KDX-13 或 G1 整体通过。

## 7. 残余风险

- **真实 KDBX 未在本切片 JVM 用例中驱动**：写入器契约、读回复核与失败映射由源码守卫与纯逻辑测试覆盖；真实 KDF/编码/文件系统行为依赖既有 KDX-03/06/12 写入器回归。
- **回收站过滤缺失**：活动库投影 `ActiveVaultEntry` 不含回收站标记，带 Steam 标记且位于回收站的条目可能仍被加载；旧 `SteamKeePassAccountStore` 会跳过。需要后续活动库投影补充非秘密回收站元数据。
- **DurableNeedsRecovery 重试**：提交可能已持久化但复核/rebase 失败时返回恢复状态；若用户立即重复导入且未重新加载，仍可能按新条目重试。未在本切片引入 idempotency key 或恢复回放。
- **加载诊断信息**：新加载器未保留旧 `SteamKeePassLoadReport` 的缺失/无效附件计数，UI 诊断信息减少。
- **设备与 Release**：未做模拟器/真机锁定、切换库、只读 SAF、真实 Steam 网络、Release/R8 与 mapping 验证。
- **全存储面审计**：未扫描日志、偏好、Room WAL/SHM、恢复文件与设备密钥恢复路径；G1 仍不可判定通过。
- **内存物理擦除**：JVM 字符串与解析副本无法保证物理擦除；本切片只主动零化可变的 maFile 明文字节缓冲。
- **网络边界**：API 重定向已关闭，但既有代理/DNS 配置与真实环境行为未在本切片验证。

## 8. 工作区与提交

- 新增：`SteamVaultAccess.kt`、`SteamActiveVaultBridge.kt`、`SteamVaultUiState.kt`、`kdx13/`（6 个测试文件）、本文件。
- 修改：`SteamViewModel.kt`、`SteamQrScannerScreen.kt`、`SteamApiClient.kt`、tracker。
- 未修改：Room schema/版本、历史迁移、共享 DAO、`FeatureFlags`、Bitwarden/MDBX、KeePass 远程同步、`PasswordDatabase`、`SteamDatabase`、Manifest、Gradle。
- 未使用真实用户密码、密钥文件、token、真实 KDBX 内容或设备秘密；测试使用虚构账号与示例 maFile。
- 未提交、未推送；按任务约束等待用户授权。
