# 单 KDBX：KDX-08-A OTP 与独立笔记接入活动库

状态：**KDX-08-A 已实现，并通过 JVM 与 `emulator-5556` Debug 验证**。KDX-08 仍为 `进行中`；KDX-08-B（银行卡、证件、地址及其他类型）未开始；T03/T05 仅部分覆盖，**不得据此宣称通过**；G1 仍**不可判定通过**。

日期：2026-10-23。分支：`no-bitwarden`。基线：`e619a881`（开始前 `git status --short` 无输出）。设备：`emulator-5556`（`sdk_gphone16k_x86_64`、API 37、Android 17、x86_64）。所有设备结论仅代表模拟器验证，不代表真机通过。设备操作只使用虚构口令与本地虚构 KDBX，未使用真实用户密码、密钥或真实库。

## 1. 范围与决策

### 1.1 本切片做什么

- **OTP（TOTP）**：活动库列表、详情、仅元数据搜索、按需生成当前验证码；新建、编辑、删除。
  - 列表/搜索只包含标题、账号、分组、可用性；OTP secret 与当前验证码不进入列表、搜索索引、日志、SavedState 或持久化。
  - 验证码只在打开详情后由主进程内存按需生成，复用 `KeePassTotpCodec` 与 `TotpGenerator`。
  - HOTP 明确不可用：显示不可用状态，不伪造验证码；仍允许删除。
- **独立笔记**：列表、详情、仅元数据搜索、新建、编辑、删除；正文只在详情读取。
- **密码备注与 `boundNoteId`**：编辑密码其他字段时保留 Notes 与旧 `boundNoteId`；不恢复密码—独立笔记关联（`ENABLE_PASSWORD_BOUND_NOTES` 保持 `false`）。
- **嵌入式笔记**：通过 KDX-05-B 父/子身份（父 UUID + `#hex("embedded-note:note")`）只读展示；不写入、不编辑。
- **只读来源**：外部 `content://` 库显示 Read-only，隐藏新增/编辑/删除入口；授权层在进入写端口前拒绝任何写入。
- **失败关闭**：锁定、后台超时、进程重启、换库、源修订变化时清空列表/详情/编辑器，不读取 Room 或旧投影作为回退。

### 1.2 明确不做什么

- KDX-08-B 的银行卡、证件、地址及其他内容类型。
- Passkey、Steam、附件（KDX-11/12/13）。
- Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags` 修改。
- 锁定/租约/授权语义修改；不恢复密码—独立笔记关联；不清空 `boundNoteId`。
- 删除/清空/迁移/覆盖旧 Room 行、密文或密钥。
- 新密码学依赖、KDBX 格式变化、Bitwarden/MDBX/附近同步/KeePass 远程同步。
- Release/R8 与推送。

### 1.3 实现决策

1. **复用唯一写入器，不做并行写入路径**
   - `ActiveVaultPasswordDraft` 增加 `kind`（`PASSWORD`/`TOTP`/`NOTE`）与可选 `otp`；`ActiveVaultPasswordWriteService`、`ActiveVaultKdbxMutationPort`、提交后读回、rebase 与重试全部复用 KDX-06-B 路径。
   - 字段构造与校验集中到 `ActiveVaultContentFields`：密码沿用原有 5 个标准字段；OTP 写入标准字段、`MonicaItemType=TOTP`、OTP 字段与加密 JSON；笔记写入正文信封与 `MonicaItemType=NOTE`。
   - 写入身份仍只来自已提交 KDBX 的原生 UUID；`kdbx:` 前缀之外（正数、`room:`、`local:`）在端口之前拒绝。
2. **只读与可写判定**
   - OTP 草稿只允许 TOTP；解析到 HOTP 时 `ActiveVaultOtpProjection` 返回 `Hotp`，不生成验证码。
   - 外部只读库在 ViewModel 与写服务双重拒绝；测试确认拒绝发生在端口调用之前，源文件字节不变。
3. **列表与详情隔离**
   - `ActiveVaultContentIndexRow` 只含元数据；笔记正文不进入索引，搜索正文哨兵返回空。
   - 详情读取需要活动租约；锁定/修订变化后旧详情失效。
4. **嵌入式笔记只读**
   - 新增 `ActiveVaultEmbeddedContentReader`，按 KDX-05-B 关系映射取子项，校验关系后解码 `monica.content.wallet.note`；只在父项详情中展示，不提供写入入口。
5. **提交后读会话重建的并发门闩**
   - 现象：写入替换 KDBX 后、授权层 rebase 与读会话重建之间存在窗口；密码/OTP/笔记三个 ViewModel 的 2 秒轮询若在该窗口校验旧会话，会把库误判为 `SourceChanged` 并撤销会话。
   - 修复：新增 `ActiveVaultReadMutationGate`。写桥在取得租约后、整个提交与重建期间置位；轮询 `sync()` 在置位期间直接返回当前状态、不做重新校验；`afterCommittedWrite()`/`syncAfterWrite()` 绕过门闩完成重建/清空。真实外部修订变化仍由写入器与门闩结束后的首次校验发现。
   - 该门闩只影响提交期间的读校验时序，不改变锁定、租约或授权判定。
6. **OTP/笔记 ViewModel 使用独立 key**
   - 两个 `ActiveVaultContentReadViewModel` 原先共用默认 key，笔记页实际复用了 OTP 实例（切换到 Note 仍显示 OTP 详情）。
   - 修复为 `active_vault_content_otp` 与 `active_vault_content_note` 两个显式 key；隔离测试新增源码守卫。
7. **换库后重新解锁导航**
   - 从活动库锁定/换库返回启动页时，应用仍处于已认证状态；重新解锁成功后 `restoreAuthenticatedUiState()` 不再产生状态变化，页面停留在启动页。
   - 修复：`onVaultOpened` 在“已认证”时显式导航回 Main；冷启动仍由既有认证效果负责。仅改导航，不改授权判定。

### 1.4 身份、只读与失败关闭

- 列表/详情只来自活动会话；界面 key 为 `kdbx:<databaseId>:<nativeUuid>`，数字句柄只用于负值映射，正向旧 Room id 一律拒绝。
- 只读库的写入口不渲染，且 ViewModel/服务层在端口前拒绝。
- 锁定后内容清空；重新解锁需要显式密码；进程重启无旧内容；换库先锁定旧库。
- 未增加任何 Room 写入、旧投影回退或秘密持久化。

## 2. 文件

生产代码（新增）：

- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentFields.kt`：PASSWORD/TOTP/NOTE 字段构造、校验、正文与 OTP 数据解码、删除字段集合。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultOtpProjection.kt`：按需 TOTP 生成、HOTP/不可用判定、周期计算。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultEmbeddedContentReader.kt`：嵌入式笔记父/子关系读取。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentReadViewModel.kt`：OTP/笔记列表、搜索、详情、验证码节拍、编辑/删除状态机与提交后清理。
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultContentPane.kt`：复用现有主题的 OTP/笔记列表、详情、编辑器、删除确认与只读/锁定状态。

生产代码（修改）：

- `ActiveVaultWriteIdentity.kt`、`ActiveVaultPasswordWrite.kt`、`ActiveVaultPasswordWriteBridge.kt`：内容类型化草稿、字段校验、读回校验、按类型删除与提交后重建。
- `ActiveVaultHomeRead.kt`：内容类型行查询、详情视图、嵌入式笔记聚合、`ActiveVaultReadMutationGate` 与写入后重建入口。
- `ActiveVaultContentReadModel.kt`：`ActiveVaultContentDetail`/`ActiveVaultEmbeddedNoteView` 与嵌入式笔记读取委托。
- `ActiveVaultPanelProjection.kt`：抽取共享 `totpData`，IME 面板与新详情使用同一解析。
- `ActiveVaultPasswordPane.kt`、`ActiveVaultPasswordReadViewModel.kt`：详情携带只读嵌入式笔记。
- `KeePassNativeManagement.kt`：`updateEntryFields` 支持按字段名删除（用于清理旧 OTP 侧车字段）。
- `SimpleMainScreen.kt`：OTP/笔记 ViewModel、状态接线、两个渲染入口与显式 key；只在活动库非 Inactive 时接管 Auth/Note 页。
- `MainActivity.kt`：活动库重新解锁后的导航修复。
- `strings.xml` / `values-zh-rCN/strings.xml`：全部文案。

测试（新增）：

- `app/src/test/java/takagi/ru/monica/keepass/kdx08a/Kdx08aFixture.kt`
- `ActiveVaultContentReadTest.kt`（10）
- `ActiveVaultContentWriteTest.kt`（10）
- `ActiveVaultContentIsolationTest.kt`（5）
- `ActiveVaultReadMutationGateTest.kt`（2）
- `app/src/test/java/takagi/ru/monica/keepass/kdx05b/Kdx05bFixture.kt`：补 TOTP 分支。

## 3. 测试结果

### 3.1 JVM

- KDX-08-A：**27 个用例，0 failures / 0 errors / 0 skipped**
  - 读：列表/搜索仅元数据、笔记正文只在详情、OTP 按需生成、HOTP 不可用、嵌入式笔记、旧句柄拒绝、锁定/修订/换库失败关闭。
  - 写：笔记与 OTP 新建/修改/删除、旧 OTP 字段清理、HOTP 删除不生成码、只读拒绝且文件不变、锁定/修订失败关闭、类型不匹配与旧身份拒绝、`boundNoteId`/Notes 保留、暂时失败可重试、非法 secret 在端口前拒绝。
  - 隔离：生产文件无 Room/DAO/偏好/ContentResolver/写调用；无日志/打印/SavedState；不触碰 `boundNoteId`/`FeatureFlags`；OTP/笔记 ViewModel key 独立。
  - 门闩：提交期间轮询不锁库、重建后看到新内容；真实外部修订变化仍在门闩结束后失败关闭并撤销。
- KDX 回归：**100 个用例，0 failures / 0 errors / 0 skipped**
  - `kdx05a` 7、`kdx05b` 21、`kdx06a` 15、`kdx06b` 24、`kdx07` 28、`MainAppStartupSettingsTest` 3（按测试类汇总）。
- 命令：
  - `./gradlew compileDebugKotlin` 成功。
  - `./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx08a.*' ...` 成功（27）。
  - 上述 KDX-05/06/07 与启动语义过滤运行成功（100）。
  - `./gradlew assembleDebug assembleDebugAndroidTest` 成功。

### 3.2 设备（`emulator-5556`）

证据目录：`docs/verification/kdx08a-device/`。应用窗口启用 `FLAG_SECURE`，截图全黑，因此以 `uiautomator` 语义树为证据。

| 验收项 | 结果 | 证据 |
| --- | --- | --- |
| 冷启动 / force-stop 重启无旧内容 | 启动页只显示库选择与密码输入，未恢复列表/详情 | `restart-no-old-content.xml` |
| OTP 活动内容与按需验证码 | 详情显示 Account/Issuer、`Current code`（6 位）与剩余秒数 | `otp-detail-code.xml` |
| 编辑 OTP 后不锁库 | 标题更新为 `Demo OTP v2`，详情继续显示验证码，库保持 Active | `otp-edit-saved.xml` |
| 笔记新建/正文搜索隔离/编辑/删除 | 正文哨兵搜索无结果、标题搜索命中；编辑正文成功；删除后列表为空且不锁库 | `note-detail-edited.xml` |
| 显式锁定 | 显示 `Vault locked` / `Content has been cleared` | `locked-content-cleared.xml` |
| 重新解锁导航 | 锁定→Back→解锁后直接回到 Main，显示库内容 | `relock-unlock-returns-main.xml` |
| 密码备注保留 | 新建带 Notes 的密码，编辑标题后备注、用户名与密码保持不变 | `password-notes-preserved.xml` |
| 外部只读库入口 | `kdx07-external` 显示 `Read-only`，Pwd/Auth/Note 均无新增图标；详情无 Edit/Delete | `external-readonly-pwd-list.xml`、`external-readonly-auth-list.xml`、`external-readonly-note-list.xml`、`external-readonly-password-detail.xml` |
| 最终构建复验 | 冷启动、解锁、Auth/Note 空列表、锁定/重解锁回 Main | `final-smoke-auth.xml`、`final-smoke-note.xml`、`final-smoke-pwd.xml` |
| 崩溃 | 最终构建会话 `FATAL EXCEPTION` = 0 | `logcat-final.txt` |

设备操作中口令输入曾出现 ADB 丢字/乱序（字段内容与预期不符），已改为逐字符输入并在提交前核对（必要时显示密码），未通过猜测或清数据绕过；外部库首次失败是输入乱序导致的 `InvalidCredential`，修正输入后成功。

## 4. 覆盖状态与残余风险

- **T03/T05**：仅本切片相关部分通过（OTP/笔记读写、只读拒绝、锁定/修订失败关闭、重启无旧内容）；未覆盖全部内容类型、导入/自动保存、真实外部来源变化的并发时序，**不能宣称通过**。
- **HOTP**：按设计与 IME 认证器一致保持不可用；不伪造验证码。
- **嵌入式笔记**：只读展示，未纳入写入/编辑/删除；其持久化结构沿用 KDX-05-B。
- **密码—独立笔记关联**：保持禁用；`boundNoteId` 仅保留原值，设备未构造该旧字段（由 JVM 夹具覆盖）。
- **笔记正文搜索**：按“正文只在详情”原则不参与元数据搜索，属于预期限制。
- **只读来源**：设备验证使用外部 `content://` 库；授权层写入拒绝由 JVM 覆盖。
- **Release/R8、真机、真实 KDBX、旧数据页面回归**：未覆盖。
- **并发门闩**：提交期间轮询跳过重新校验，结束后恢复正常；未改变授权判定，但新增了一处进程内时序约束。

## 5. 未修改边界

- 未修改 Room schema/版本、共享密码/安全条目 DAO、`FeatureFlags`。
- 未修改锁定/租约/授权判定；新增门闩只影响提交期间读校验时序，`MainActivity` 只改导航。
- 未删除/清空/迁移/覆盖旧 Room 行、密文或密钥；未恢复密码—独立笔记关联。
- 未引入新密码学依赖或 KDBX 格式变化；未触碰 Bitwarden/MDBX/附近同步/KeePass 远程同步。
- 未执行 Release/R8，未推送。
- 工作区仅包含本切片生产/测试文件、证据目录、本文档与 tracker 更新。
