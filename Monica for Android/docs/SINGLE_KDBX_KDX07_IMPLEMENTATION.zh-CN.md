# 单 KDBX：KDX-07-B 首次启动、开库/创建、单库首页与换库

状态：**KDX-07-B 已实现并完成 JVM 与模拟器验证，等待 KDX-07 父任务收口**。KDX-07 仍为 `进行中`；T01–T05 均**未完整覆盖**，不能据此宣称通过；G1 仍**不可判定通过**。

日期：2026-10-22。分支：`no-bitwarden`。基线：`e492dc4a`（开始前 `git status --short` 无输出）。设备：`emulator-5556`（`sdk_gphone16k_x86_64`、API 37、Android 17、x86_64）。所有设备结论仅代表模拟器验证，不代表真机通过。

## 1. 范围与决策

### 1.1 本切片做什么

- 首次启动（无库）提供“打开现有 KDBX / 创建新 KDBX”，不要求先设置应用主密码。
- 复用既有 SAF 文件选择、外部库登记、URI 权限持久化、记住密钥文件与创建流程；凭据只来自本次显式输入。
- 成功解锁后直达现有首页；密码页绑定 KDX-06 的活动库读写面板。
- 显式换库：先锁定并清空旧会话/租约/授权，再选择新库；新库打开失败或取消保持锁定。
- 外部 `content://` 来源保持只读：显示“Read-only source”，新增/编辑/删除入口不渲染。
- 单库首页隐藏多库聚合、多存储目标、Bitwarden/MDBX/附近同步/KeePass 远程同步入口（本切片只接线单库启动页，不修改既有入口短路）。
- 锁定、后台超时、进程重启、失权沿用 KDX-04 语义，未修改。

### 1.2 明确不做什么

- KDX-08 的 OTP/笔记/卡包/证件/Passkey/Steam/附件内容类型。
- Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags` 修改。
- 锁定/租约/授权语义修改（本切片新增的两处边界见 1.3，均已单独授权）。
- Bitwarden/MDBX/附近同步/KeePass 远程同步。
- 新密码学依赖、KDBX 格式变化、旧行删除/清空/迁移/覆盖。
- Release/R8 与推送。

### 1.3 三个实现决策（均经用户确认）

1. **Vault-first 入口**：未认证冷启动落在 `active_vault_start`，而非应用主密码页。`MainAppLockPolicy` 新增一条判定：只要存在**活动 KDX 会话**，即允许进入 Main（`reason = "active_vault_session"`）。应用主密码仍保留给旧加密数据，启动页提供“Use app master password”入口。KDX 会话本身仍由 KDX-04 的锁屏/后台超时/任务移除/过期规则撤销，不恢复任何旧状态。
2. **内存会话凭据**：既有 KDX-06-B 写入器通过 `KeePassKdbxService` 重新解码源文件，原本只认登记行的 `encryptedPassword`。单库流程不持久化数据库密码，因此 `ActiveVaultRuntime` 保留本次开库尝试的凭据（仅主进程内存），经 `sessionCredentialOverride()` 交给写入器；`KdbxWriteRequest` 新增 `passwordOverride`/`keyFileBytesOverride`，`loadDatabase` 用其构建候选凭据。该凭据在 open 开始、开库失败、租约终态、rebase 失败、lock、主任务移除、锁屏时全部清空，进程重启后不存在。
3. **权限修复不依赖已存密码**：既有 `reauthorizeExternalDatabase` 会用登记行密码重新校验文件，单库流程没有该密码。新增 `reauthorizeExternalSource`：只重新获取持久化 URI 权限并确认可读，随后由下一次显式解锁输入密码。既有方法未改动。

### 1.4 实现中发现并修复的竞态

提交写入后，`ActiveVaultPasswordWriteService` 会调用 `leaseStatus`，源修订已变化使授权层记录 `SourceChanged`，`hasActiveSession()` 随之为 false。若此时再按“会话存活”判定是否交出内存凭据，读回校验必然失败（`DurableNeedsRecovery` / `committed-snapshot-unavailable`），界面进入 Locked。修复：凭据门槛改为“会话句柄仍存在”（`session != null`），而不是“会话存活”；写入入口本身仍要求 `hasActiveSession()` 才能取得租约，因此不构成授权旁路。修复后提交、读回、rebase 与列表刷新全部成功。

## 2. 状态机

`ActiveVaultStartCoordinator`（`ActiveVaultStart.kt`）：

| 状态 | 含义 | 动作 |
| --- | --- | --- |
| `NoVault` | 无登记库 | 打开现有 / 创建新库 |
| `Ready` | 已选中库、未解锁 | 解锁、选密钥文件、换库、打开其他文件、新建 |
| `Opening` | 一次显式开库进行中 | 取消（取消后强制 lock） |
| `OpenFailed` | 开库失败（凭据/损坏/锁定等） | 重试、换库、打开其他文件 |
| `Unavailable` | URI 权限失效或源文件不可用 | 重新选择文件、重试、换库 |
| `Opened` | 一次性导航信号 | 消费后回到 `Ready` |

不变量：

- 换库（`switchTo`）先 `environment.lock()` 再选择新库；失败或取消不回退旧会话。
- 迟到结果：`generation` 令牌不匹配时丢弃结果并无条件 `lock()`。
- 状态对象只含登记元数据（id/名称/只读/是否需密钥文件/来源可用性），不含密码、条目或列表。

## 3. 文件

新增：

- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStart.kt`（状态机与状态类型）
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStartBridge.kt`（登记行 → 启动状态、显式凭据构建、换库锁定）
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStartViewModel.kt`
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultStartScreen.kt`（Compose 启动页与打开/创建/换库对话框）
- `app/src/test/java/takagi/ru/monica/keepass/kdx07/`（3 个测试类 + 夹具）
- 本文件

修改：

- `ActiveVaultRuntime.kt`：会话凭据持有与 `sessionCredentialOverride()`、`activeSessionReadOnly()`；rebase 失败分类日志。
- `ActiveVaultHomeRead.kt`：`Active` 状态新增 `readOnly`；协调器新增只读提供者。
- `ActiveVaultPasswordPane.kt`：只读徽标、只读时隐藏新增/编辑/删除、换库入口。
- `ActiveVaultPasswordWriteBridge.kt`：写入与读回使用会话凭据。
- `KdbxWriteTransaction.kt`、`KeePassKdbxService.kt`：可选的凭据覆盖参数（默认 null，其他调用方行为不变）。
- `MainActivity.kt`：`active_vault_start` 目的地、vault-first 冷启动与重定向、`onSwitchVault`。
- `MainAppLockPolicy.kt`：`active_vault_session` 判定。
- `Screens.kt`、`SimpleMainScreen.kt`、`PasswordTabPane.kt`：路由与换库回调。
- `LocalKeePassViewModel.kt`：`createDatabase`/`importExternalDatabase` 新增 `persistCredential`、`requireWritePermission`、`onResult`（默认值保持旧行为）；新增 `reauthorizeExternalSource`。
- `values/strings.xml`、`values-zh-rCN/strings.xml`：KDX-07 文案。

未修改：Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags`、Gradle、既有锁定/租约/授权规则、Bitwarden/MDBX/附近同步/KeePass 远程同步代码。

## 4. JVM 用例

```bash
./gradlew :app:testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx07.*' --console=plain
# BUILD SUCCESSFUL；28 个用例，failures=0 errors=0 skipped=0
```

- `ActiveVaultStartCoordinatorTest`（15）：无库；刷新只选不开；成功开库发布活动首页并消费信号；错误口令失败关闭；显式取消不发布会话；取消进行中的开库会撤销迟到会话；凭据构建失败不调用授权；权限失效阻断且不发起开库；源不可用；换库锁定并作废旧租约；换库后失败保持旧会话不可用；只读可开但写入被拒且源字节不变；迟到失败上报撤销已发布会话；状态对象不含凭据；重置回无库。
- `ActiveVaultStartIsolationTest`（8）：成功/失败开库不改变预置的 Room 风格文件与偏好；启动模块无 Room/DAO/偏好/DataStore/ContentResolver/`encryptedPassword` 依赖；桥接只复用 `openRegisteredDatabase` 与 `forPassword`，无生物识别/已存密码/开发者 bypass；启动页无 `forStoredSecret`/`rememberSaveable`；只读面板隐藏写入口；启动页不出现 Bitwarden/MDBX/附近同步/远程同步/StorageTarget/vaultOverview；状态只含登记元数据；应用主密码闸门只在活动 KDX 会话时放行且仅一处判定。
- `ActiveVaultSessionCredentialGuardTest`（5）：凭据只在 Opened 分支赋值；至少 6 处清空（open 开始、租约终态、rebase 失败、lock、主任务移除、锁屏）；写入请求新增覆盖字段且默认仍用登记行凭据；写桥只从 `sessionCredentialOverride()` 取凭据；启动页不持久化凭据。

回归：

```bash
./gradlew :app:testDebugUnitTest \
  --tests 'takagi.ru.monica.keepass.kdx04.*' \
  --tests 'takagi.ru.monica.keepass.kdx05a.*' \
  --tests 'takagi.ru.monica.keepass.kdx05b.*' \
  --tests 'takagi.ru.monica.keepass.kdx06a.*' \
  --tests 'takagi.ru.monica.keepass.kdx06b.*' \
  --tests 'takagi.ru.monica.keepass.kdx07.*' \
  --tests 'takagi.ru.monica.security.lock.MainAppStartupSettingsTest' --console=plain
# BUILD SUCCESSFUL；180 个用例，failures=0 errors=0 skipped=0
```

构建：

```bash
./gradlew :app:compileDebugKotlin --console=plain          # BUILD SUCCESSFUL
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --console=plain  # BUILD SUCCESSFUL
```

## 5. 模拟器验证

安装 APK：

- `app/build/outputs/apk/debug/Monica-Android-arm64-v8a-1.0.320-26102212-32.APK`
- SHA-256 `a597682e782c066f87694c0372213507f75460ad0fb96deb90f3893cb6947539`

设备已有早前 KDX-04 验证遗留的应用主密码；本切片按 1.3 决策 1 以活动 KDX 会话进入首页，未猜测、未 `pm clear`、未绕过应用主密码输入（“Use app master password”入口保持可用但未使用）。

逐项结果：

| 场景 | 结果 | 证据 |
| --- | --- | --- |
| 全新启动无库页 | 冷启动直接显示“No KeePass database yet / Open existing KDBX / Create new KDBX”，无应用主密码页 | `docs/verification/kdx07-20261022/01-no-vault.xml` |
| 创建新库 | 名称 + 密码 + 确认；创建内部 `files/keepass/kdx07demo2.kdbx`（1165 B）后直接进入活动库首页 | `08-home-after-create.xml` |
| 打开现有库（外部） | SAF 选择 Download 下的虚构 KDBX，登记为外部来源，输入口令后进入首页 | `15-read-only-list.xml` |
| 解锁直达首页 | “Active vault” + 条目列表 + 密码页读写面板；未出现应用主密码页 | `11-home-unlocked.xml`、`12-after-save.xml` |
| 密码页可读写 | 新增条目 `KDX07_UI_ENTRY` 保存成功，详情显示用户名与掩码密码；写入经 KDBX 提交、读回与 rebase | `12-after-save.xml` |
| 错误口令 | 显示“Wrong password or key file.”与“Try again”，不发布会话、无旧内容 | `02-wrong-password.xml` |
| 取消 | SAF 取消选择保持原状态；进行中开库的取消由 JVM 用例覆盖 | `19-permission-lost.xml`（取消重选后仍为失败态） |
| 只读 | 外部来源显示“Read-only source”，无“Add password”，详情无编辑/删除 | `15-read-only-list.xml`、`16-read-only-detail.xml`、`21-read-only-home.xml` |
| 权限失效 | 删除源文件后切回该库显示“File permission lost”+说明+“Re-select file”，不显示旧列表 | `19-permission-lost.xml` |
| 权限修复 | 重新选择文件后回到可解锁状态，输入口令后再次进入只读首页 | `20-permission-repaired.xml` |
| 显式换库 | 从活动库或只读首页点“Switch database”先锁定并回到启动页；旧条目全部消失，新库要求重新输入口令 | `17-switch-locked-start.xml`、`18-switch-picker.xml` |
| 锁定 | “Vault locked / Content has been cleared.”，“Back”回到启动页 | `13-locked.xml` |
| force-stop 重启 | 冷启动回到启动页，`KDX07_UI_ENTRY` 出现次数 0 | `14-restart.xml`、`22-final-coldstart.xml` |
| FATAL | `logcat` 中 `FATAL EXCEPTION` 计数 0 | `androidruntime.txt` |

截图：应用窗口设置 `FLAG_SECURE`，`screencap` 为黑屏；按项目规则不作为视觉证据，未提交 PNG；UI 语义树与 logcat 为准。

证据目录：`docs/verification/kdx07-20261022/`（16 份 uiautomator XML 与 `androidruntime.txt`；PNG 因 `FLAG_SECURE` 与仓库忽略策略不作为提交内容）。

## 6. T01–T05 覆盖状态

| 编号 | 状态 | 已覆盖 | 缺口 |
| --- | --- | --- | --- |
| T01 | 部分通过 | 首次启动无库、打开现有、创建新库、密码凭据、无应用主密码直达首页（JVM + 设备） | 密钥文件与“密码+密钥文件”组合未在设备驱动；仅密钥文件凭据未设备验证 |
| T02 | 部分通过 | 错误口令、取消、权限失效、权限修复、不切换其他库（JVM + 设备） | 损坏 KDBX 仅 JVM 状态映射，未设备驱动 |
| T03 | 部分通过 | 活动库首页、列表、详情只显示活动库内容（设备）；旧行/跨库身份拒绝（JVM） | 分类、收藏/归档、完整搜索、原生浏览未接入本切片 |
| T04 | 部分通过 | 显式换库先锁定、失败/取消不恢复旧会话、旧租约失效、旧文件不删除（JVM + 设备） | 换库与“在途提交”并发未做设备故障注入；依赖 KDX-06-B 的 `bridgeLock` |
| T05 | 部分通过 | 只读浏览/详情可用、写入口不渲染、授权层写入被拒且源不变（JVM + 设备） | 导入/自动保存/源恢复的只读拒绝仅模块级 JVM；未覆盖附件与特殊内容 |

## 7. 剩余风险

- **应用主密码闸门语义变化**：存在活动 KDX 会话时允许进入 Main，旧 Room 数据页面可能在应用 MDK 未解锁时呈现空/锁定状态；需在 KDX-17/18 做旧数据页面的设备回归。
- **内存会话凭据**：KDBX 密码以 `String` 形式随会话存活于主进程内存，无法可靠擦除；密钥文件字节每次写入按需读取，未做显式清零。与 KDX-04 已接受的内存态条目一致，但应纳入 KDX-17 审计。
- **凭据门槛为会话句柄**：`sessionCredentialOverride()` 在 `SourceChanged` 失效后仍可交出凭据，依赖写入入口先校验 `hasActiveSession()` 取得租约；若未来新增直接调用写入端口的路径，需要重新评估。
- **权限失效与文件删除不可区分**：两者都表现为 `MISSING`，界面统一显示“File permission lost”。文案已说明“无法读取”，但未区分删除。
- **既有 `reauthorizeExternalDatabase` 仍要求已存密码**：KeePass 管理页对单库模式登记的库做“修复权限”时仍会失败；本切片只让启动页走新方法，管理页未改。
- **重复条目**：诊断期间多次提交在测试库留下重复的 `KDX07_UI_ENTRY`，属测试数据，不影响结论。
- 未覆盖：Release/R8、真机、分屏/大字体、TalkBack、旋转重建、密钥文件设备流程、换库与提交并发的设备故障注入。

## 8. 工作区与提交

- 新增：上述 4 个生产文件、3 个测试类与夹具、本文件、`docs/verification/kdx07-20261022/`。
- 修改：`ActiveVaultRuntime.kt`、`ActiveVaultAccess.kt`、`ActiveVaultHomeRead.kt`、`ActiveVaultPasswordPane.kt`、`ActiveVaultPasswordWriteBridge.kt`、`KdbxWriteTransaction.kt`、`KeePassKdbxService.kt`、`MainActivity.kt`、`MainAppLockPolicy.kt`、`Screens.kt`、`SimpleMainScreen.kt`、`PasswordTabPane.kt`、`LocalKeePassViewModel.kt`、中英文字符串、tracker。
- 未修改：Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags`、Gradle、既有锁定/租约/授权规则。
- 提交：`feat(keepass): ...` 与 `docs(keepass): ...` 本地提交；未推送。
- 全部测试夹具为虚构 KDBX 与测试口令；设备证据不含真实用户秘密。
