# KDX-09 自动填充接入活动库实现记录

日期：2026-10-23。分支：`no-bitwarden`。基线：`1847b6d4`（KDX-08-B 已提交，开始前 `git status --short` 无输出）。设备：`emulator-5556`（`sdk_gphone16k_x86_64`、Android 17 / API 37、x86_64）。所有设备结论仅代表模拟器 Debug 验证，不代表真机、Release/R8 或真实用户库通过。设备操作只使用虚构口令与本地虚构 KDBX（`kdx09-demo`、`kdx09_ro`），未使用真实密码、密钥或真实用户库。

## 1. 范围与结论

本切片把自动填充的候选发现、条目选择、认证、`FillResponse` 最终发布和保存路径全部绑定到活动 KDBX 与当前请求：

- 候选只来自活动库的请求范围租约（`ActiveVaultPurpose.AUTOFILL`），列表与搜索只含元数据，不读取 Room 业务条目。
- 密码只在用户显式选择并完成认证后，由主进程按需读取一次；凭据进入数据集前再次校验租约、锁定代次、数据库/来源与源修订。
- 锁定、换库、源修订变化、请求超时、同范围新请求、进程重启、熄屏都会使旧请求失效；过期结果失败关闭，不回退旧投影。
- 保存只经 KDX-06-B 唯一写入器与类型化草稿；只读来源在写端口前拒绝；提交后读回/rebind 与失败分类保持 KDX-06-B 语义。
- 写入身份只接受已提交 KDBX 的原生 UUID；旧数字 ID、`room:`/`local:` 别名与嵌入式子键都不是可写身份。
- 包名/主机匹配、严格模式、子域/根域、字段屏蔽与保存策略保持既有规则，未放宽来源校验。

结论：KDX-09 实现与 JVM 验证完成，模拟器 Debug 验收覆盖真实请求、候选、填充、保存、锁定失效、认证取消与只读库保存拒绝；由于模拟器已有未知的应用主密码且无法注入指纹，认证成功路径未能在设备上驱动。KDX-09 在跟踪表中置为 `进行中`，不宣称 T05、T09–T11 或 G1 通过。

## 2. 核心决策

### 2.1 请求范围与仅元数据候选

`MonicaAutofillServiceNg.onFillRequest` 不再调用 `passwordRepository.getAllPasswordEntries()` 或任何 Room 业务列表，而是：

1. 从 `ActiveVaultRuntime.currentSessionSnapshot()` 取得当前活动库会话。
2. 通过 `ActiveVaultRuntime.requestScopedLease(..., purpose = AUTOFILL, caller = monica-autofill)` 建立请求范围租约，并校验租约的 `sessionId/databaseId/sourceId/sourceRevision` 与会话一致。
3. 经 `ActiveVaultRuntime.list(lease)` 与 `ActiveVaultContentIndexBuilder` 构建索引，只保留 `PASSWORD` 主条目（`subKey == null`）。
4. 生成 `ActiveVaultAutofillCandidate`：`identity/databaseId/nativeUuid/title/userNameHint/website/groupPath/typeLabel/availability`。模型中没有密码、OTP secret、卡号、CVV 或地址字段。

候选匹配由 `ActiveVaultAutofillMatcher` 完成，规则与既有 `BitwardenLikeAutofillMatcherNg` 对齐：严格模式只接受精确包名、精确域、子域、根域或应用标题；子域/根域开关沿用设置；非严格模式才允许启发式回退。无匹配时不回退 Room、旧投影或其他数据库。

没有可读活动库（锁定、无会话、租约失败）时直接跳过填充并记录 `Skip fill request: no readable active vault {failure=...}`，不发布空候选以外的任何旧数据。结构化钱包/卡包请求不属于 KDX-09，服务在边界处失败关闭。

### 2.2 选择、认证与按需读取

- `ActiveVaultAutofillResponseBuilder` 生成的认证 `Dataset` 字段值全部为 `null`；菜单展示只含标题与用户名提示。选择条目时 `PendingIntent` 只携带请求 token 与该候选的原生身份，不携带用户名或密码。
- 本次请求的 `AutofillId` 与字段提示保存在进程内 `ActiveVaultAutofillTargets`，以 token 为键，不进入 Intent、`SavedState` 或持久化存储。
- `AutofillUnlockActivity` 重新校验 token/identity，然后按 `settings.autofillAuthRequired` 与 `DeveloperVerificationPolicy` 决定是否要求身份验证；验证方式复用既有生物识别/主密码门禁，并按包名/网站范围复用“保持解锁”授权（`autofillKeepUnlocked`），授权不放开主应用会话。
  - **会话例外（d857ccf3d）**：打开活动库本身（含自动填充路径的 `ActiveVaultRuntime.open`）会抬升 `SessionManager` 共享会话，使 TOTP 与安全条目投影在共享会话下可写。KDX-04C 的“发放租约不得 markUnlocked”约束针对的是发放 IPC 租约，不是打开活动库；熄屏、任务移除与用户主动锁定会同步落下该标志。
- 认证通过后 `markAuthenticated(token)`，再由 `AutofillSecretResolver.resolveForActiveVault` 调用 `resolveCredential`。该方法是唯一返回秘密的方法，要求：
  - token 仍在 TTL 内且未被消费；
  - 同范围没有更新请求将其取代；
  - 当前会话 `sessionId` 未变，`databaseId/sourceId` 未换库，`sourceRevision` 未变；
  - 租约仍有效；
  - 本 token 已完成认证；
  - 身份可解析、无子键、属于本库且在本请求候选集合内；
  - 读取详情后再次校验上述条件，期间发生锁定/换库/修订变化则丢弃。
- 生成结果数据集前调用 `finishCredentialPublication` 做最终校验；校验失败则丢弃已读凭据与响应。数据集只填充本请求捕获的目标，新建密码字段不填充。
- `AutofillPickerActivity` 只展示本请求候选并在选择后启动认证；`AutofillAuthenticationActivity` 仅为旧契约兼容入口，忽略旧版明文 extra，只转发 token 与身份。
- 取消路径记录 `Cancel active-vault autofill: <reason>`，不产生数据集。

### 2.3 失效、锁定与进程重启

进程内 `ActiveVaultAutofillSessionManager` 保存请求 token、租约、会话快照、范围键与候选：

- TTL 5 分钟；过期请求返回 `Expired`。
- 范围键为 `packageName|webDomain|fieldSignatureKey`；同范围新请求使旧请求 `Superseded`。
- 锁定、换库、源修订变化、租约完成/取消均在下一次校验时失败关闭。
- 进程重启后注册表为空，旧 token 只能是 `UnknownRequest`；不持久化任何 token、候选秘密或草稿。
- 熄屏广播清除请求、目标、保存提案与临时授权。
- 只有 `SessionManager.isUnlocked` 的真实锁定转换才清空自动填充状态。修复了一个服务重绑定竞态：服务在单次交互中可能被重新创建，`StateFlow` 的初始 `false` 曾被误判为锁定并清空刚登记的保存提案；现在使用 `drop(1)` 忽略初始值，只响应真实锁库转换。

保存侧 `ActiveVaultAutofillSaveCoordinator` 为每个提案快照 `sessionId/databaseId/sourceId/sourceRevision`，TTL 5 分钟、单次使用 token；锁定/换库/源修订变化分别返回 `Locked`/`SourceChanged` 并拒绝。

### 2.4 保存路径

1. `onSaveRequest` 在内存中生成 `AutofillSaveProposal`，密码不进入 Intent；服务只把单次 token 放进 `AutofillSaveTransparentActivity` 的 Intent。
2. 只读来源仍登记 token（带 `readOnly` 标志），以便确认页显式说明“只读、未保存”，而不是静默成功。
3. 确认页只展示标题、用户名、网站/包名；只读时禁用确认并显示 `autofill_save_read_only`。
4. `save()` 依次校验 token/TTL、会话快照、源修订、只读状态，然后申请租约并核对租约身份；只读在任何租约/写端口调用前拒绝。
5. 写入使用 `ActiveVaultPasswordDraft(title, userName, password, url, notes = "")`，经 `ActiveVaultPasswordWriteBridge.createForLease` 调用 KDX-06-B 的 `ActiveVaultPasswordWriteService`/KDBX mutation port；提交后执行 rebase 与读回校验。
6. 失败沿用 `ActiveVaultWriteIdentityFailure` 分类（`ReadOnly`、`Locked`、`SourceChanged`、`DurableNeedsRecovery` 等）；token 在写入结束或拒绝后立即移除，租约在 `finally` 中完成。
7. 日志只记录标题、包名、失败类型与 token 状态；`AutofillLogger` 继续脱敏密码、邮箱、手机号、证件号和长 token。`AutofillSaveProposal` 与候选/凭据模型的 `toString()` 不输出秘密。

### 2.5 保持不变的边界

- 未修改 Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags`（Bitwarden、MDBX、KeePass 远程同步、附近同步、密码关联笔记保持禁用）。
- 未删除、清空、迁移或覆盖旧 Room 行/密文/密钥；未恢复密码—独立笔记关联，未改动 `boundNoteId`。
- 未放宽屏蔽字段、保存策略或包名/域名来源校验；没有新增密码学依赖或 KDBX 格式变化。
- 未修改锁定/租约/授权语义；`AUTOFILL` 目的与请求范围租约沿用 KDX-04 契约。

## 3. 代码变更

新增：

- `app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillModels.kt`
- `app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillMatcher.kt`
- `app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillSessionManager.kt`
- `app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillResponseBuilder.kt`
- `app/src/main/java/takagi/ru/monica/autofill_ng/ActiveVaultAutofillSaveCoordinator.kt`
- `app/src/test/java/takagi/ru/monica/autofill_ng/kdx09/`（4 个测试类与夹具）

修改：

- `MonicaAutofillServiceNg.kt`：填充请求改走活动库请求范围租约；保存提案与 token；真实锁定转换处理；结构化请求失败关闭。
- `AutofillUnlockActivity.kt`、`AutofillPickerActivity.kt`、`AutofillAuthenticationActivity.kt`、`AutofillSecretResolver.kt`：token/身份绑定、认证后按需读取、发布前校验、取消日志。
- `AutofillSaveTransparentActivity.kt`、`AutofillSaveDecision.kt`：单 token 保存确认、只读显式拒绝、秘密脱敏。
- `ActiveVaultRuntime.kt`：新增只读会话快照 `currentSessionSnapshot()`，不改变授权判定。
- `ActiveVaultPasswordWriteBridge.kt`：新增 `createForLease` 与租约执行封装，供自动填充保存复用唯一写入器。
- 中英文字符串：保存确认标题、只读/锁定拒绝提示。
- 既有自动填充守卫测试与仪器测试同步到活动库契约。

## 4. 测试

### 4.1 JVM

新增 KDX-09 共 26 个用例：

- 候选与搜索：只含元数据、排除其他内容类型、搜索不匹配密码值、包名/主机规则保持。
- 请求与认证：填充前不可读凭据、锁定/换库/源修订/进程重启/新请求取代/超时/旧身份与子键拒绝、发布前锁定、发布复用同一有效租约。
- 保存：请求范围租约 + 唯一写入器 + 提交后读回、只读在端口前拒绝、锁定/换库拒绝、重启与超时、源修订变化、KDX-06-B 失败分类、读回不一致为需恢复、旧身份与类型不匹配在变更前拒绝。
- 隔离守卫：服务不引用 Room 业务列表、无秘密进入 Intent/SavedState/日志、屏蔽字段与保存来源策略仍接线、填充与保存均使用 `AUTOFILL` 目的与 KDBX 身份。

回归：KDX-04、KDX-05-A/B、KDX-06-A/B、KDX-07、KDX-08-A/B 与 `MainAppStartupSettingsTest` 一并运行，结果见第 6 节。

### 4.2 构建

`./gradlew compileDebugKotlin`、`assembleDebug`、`assembleDebugAndroidTest`，结果见第 6 节。

### 4.3 模拟器 Debug 验收

前置：虚构活动库 `kdx09-demo`（可写）与 `kdx09_ro`（外部 `content://` 只读副本），测试条目 `KDX09 Fixture Login` / `Monica Icon Fixture`（用户名 `employee-1042`），测试应用 `takagi.ru.monica.test` 的 `standard`/`change` 填充夹具。证据在 `docs/verification/kdx09-device/`：

| 步骤 | 结果 | 证据 |
| --- | --- | --- |
| 点击用户名字段 | 系统自动填充列表出现两个候选，只显示标题与 `employee-1042`，无密码/OTP/卡号 | `01-autofill-suggestion-metadata-only.xml/.png` |
| 选择候选 | 填充 `user=OK password=OK`，日志 `Returning authenticated active-vault dataset {filledTargets=4, databaseId=491}` | `02-fill-success.xml/.png` |
| 修改密码场景 | 列表仍为仅元数据候选 | `03-change-suggestion-metadata-only.xml` |
| 提交修改表单 | 系统出现 “Save password to Monica Autofill” 保存提示 | `04-framework-save-prompt.xml` |
| 确认保存 | 应用确认页显示 “Save to active vault / Monica Icon Fixture / employee-1042 / takagi.ru.monica.test”，Confirm/Cancel | `05-save-confirmation.xml/.png` |
| 保存提交 | KDBX 提交成功，列表出现新条目；日志 `[SAVE] Autofill save committed` | `06-save-success-list.xml/.png`、`/tmp/kdx09-save.log` 摘录 |
| 保存后读回 | 条目详情读回用户名 `employee-1042`、网站 `androidapp://takagi.ru.monica.test`、密码 `kdx09savedpass99` | `07-saved-entry-readback.xml` |
| 锁定后请求 | 锁定活动库后点击字段，无候选，日志 `Skip fill request: no readable active vault {failure=Locked}` | `08-locked-no-suggestion.xml/.log` |
| 认证门禁 | 开启“自动填充验证”后选择候选，出现 “Verify Identity / Use fingerprint or password / Master Password” | `09-auth-gate.xml/.png` |
| 取消认证 | 点击 Cancel，日志 `Authentication cancelled; returning to candidate list`；请求 token 保留，选择页返回候选列表可再次操作；夹具仍为 `user=EMPTY password=EMPTY` | `09-auth-gate-cancel.log/.xml/.png`、`09-auth-gate-cancel-fixture.xml/.png` |
| 只读库保存 | 外部 `content://` 只读库填充成功（`databaseId=492`），提交保存后确认页显示 “This vault is read-only. The credential was not saved.” 且 Confirm 禁用；日志 `[SAVE] Save proposal registered {pending=1, readOnly=true, databaseId=492}` | `10-readonly-save-blocked.xml/.png/.log` |
| 只读源字节 | 保存拒绝前后 `/sdcard/Download/kdx09_ro.kdbx` SHA-256 均为 `767443ca…61901a` | `10-readonly-source-sha256.txt` |
| 崩溃 | 应用进程 FATAL EXCEPTION=0；崩溃缓冲区只有模拟器厂商 `uwb-service` 的无关崩溃 | `00-environment.txt`、logcat |

## 5. 未完成与残余风险

- **认证成功未在设备驱动**：模拟器已存在未知的应用主密码（`autofillAuthRequired` 默认开启），且无法向模拟器注入指纹。设备证据覆盖验证门禁展示与取消，认证成功后的读取/发布由 JVM 用例覆盖。
- **认证取消证据的键盘遮挡**：验证门禁的 Cancel 按钮部分位于输入法区域下方，需点击按钮上缘；操作本身成功并已记录取消日志。
- **只读拒绝的服务端分支**：设备上只读确认页禁用 Confirm，因此设备证据是 UI 拒绝 + 提案带 `readOnly=true` + 源文件哈希不变；`save()` 在租约/端口前返回 `ReadOnly` 的分支由 JVM 用例覆盖。
- **保存语义**：当前自动填充保存经 KDX-06-B 创建路径新增条目，而不是更新已存在的同源条目；与既有产品行为一致但未在本切片改为去重/更新。
- **结构化内容**：钱包/银行卡等结构化自动填充请求在 KDX-09 边界失败关闭，不读取 Room 旧数据；留待后续切片。
- **内联建议/生成密码**：活动 KDBX 的匹配候选和手动选择数据集现均带 Android R+ 内联展示（认证后再释放凭据）；不提供生成密码建议。内联建议受请求规格与系统每次请求的建议数限制。
- **TOTP 后续动作**：认证并完成非 OTP 登录填充后，活动 KDBX 条目解析出的 TOTP 会复用通知/自动复制偏好路径；未配置 TOTP、关闭相应偏好或通知权限缺失时，不影响凭据填充。
- **设备覆盖**：未覆盖进程重启后的真实旧 token、源修订在真机并发下的时序、深度链接/WebView 域、真机与真实用户库。
- **Release/R8**：本切片未执行 Release/R8 构建与混淆后启动验证。
- **测试范围**：最终验证只运行本任务指定包与启动语义用例，不宣称全仓测试通过。

## 6. 验证结果

### 6.1 JVM 与构建

最终命令：

```bash
./gradlew compileDebugKotlin testDebugUnitTest \
  --tests "takagi.ru.monica.autofill_ng.kdx09.*" \
  --tests "takagi.ru.monica.keepass.kdx04.*" \
  --tests "takagi.ru.monica.keepass.kdx05a.*" \
  --tests "takagi.ru.monica.keepass.kdx05b.*" \
  --tests "takagi.ru.monica.keepass.kdx06a.*" \
  --tests "takagi.ru.monica.keepass.kdx06b.*" \
  --tests "takagi.ru.monica.keepass.kdx07.*" \
  --tests "takagi.ru.monica.keepass.kdx08a.*" \
  --tests "takagi.ru.monica.keepass.kdx08b.*" \
  --tests "takagi.ru.monica.security.lock.MainAppStartupSettingsTest" \
  assembleDebug assembleDebugAndroidTest --console=plain
```

结果：`BUILD SUCCESSFUL`，`compileDebugKotlin`、`assembleDebug`、`assembleDebugAndroidTest` 均通过。

| 套件 | 用例数 | failures | errors | skipped |
| --- | --- | --- | --- | --- |
| KDX-09（候选 3、隔离 5、请求 10、保存 8） | 26 | 0 | 0 | 0 |
| KDX-04 | 80 | 0 | 0 | 0 |
| KDX-05-A | 9 | 0 | 0 | 0 |
| KDX-05-B | 21 | 0 | 0 | 0 |
| KDX-06-A | 15 | 0 | 0 | 0 |
| KDX-06-B | 24 | 0 | 0 | 0 |
| KDX-07 | 28 | 0 | 0 | 0 |
| KDX-08-A | 29 | 0 | 0 | 0 |
| KDX-08-B | 26 | 0 | 0 | 0 |
| `MainAppStartupSettingsTest` | 3 | 0 | 0 | 0 |
| 合计（37 个测试类） | 261 | 0 | 0 | 0 |

产物：

- Debug APK：`app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102312-19.APK`，SHA-256 `8c0f09facc8b1ba21910ceb7beddfaf63290cba4620f9f28273f67bf4173a50b`。
- AndroidTest APK：`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`，SHA-256 `cde040b32204d40feca38f4ac132b4ae224593c318e8964d8113e70b9798579c`。
- 设备验收使用同一工作树先前构建的 `1.0.320-26102312-18`；最终 `-19` 为同源重建，未再执行设备安装。

### 6.2 设备

`emulator-5556`（`sdk_gphone16k_x86_64`、API 37、x86_64）完成第 4.3 节全部步骤；应用进程 FATAL EXCEPTION=0，崩溃缓冲区只有模拟器厂商 `uwb-service` 的无关崩溃。证据文件均位于 `docs/verification/kdx09-device/`。截图受应用安全窗口限制，部分页面以 uiautomator 语义树为主要证据。

## 7. 后续检查点

- 由用户另行授权 KDX-09 父任务收口评审或其他切片。
- 不得自动开始 KDX-10 及之后任务，不得修改 Room schema/共享 DAO/FeatureFlags，不得宣称 T05、T09–T11 或 G1 通过。
- 本轮未推送；提交为 `feat(keepass/autofill): ...` 与 `docs(keepass): ...` 两个本地提交。
