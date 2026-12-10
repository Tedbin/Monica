# 单 KDBX 直接解锁：KDX-04-E IME 迁移设计（评审稿）

状态：**已按用户授权实施 KDX-04-E-1 与 KDX-04-E-2（PASSWORDS、AUTHENTICATORS 与 DOCUMENTS 均已迁移到租约读取）**。实施结果、证据与未覆盖项见 [KDX-04-E-1 实现记录](SINGLE_KDBX_KDX04E1_UNLOCK_BROKER_IMPLEMENTATION.zh-CN.md) 与 [KDX-04-E-2 实现记录](SINGLE_KDBX_KDX04E2_IMPLEMENTATION.zh-CN.md)。

日期：2026-10-21。
前置：[KDX-04-C 生命周期接线设计](SINGLE_KDBX_KDX04C_LIFECYCLE_WIRING_DESIGN.zh-CN.md)、[KDX-04-D 实现记录](SINGLE_KDBX_KDX04D_IMPLEMENTATION.zh-CN.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)、[KeePass-Only 实施计划](KEEPASS_ONLY_IMPLEMENTATION_PLAN.zh-CN.md)。

---

## 0. 结论摘要

1. 当前**不存在正式的 KDBX 开库入口**。`ActiveVaultRuntime.open(...)` 只被测试调用；`issueGrant(...)` 只能由主进程调用，`IActiveVaultReader` 明确没有 open/lock/grant 方法。因此 IME 无法在不新增正式入口的前提下完成端到端的租约消费。
2. 当前 `:ime` 仍直接读取 Room 与 `SessionManager`/`SecondarySessionManager`，并在 `:ime` 进程内完成生物识别/密码解锁；解锁结果通过**包内广播**回传。这与 KDX-04 的新授权模型不兼容。
3. 建议的最小迁移路径是：由**主进程**在用户在场时建立唯一会话，并通过**显式绑定 + Binder 回调**把一次性 grant 交付给经过服务端身份校验的真实 `:ime` PID；IME 只持有租约与有界缓存。**不使用广播传递任何凭据或授权**。
4. 正式开库入口是 KDX-04-E 的硬前置条件。在该入口获得单独授权前，不应用测试服务、调试客户端或直接调用 `ActiveVaultRuntime` 来“演示”IME 租约消费。
5. 本文件对安全模型给出建议与选项，但**不替用户选择最终模型**；带 `[待确认]` 的条目必须在实施前由用户裁决。

---

## 1. 现状核对（证据）

### 1.1 新运行时与 IPC 的边界

| 事实 | 证据 |
| --- | --- |
| 运行时仅主进程持有授权对象 | `ActiveVaultRuntime.initialize` 在非主进程直接 `return`（`ActiveVaultRuntime.kt:48-60`） |
| 开库入口只存在于主进程内部对象 | `ActiveVaultRuntime.open`（`ActiveVaultRuntime.kt:91-109`），当前无生产调用方 |
| grant 只能主进程签发 | `issueGrant` 注释明确“no IPC method that calls this function”（`ActiveVaultRuntime.kt:111-133`） |
| 服务无 open/lock/grant 事务 | `IActiveVaultReader.aidl:6-25` |
| 服务只接受同 UID、真实 `:ime` 进程 | `ActiveVaultReaderService.callerOrNull`（`ActiveVaultReaderService.kt:392-400`），Manifest 中 `exported=false`（`AndroidManifest.xml:304-307`） |
| `list`/`search` 不返回秘密，`detail` 才返回 | `ActiveVaultReaderService.kt:130-180`、`261-307` |
| 租约默认 60 秒，一次性 grant，绑定 UID/PID/purpose | `ActiveVaultIpcProtocol.kt`、`ActiveVaultGrantStore`、KDX-04-D 文档 §4 |

### 1.2 IME 当前数据路径

| 事实 | 证据 |
| --- | --- |
| 直接观察旧会话状态 | `combine(SessionManager.isUnlocked, SecondarySessionManager.isUnlocked)`（`MonicaInputMethodService.kt:208-219`） |
| 直接判断解锁 | `updateUnlockState` 调用 `canAccessVaultNowStrict` / `unlockVaultForDeveloperBypass`（`MonicaInputMethodService.kt:844-873`） |
| 直接读 Room | `loadImeVaultSources`、`secureItemDao().getActiveItemsByTypeSync`、`customFieldDao`（`MonicaInputMethodService.kt:636-829`、`1105-1108`） |
| 进程内解锁 UI | `ImeUnlockActivity`（生物识别/密码）与 `ImeBiometricAuthActivity`，均在 `:ime`（`AndroidManifest.xml:483-498`） |
| 解锁结果走包内广播 | `ImeUnlockActivity.kt:152-160`、`ImeBiometricAuthActivity.kt:108-116`；接收器在 `MonicaInputMethodService.kt:121-160` |
| 解锁后写入旧会话 | `securityManager.unlockVaultWithPassword` / `unlockVaultWithBiometric` + `markSecondaryVaultAuthenticated`（`ImeUnlockActivity.kt:110-140`） |
| IME 不监听屏幕熄灭 | 服务中无 `ACTION_SCREEN_OFF` 处理；缓存仅由会话流、数据修订或手动失效清理（`MonicaInputMethodService.kt:1526-1536`） |

### 1.3 结论

在正式开库入口、用户在场交付通道和 IME 读取面三者就绪之前，IME 迁移**不能端到端完成**。任何通过调试服务、测试 provider 或直接 runtime 调用来绕过这三者的做法，都不属于 KDX-04-E 验收。

---

## 2. 主进程会话来源与最小正式开库入口

### 2.1 必须满足的不变量

1. 会话只能在主进程内由 `ActiveVaultRuntime` 建立，且必须在 `lifecycleReady == true` 时建立。
2. 建立会话前必须完成**用户在场证明**。设备已解锁（`KeyguardManager` 未锁定）不等于用户同意解锁密码库；两者不能互相替代。
3. 凭据来源（主密码、生物识别解锁的 KEK、未来设备凭据）必须由主进程获取；`:ime` 不得把明文密码、派生密钥或解密后的 KDBX 字节传给主进程。
4. 开库请求必须绑定具体来源（KDBX 路径/数据库登记项）与操作目的；切换来源必须创建新会话或明确拒绝旧租约。
5. 失败必须返回稳定失败原因；不得回退为“Room 可用即成功”。

### 2.2 建议的最小入口契约（不实施，仅评审）

建议新增一个**主进程内**的窄入口，例如：

```text
ActiveVaultUnlockBroker（主进程，exported=false）
  └─ requestUnlock(requestId, purpose, callbackBinder)
       ├─ 校验 Binder 调用者：同 UID、进程名 == "<package>:ime"
       ├─ 记录服务端观察到的 uid/pid，不接受客户端自报 PID
       ├─ 启动主进程解锁 Activity（显式 Intent，携带 opaque requestId）
       ├─ 用户在场验证成功后，主进程调用 ActiveVaultRuntime.open(...)
       └─ 成功后 issueGrant(callerPid = 服务端观察到的 pid, purpose = IME)
            通过 callbackBinder 一次性回传 grant handle（oneway）
```

要点：

- **PID 来源**：必须由主进程通过 `Binder.getCallingPid()` + 进程名校验获得，不能从 Intent extra、Bundle 或广播中读取。
- **requestId**：由主进程生成，只用于关联 UI 与回调；它不是授权，不能替代 grant。
- **callbackBinder**：`oneway` 回调接口，IME 注册 `DeathRecipient`；主进程在签发 grant 前也对该 binder 注册死亡通知。
- **无 AIDL open**：`IActiveVaultReader` 仍不增加 open/lock/grant；解锁 broker 与只读 reader 分离，避免把“读取”接口扩大为“授权”接口。
- **单次有效**：requestId 与 grant 都是一次性；重复回调、重复兑换、超时后兑换均失败。
- **超时**：解锁请求应有短有效期（建议 ≤60 秒，`[待确认]`）；超时后主进程丢弃请求，IME 回到“需要解锁”。

### 2.3 当前缺口清单

| 缺口 | 影响 | 是否 KDX-04-E 前置 |
| --- | --- | --- |
| 无正式开库入口 | IME 无法获得会话 | 是 |
| 无主进程解锁 UI/凭据获取 | 无法证明用户在场 | 是 |
| 无来源选择/多库策略 | 无法确定打开哪个 KDBX | 是 |
| 无 IME→主进程解锁请求通道 | 无法安全交付 grant | 是 |
| 无 OTP/卡包读取面 | AUTHENTICATORS/DOCUMENTS 无法迁移 | 是（分面板可分批） |
| 无字段投影 | `detail` 会一次性返回密码、备注、自定义字段 | 否，但建议在迁移前确认 |

---

## 3. 用户在场与授权交付模型

### 3.1 推荐流程（建议，待确认）

1. 用户在 IME 面板中**主动点击**“解锁”或某个条目。
2. `:ime` 通过显式绑定调用主进程 unlock broker，传入 `purpose = IME` 与一次性回调 binder。
3. broker 校验调用者后，启动主进程解锁 Activity（透明/对话框样式，可复用现有认证组件）。
4. 用户在**主进程 Activity** 中完成生物识别或主密码验证。
5. 主进程打开 KDBX、建立会话，并针对 broker 观察到的真实 `:ime` PID 签发一次性 grant。
6. grant 仅通过回调 binder 返回；IME 立即用它 `requestLease`，随后只使用租约读取。
7. 用户取消、验证失败、超时、进程死亡、屏幕熄灭、主任务移除都会使请求/ grant 失效；IME 显示“需要解锁”，不自动重试。

### 3.2 明确禁止

- **禁止广播传递 token/grant/密码/派生密钥**。现有 `ACTION_IME_BIOMETRIC_RESULT` 只传递布尔结果与错误文本，但新模型不应继续把它作为授权通道。
- **禁止把 PID 放进可伪造的 Intent/Bundle**。PID 必须由主进程在 Binder 事务中观察。
- **禁止 IME 直接调用** `ActiveVaultRuntime.issueGrant`、`open` 或新的 broker 内部方法（跨进程不可达，且不应通过反射/同 UID 绕过）。
- **禁止后台自动拉起主进程解锁 UI**。只有当前输入会话可见且由用户手势触发时才允许。
- **禁止在主进程解锁 Activity 中接受来自 `:ime` 的明文凭据**。

### 3.3 绑定死亡、结果丢失、重试与进程重启

| 事件 | 处理 |
| --- | --- |
| IME 进程死亡 | 主进程 `DeathRecipient` 丢弃未交付 grant；已签发未兑换 grant 在 TTL 后失效；已有租约由 reader 服务的 `linkToDeath` 取消（已实现） |
| 主进程死亡 | IME 的 binder 回调收到 `onBindingDied`/`onServiceDisconnected`；IME 清空租约与缓存，fail-closed |
| 结果丢失/超时 | IME 不自动重试；显示“需要解锁”；requestId 过期；用户可再次主动发起 |
| 用户取消 | 主进程不打开库、不签发 grant；IME 保持锁定态 |
| 主进程进程重启 | 所有会话/grant/租约丢失；IME 重新绑定后必须重新走用户在场流程 |
| IME 进程重启 | 新 PID；旧 grant 因 PID 绑定失效；旧租约因死亡通知取消 |
| 配置变更 | 主进程 Activity 重建不等于重新授权；requestId/grant 状态由主进程运行时持有，不因旋转恢复 |

### 3.4 威胁模型（初稿）

| 威胁 | 缓解 |
| --- | --- |
| 其他应用伪造解锁请求 | broker/Activity `exported=false`；同 UID 校验；进程名严格为 `:ime` |
| 其他内部进程冒充 IME | 服务端进程名校验（现有 `ActiveVaultProcessIdentity.isImeProcess`）；同 UID 不构成充分条件 |
| 广播拦截/伪造 | 不使用广播传递授权；回调 binder 只对已验身份可用 |
| grant 重放 | 一次性消费；UID+PID+purpose 绑定；短 TTL；兑换失败不恢复 |
| PID 复用 | 死亡绑定 + 短 TTL + 兑换时再次校验真实 PID/进程名 |
| 恶意 IME 持续轮询 | 每个调用者租约上限（现有 2）；解锁请求需用户手势；请求速率与并发限制 |
| 屏幕被观察 | 解锁 UI 与 IME 敏感面板不进入最近任务缩略图；`FLAG_SECURE` 仅在确认不破坏 IME 输入的前提下使用 |
| 内存转储/崩溃日志 | 不把秘密写入日志/异常文本；缓存尽量短命；`[待确认]` 零化策略 |

### 3.5 失败关闭规则

- broker 不可用、绑定失败、`onNullBinding`、调用者校验失败 → IME 不得读取任何数据。
- grant 未在 TTL 内兑换、兑换返回 `GRANT_INVALID`/`CALLER_REJECTED`/`WRONG_PURPOSE` → 清空租约与缓存，显示需要解锁。
- 主会话已锁定/过期/源变更 → 所有读取返回 `LOCKED`/`EXPIRED`/`SOURCE_CHANGED`；IME 不得回退到 Room。
- 任何未识别错误 → 视为不可用，不视为成功。

---

## 4. 保留 IME 进程内解锁体验，同时禁止系统请求解锁主应用

### 4.1 体验目标

- 用户仍从输入法面板一键进入解锁；交互层级、文案与生物识别/密码回退体验尽量保持。
- 解锁成功后回到原输入框，原查询/面板状态可恢复。
- 解锁取消后回到锁定面板，不丢输入内容。

### 4.2 建议实现方式

1. **解锁 UI 呈现迁移到主进程**：复用现有 `MonicaPasswordDialogAuthScreen` 与 `BiometricAuthHelper`，放入主进程透明 Activity；视觉上仍由 IME 触发。
2. **IME 保留触发与状态机**：`ImeUnlockActivity` 不再作为授权来源；可以保留为“跳转壳”，但不得调用 `unlockVaultWith*` 作为新授权。
3. **“进程内解锁”只用于非 KDX 内容**：若某些旧 Room 内容仍需本进程解锁，必须与新租约路径在状态与 UI 上显式区分；**绝不能**把 `:ime` 本地解锁成功当作 `ActiveVaultRuntime` 会话已建立。
4. **单次用户手势**：只有 `inputViewVisible`、当前面板可见且用户点击时才允许发起；不在 `onWindowShown`、定时器、数据库观察或自动重试中发起。
5. **禁止系统路径触发**：广播接收器、JobScheduler、Worker、无障碍事件、通知操作均不得启动主进程解锁 Activity；只有 IME 服务的用户交互路径可以。

### 4.3 边界说明

- 主进程解锁 Activity 必须 `exported=false`，并通过显式组件启动；外部应用无法直接拉起。
- 若主进程 Activity 被用户切走/取消，IME 必须视为取消，不得在返回时自动完成。
- `[待确认]` 是否允许 IME 在当前输入应用为敏感字段（密码框）时展示列表元数据；建议仍允许标题/用户名，但密码只在用户明确选择后短暂显示/填充。

---

## 5. 禁止把旧 SessionManager / SecondarySessionManager 状态映射为新授权

### 5.1 明确不作为授权依据的 API

以下状态或方法**不得**用于建立、恢复或验证 `ActiveVaultRuntime` 会话，也不得用于签发 grant：

- `SessionManager.isUnlocked`
- `SessionManager.canAccessVaultNowStrict(...)`
- `SessionManager.unlockVaultWithPassword(...)` / `unlockVaultWithBiometric(...)`
- `SessionManager.markLocked()` / `markUnlocked()` 作为授权来源
- `SecondarySessionManager.isUnlocked`
- `SecondarySessionManager.markAuthenticated(...)`
- IME 的 `ACTION_IME_BIOMETRIC_RESULT` 广播结果

说明：`SessionManager.getAutoLockTimeout()` 仍可作为**策略输入**（KDX-04-D 已如此使用），但它只决定超时长度，不证明会话存在，也不得用来恢复会话。

### 5.2 建议的隔离方式

- `ActiveVaultRuntime` 不读取上述状态；IME 的新读取路径只检查租约响应码。
- 迁移期允许旧 Room 页面继续使用旧会话，但 IME 的新 KDBX 面板必须显示独立的“已授权/需要解锁”状态。
- 增加负向测试：把 `SessionManager`/`SecondarySessionManager` 置为 unlocked，仍然无法 `requestLease`、无法获得 grant、无法读取 KDBX。
- 禁止用 `SecurityManager` 的解密能力把 Room 中的旧密文“转换”为新授权成功。

---

## 6. IME 最小读取面、缓存生命周期与失败关闭

### 6.1 分面板最小读取面

| 面板 | 当前数据 | 建议新读取面 | 备注 |
| --- | --- | --- | --- |
| PASSWORDS | 密码条目列表、搜索、详情、自定义字段 | `list`/`search` 元数据；用户选择后 `detail` 仅取所需字段 | 现有 `detail` 一次性返回密码/备注/自定义字段；建议增加字段投影 `[待确认]` |
| AUTHENTICATORS (OTP) | Room `SecureItem(TOTP)` + `TotpGenerator` 在 `:ime` 生成 | **建议主进程生成 OTP 并只返回 code + 剩余秒数**；或提供受限 secret 读取 `[待确认]` | 当前 IPC 无 OTP 面，是明确缺口 |
| DOCUMENTS（卡包/证件/账单地址） | Room `SecureItem` + 嵌入式条目 | 按用户选择的单个条目、单个字段读取 | 当前 IPC 只覆盖 KDBX 条目，不含 SecureItem |
| GENERATOR | 本地生成，不读库 | 无需租约 | 保持现状 |
| KEYBOARD | 无库数据 | 无需租约 | 保持现状 |

约束：

- 列表只返回元数据；密码、备注、自定义字段值不进入列表缓存。
- 详情只在用户明确选择/填充时请求；填充完成后不保留秘密。
- 不允许把整个 KDBX 或整库条目批量拉入 `:ime`。
- 自定义字段仅在用户打开字段选择时按需读取，不做后台预取。

### 6.2 缓存生命周期

当前 `vaultSourceCache` / `totpSourceCache` / `cardWalletSourceCache` 是进程内长生命周期缓存（`MonicaInputMethodService.kt:106-108`、`761-782`）。迁移后建议：

| 数据 | 生命周期 | 清理触发 |
| --- | --- | --- |
| 条目元数据 | 仅在有活动租约且输入视图可见时 | 租约 `complete`/`cancel`/过期、面板关闭、输入结束、屏幕熄灭、Binder 断开、主进程死亡 |
| 条目秘密 | 单次填充事务 | 填充完成/失败立即丢弃；不跨面板、不跨输入框 |
| OTP code | 当前时间步 | 过期、面板关闭、屏幕熄灭 |
| 卡包字段 | 单次填充事务 | 同上 |
| 数据库选项 | 会话/租约内 | 租约结束、源变更、主进程锁定 |

补充规则：

- 租约 TTL 最长 60 秒；IME 不得在租约过期后继续展示旧数据。
- `invalidateVaultSourceCache()` 应在上述所有失败路径调用；`vaultGeneration` 继续用于阻止旧刷新结果回写。
- 不在磁盘、DataStore、Room 或日志中持久化秘密。
- `[待确认]` Kotlin `String` 无法可靠零化；是否需要在关键字段使用 `CharArray`/`ByteArray` 并在用后清零。

### 6.3 屏幕熄灭与敏感 UI

- `:ime` 注册 `ACTION_SCREEN_OFF`（非导出接收器）；收到后立即：
  1. 清空所有租约与缓存；
  2. 关闭密码/OTP/卡包面板，回到键盘或锁定态；
  3. 丢弃正在进行的刷新与自定义字段任务；
  4. 不自动重新解锁。
- `ACTION_SCREEN_ON`/`ACTION_USER_PRESENT` 只恢复输入法 UI，不恢复数据，不自动发起解锁。
- 若系统不支持可靠广播，仍必须在下次读取时校验租约并失败关闭。

### 6.4 主进程死亡、Binder 断开与 `onNullBinding`

- `ServiceConnection.onServiceDisconnected` / `onBindingDied` / `onNullBinding` 均视为授权丢失：
  - 清空租约、缓存与当前详情；
  - 关闭敏感面板；
  - 显示“需要解锁”；
  - 不重绑后自动重试读取，不缓存上一次成功结果。
- 主进程被系统杀死而 `:ime` 存活时，IME 不得把旧数据继续展示；下次用户操作必须重新解锁。
- `complete`/`cancel` 在断开时尽力而为；失败不阻塞 UI，但绝不能因此认为租约仍有效。

### 6.5 绝不把 Room 回退当作成功

- 新 IME KDBX 面板的所有成功状态必须来自 `CODE_OK` 的租约响应。
- 任何 `LOCKED`/`EXPIRED`/`CALLER_REJECTED`/`UNKNOWN_LEASE`/`LIFECYCLE_UNAVAILABLE`/绑定失败都不得触发 Room 读取来“兜底”。
- 旧 Room 数据仅保留给明确的旧功能/迁移预览；不得混入新面板，也不得用其存在证明授权有效。
- 日志与错误文案不得包含条目内容、路径、密码或 grant/lease 句柄。

---

## 7. 测试计划与退出标准

### 7.1 JVM（可在无设备环境执行）

1. 旧 `SessionManager`/`SecondarySessionManager` 置为 unlocked 时，`issueGrant` 仍返回 `null`，`requestLease` 仍失败。
2. broker 状态机：requestId 一次性、超时、取消、错误调用者、错误 purpose、重复回调。
3. grant：一次性、PID 绑定、TTL、错误调用者不消耗、主任务移除/锁屏清空（已有部分覆盖）。
4. 缓存失效：租约结束、屏幕熄灭信号、源变更、Binder 断开均清空；旧 generation 的回写被拒绝。
5. 读取面：列表不含秘密；详情字段投影（若采纳）；超出上限返回 `PAYLOAD_TOO_LARGE`。

### 7.2 设备（真实进程与真实系统信号）

| 场景 | 期望 |
| --- | --- |
| 用户在 IME 点击解锁 → 主进程 Activity → 生物识别/密码 → 回调 | 获得租约；列表/搜索/详情正确；秘密仅出现在详情 |
| 用户取消/验证失败 | 无 grant；IME 保持锁定；无 Room 兜底 |
| 错误 purpose / 伪造 PID / 重放 grant | 拒绝；不泄露数据 |
| 真实最近任务滑除主进程 | 会话与租约撤销；IME 收到失效；不自动恢复（本轮已在主进程侧实测通过） |
| 真实 `KEYCODE_SLEEP`/亮屏 | 会话撤销；亮屏不恢复；IME 清空缓存 |
| 主进程进程死亡、`:ime` 存活 | IME fail-closed；重绑后需重新解锁 |
| `:ime` 进程死亡、重启 | 新 PID；旧 grant/租约失效；可重新申请 |
| `onNullBinding` / 服务不可用 | 不读取、不显示旧数据 |
| 屏幕熄灭时面板可见 | 面板关闭、缓存清空、租约撤销 |
| 配置变更/旋转（主进程解锁 UI） | 不重复签发 grant；不绕过用户在场 |
| 敏感字段输入框 | 不在列表泄露密码；填充后不保留秘密 |

### 7.3 退出标准

必须同时满足：

1. 所有正向流程由真实 `:ime` 进程与真实主进程完成，不使用调试客户端代替。
2. 所有负向用例 fail-closed，且有设备日志/状态证据。
3. 列表响应不含密码/备注/自定义字段；日志与异常不含秘密。
4. 主任务移除、屏幕熄灭、主进程死亡、Binder 断开后 IME 不再显示任何旧数据。
5. 旧 `SessionManager`/`SecondarySessionManager` 状态无法产生新授权。
6. 测试不依赖真实用户密码/密钥/KDBX；仅使用 KDX-02 虚构夹具。

### 7.4 明确不能计入验收的项

- 仅编译通过、仅字符串存在、仅 UI 截图。
- 使用 `Kdx04cClientService`、测试 provider、直接 `ActiveVaultRuntime` 调用代替真实 IME。
- 用 `am force-stop` 或 `am stack remove` 的 destroy timeout 代替真实最近任务滑除的生命周期证据（两者语义不同）。
- 在正式开库入口缺失时声称“端到端完成”。

---

## 8. 本轮未执行与限制

- 未修改任何生产 IME、Manifest、SessionManager、Room、共享 DAO、Gradle 或 FeatureFlags。
- 未实现 broker、主进程解锁 Activity、OTP/卡包读取面、字段投影或缓存迁移。
- 未用测试通道伪造 IME 租约消费。
- 正式开库入口、用户在场交付通道与读取面仍是硬前置；KDX-04 父任务保持“进行中”，G1 不判定通过。

---

## 9. 开放问题（请用户裁决，本文件不选择最终模型）

1. **解锁 UI 归属**：始终放主进程，还是允许 `:ime` 本地完成生物识别后仅把“用户已在本机验证”的结果交给主进程？后者会扩大 `:ime` 的信任面，且难以证明用户意图。
2. **OTP 处理**：主进程生成 code（不导出 secret）还是向 `:ime` 提供受限 secret 读取？前者更安全但需要新 IPC/时序设计。
3. **卡包/证件**：是否在 KDX-04-E 一并迁移，还是先只迁移 PASSWORDS，AUTHENTICATORS/DOCUMENTS 留到 KDX-05？
4. **字段投影**：是否为 `detail` 增加字段掩码，还是新增 `detailPassword`/`detailCustomFields` 等专用事务？这会改变 IPC 契约，需要单独评审。
5. **缓存时长**：元数据缓存是否允许在租约内跨面板复用，还是每次面板切换都重新请求？建议允许租约内复用，但需确认性能与风险取舍。
6. **零化策略**：Kotlin `String` 的不可变性使零化不可靠；是否需要将密码/OTP 改为 `CharArray`/`ByteArray` 并承担额外复杂度？
7. **敏感输入场景**：当目标输入框是密码框时，是否仍显示标题/用户名列表？是否禁止 OTP 自动填充？
8. **多库/多来源**：IME 选择数据库作用域时，是否允许在同一租约内跨来源读取？现有 authority 已绑定源修订，跨源需要新会话或明确拒绝。
9. **解锁请求有效期与频率**：60 秒是否合适？是否需要限制单位时间内的解锁请求次数以防 UI 滥用？
10. **旧 Room 内容的过渡**：迁移期 IME 是否继续展示旧 Room 条目？若展示，如何避免用户误以为它们也受新授权保护？

---

## 10. 附：本轮已获得的设备依据（供迁移验收参考）

KDX-04-E 的真实生命周期验收已确认（详见本轮报告）：

- 真实最近任务滑除会触发 `MainActivity.onDestroy`，`finishing=true`、`changingConfig=false`，生产钩子撤销会话与全部租约；重新前台不恢复。
- 0 分钟超时在最后一个 Activity 停止时立即撤销；1 分钟超时在约 60.2 秒边界失效，且新租约请求失败；负超时后台不失效。
- 真实 `KEYCODE_SLEEP`/亮屏、跨进程列表/搜索/详情、grant 一次性与 purpose 绑定、客户端进程死亡清理均回归通过。

这些结果只证明主进程生命周期与 IPC 基线，不代表 IME 已完成迁移；IME 迁移仍需正式开库入口与用户在场交付通道的单独授权。
