# 单 KDBX：KDX-18 Release 构建审计与设备端到端交付报告

- **任务 ID**：`KDX-18`（会话 A：Release 构建与审计；会话 B：设备端到端验收；交付报告）
- **角色**：QA / 安全审计 / 发布工程师
- **报告日期**：2026-10-24
- **基线**：分支 `no-bitwarden`，commit `aef93623`；启动前工作区干净
- **设备**：`emulator-5554`（`sdk_gphone16k_x86_64`，Android API 37，系统镜像 `CP41.260828.004.A7`）
- **授权范围**：Release 构建、产物与 mapping 审计、设备黑盒验收、交付报告与 tracker 更新；必要时仅允许修改 `app/proguard-rules.pro`。本次**未修改**任何业务源码、Room schema、FeatureFlags 或构建配置，`proguard-rules.pro` 亦未改动。
- **总体结论**：**会话 A 全部通过；会话 B 核心主链路通过，但存在 2 项发布阻塞与 2 项环境性未覆盖。** G1 五项技术判据仍成立，Release/R8 门槛通过；**项目级 G1 不能无条件关闭**，KDX-18 标记为 `阻塞`。

---

## 1. 执行摘要

| 检查点 | 结果 |
| --- | --- |
| Debug Kotlin 编译 | **通过**（`BUILD SUCCESSFUL in 10s`） |
| 全量单元测试 | **通过**：537 个测试类、2914 个用例、0 failures、0 errors、1 skipped |
| `clean assembleRelease` | **通过**：`BUILD SUCCESSFUL in 7m 11s`，89 tasks |
| APK 签名与完整性 | **通过**：v2 签名有效（debug keystore，非正式发布签名） |
| APK 安装与冷启动 | **通过**：覆盖安装成功，冷启动进入解锁页，无 FATAL |
| 活动库创建/开库/写入/锁定/重启 | **通过**：1 条测试条目经锁定、错误口令、正确口令与进程重启后仍从 KDBX 恢复 |
| 换库与失败路径 | **通过**：换库先撤销旧会话；目标库错误口令保持锁定，旧内容不复活 |
| 手动加密备份 / 恢复（T22） | **通过**：归档仅 `vault.kdbx + manifest.json`；错误凭据拒绝且原库不变；正确凭据恢复后条目数回到快照值 |
| 逐次授权明文导出（T23） | **通过**：二次身份门禁；错误口令不触发 SAF；正确口令后导出内容仅含所选条目；测试文件已清理 |
| 旧 Monica 备份阻断 | **通过**：2 条旧业务条目进入隔离，提示“未切换活动库”，活动库 1 条不变 |
| 自动填充 | **条件通过（发现缺陷）**：关闭“Autofill Verification”后可正确填充用户名/密码；**默认开启时单 KDBX 无可用验证路径**（见 F1） |
| 独立输入法 | **部分通过**：真实 `:ime` 进程被拉起，正确弹出 KDBX 凭据 Broker 并完成开库；浏览器焦点切换后凭据列表/插入未被 ADB 捕获（见 F7） |
| Passkey 凭据流 | **阻塞（环境）**：系统 Credential Manager 已选中 Monica，Monica 创建页绑定活动库；最终 UV 因模拟器未录入指纹失败（见 F2） |
| 只读库设备验收 | **未完成（环境）**：FUSE 不执行 `chmod`，无法构造设备只读源；沿用 JVM 与 KDX-07 证据（见 F4） |
| 禁用入口隐藏 | **通过**：Bitwarden、MDBX、附近同步、KeePass 远端来源入口均不可见；旧 WebDAV/OneDrive 旧数据入口仍可见（见 F3） |
| 日志与秘密扫描 | **通过**：最终 logcat 无 `FATAL EXCEPTION`，无测试口令/条目密码出现 |

**交付判定：Release 构件质量合格；设备核心安全链路合格；项目级 G1/发布门槛因 F1/F2 及 T05 设备缺口未关闭。**

---

## 2. 基线与架构不变量

| 项目 | 核验结果 |
| --- | --- |
| Git | `aef93623`，分支 `no-bitwarden`，工作区干净 |
| `FeatureFlags` | `ENABLE_BITWARDEN=false`、`ENABLE_MDBX=false`、`ENABLE_PASSWORD_BOUND_NOTES=false`、`ENABLE_KEEPASS_REMOTE_SYNC=false`、`ENABLE_MONICA_LOCAL_STORAGE=false`、`ENABLE_NEARBY_SYNC=false` |
| `0 = 1` 守卫 | 23 处：`BitwardenDao.kt` 6、`LocalMdbxDatabase.kt` 8、`MdbxRemoteSource.kt` 2、`KeepassRemoteSource.kt` 4、`KeepassRemoteSyncState.kt` 3 |
| Room | `PasswordDatabase` 版本 **82**；`MIGRATION_80_81`、`MIGRATION_81_82` 保留并注册 |
| ProGuard | `app/proguard-rules.pro` 未修改（mtime 2026-10-22） |
| 原生库 | Release APK **不含** `libmdbx_ffi.so`；包含 `libargon2jni.so`、`libargon2native.so`、`libmonica_rust_jni.so` 等 KDBX 依赖 |

---

## 3. 会话 A：Release 构建与产物审计

### 3.1 编译与测试

| 命令 | 结果 |
| --- | --- |
| `./gradlew compileDebugKotlin --console=plain` | `BUILD SUCCESSFUL in 10s`；仅既有弃用警告 |
| `./gradlew testDebugUnitTest --console=plain` | `BUILD SUCCESSFUL in 1m 19s`；537 类 / 2914 用例 / 0 失败 / 0 错误 / 1 skipped |

唯一跳过仍为依赖真实 maFile/网络环境的 Steam 用例，非本次回归失败。

### 3.2 Release 构建

```text
./gradlew clean assembleRelease --console=plain
BUILD SUCCESSFUL in 7m 11s
89 actionable tasks: 82 executed, 7 up-to-date
```

仅出现 R8 的 Kotlin metadata 解析告警（R8 版本早于 Kotlin 元数据版本），无缺失类、无 `missing_rules` 类错误；未修改 ProGuard。

### 3.3 产物、签名与版本

| 项目 | 值 |
| --- | --- |
| APK | `app/build/outputs/apk/release/Monica-Android-arm64-v8a-1.0.320-26102412-23.APK` |
| APK SHA-256 | `ce742018545f8682e043211c7e1aad1fabec7cd11025c540bbf47168a0db623b` |
| APK 大小 | 38,897,365 字节（约 37.1 MiB） |
| versionCode / versionName | `12` / `1.0.320-26102412-23` |
| minSdk / targetSdk | 26 / 34 |
| ABI | `arm64-v8a`（仅此 ABI） |
| 签名 | APK Signature Scheme **v2 通过**；v1/v3/v3.1/v4 未启用；1 个签名者 |
| 签名材料 | Android debug keystore（**非正式发布签名**） |
| mapping | `app/build/outputs/mapping/release/mapping.txt`，177,383,068 字节 |
| mapping SHA-256 | `5d92cf3123cc8a8985dc88ebaaa98ba6caeb07f9f248be0a6edcbc232143ddcf` |
| R8 configuration | `app/build/outputs/mapping/release/configuration.txt`（2046 行） |

安装前已执行 `apksigner verify --verbose`，产物完整；安装后系统 `dumpsys package` 显示 `versionName=1.0.320-26102412-23`，覆盖安装保留原有测试数据。

### 3.4 mapping 与 Keep 规则复核

mapping 中以下关键类型均保留且可反混淆：

| 类型 | mapping 命中数 | 说明 |
| --- | ---: | --- |
| `takagi.ru.monica.keepass.ActiveVaultRuntime` | 10 | 活动库运行时 |
| `takagi.ru.monica.keepass.ActiveVaultReaderService` | 23 | 同 UID IPC 读服务（manifest 保留） |
| `takagi.ru.monica.keepass.ActiveVaultUnlockBrokerService` | 4 | IME 解锁 Broker |
| `takagi.ru.monica.keepass.ActiveVaultUnlockActivity` | 33 | KDBX 凭据用户在场界面 |
| `takagi.ru.monica.keepass.KdbxWriteTransaction` | 16 | 唯一写入器 / 提交流程 |
| `takagi.ru.monica.passkey.ActiveVaultPasskey` | 47 | 活动库 Passkey |
| `takagi.ru.monica.passkey.MonicaCredentialProviderService` | 14 | Credential Provider |
| `takagi.ru.monica.autofill_ng.MonicaAutofillServiceNg` | 38 | 自动填充服务 |
| `takagi.ru.monica.ime.MonicaInputMethodService` | 81 | 独立 `:ime` 进程 |
| `takagi.ru.monica.backup.ManualRestoreService` | 4 | T22 恢复 |
| `takagi.ru.monica.data.PasswordEntry` | 113 | 兼容模型与 Parcelable |
| `app.keemobile.kotpass.*` | 大量 | KDBX 编解码核心 |
| `org.bouncycastle.jce.provider.BouncyCastleProvider` | 3 | 显式 keep 生效 |
| `androidx.credentials.*` | 687 | Credential Manager 依赖保留 |
| `androidx.biometric.BiometricPrompt` | 6 | BiometricPrompt/CryptoObject 路径保留 |
| `RustKeePassArgon2Core` / `RustNativeRuntime` | 2 / 1 | JNI 静态符号门面保留 |

**Parcelable**：DEX 中确认 `Ltakagi/ru/monica/data/PasswordEntry;.CREATOR` 静态字段存在并可用；mapping 中 `createFromParcel` 共 1225 处，`@Parcelize` 的 `AutofillPickerActivityV2$Args` 等类保留。IPC 协议（`ActiveVaultIpcProtocol`）使用常量与 `Bundle`，不是自定义 Parcelable，未受裁剪影响。

**关于“KeepassC”**：仓库内不存在名为 `KeepassC` 的类/模块（全仓检索无匹配）。本次按实际实现审计了 `app.keemobile.kotpass.*`、`KeePassKdbxService`、`Kdbx*` 写入/恢复类与 Rust JNI 门面，未发现反射剥离或类缺失。

**结论：Release/R8 未发生运行时类误剪裁；无需追加 Keep 规则。**

---

## 4. 会话 B：设备端到端验收

### 4.1 环境与前置

- Release APK 覆盖安装到既有 Debug 安装（同 debug keystore、同 versionCode），应用数据保留。
- 系统锁屏 PIN 按规范为 `1234`；测试期间设置 `svc power stayon true` 与 30 分钟熄屏超时。
- 应用启用 FLAG_SECURE，截图全黑属预期；改用 `uiautomator dump` 获取界面树。
- Release 构建 `debuggable=false`，`run-as` 不可用，无法读取应用私有目录；T14 的 Release 私有沙盒证据由 KDX-17 Debug 探针覆盖，本轮仅审计外部产物与日志。
- 新建临时测试库 `KDX18_Release_Vault`（临时测试口令，本文不记录），用于 T22/T23 与端到端链路。

### 4.2 T01–T24 结果矩阵（Release 构件）

| 编号 | 本轮结果 | 说明 / 证据 |
| --- | --- | --- |
| T01 | **通过** | 无应用主密码；直接“创建新 KDBX”并进入活动库首页 |
| T02 | **通过** | 错误口令提示 `Wrong password or key file.`；不授予会话、不展示内容 |
| T03 | **通过** | 首页仅显示活动库 `KDX18_Entry`；未混入旧库或其他登记库 |
| T04 | **通过** | 换库后旧会话立即撤销；目标库错误口令保持锁定；切回后仅显示目标库内容 |
| T05 | **未完成（环境）** | FUSE 下 `chmod 444` 无效，无法构造设备只读源；沿用 KDX-07/JVM 只读拒绝证据 |
| T06 | **阻塞（环境）** | Passkey 创建已进入 Monica Provider 并绑定活动库；UV 因“未录入指纹”失败 |
| T07 | **通过** | 主动锁定清空内容；`am force-stop` 重启后回到解锁页，不显示条目数量/摘要 |
| T08 | 沿用既有证据 | 本轮未重复 `ACTION_SCREEN_OFF/ON`；KDX-04 已有真实锁屏广播证据 |
| T09 | 沿用既有证据 | 锁定/迟到结果门禁由 JVM 与 KDX-04/16 覆盖 |
| T10 | **条件通过（缺陷 F1）** | 关闭验证后系统自动填充可正确填充；默认验证无单 KDBX 可用路径 |
| T11 | 沿用既有证据 | 请求完成/取消/超时/换库失效由 JVM 与 KDX-09/10 覆盖 |
| T12 | **部分通过（F7）** | 真实 `:ime` 进程与 KDBX 凭据 Broker 已实测；面板回显/插入未被捕获 |
| T13 | 沿用既有证据 | 附件预览、Steam、Passkey 签名落盘探针由 KDX-11/12/13 覆盖 |
| T14 | **部分通过** | 外部目录与 logcat 无秘密；Release 私有沙盒不可读，沿用 KDX-17 Debug 证据 |
| T15 | **通过** | 新建/保存条目后锁定并重启，内容仍从 KDBX 恢复；无 Room-only 成功迹象 |
| T16–T20 | 沿用既有证据 | 提交阶段故障、恢复、凭据变更、旧状态阻断由 KDX-16/17 覆盖 |
| T21 | 沿用既有证据 | 自动备份入口/调度停用由 KDX-14 与源码/UI 检查覆盖 |
| T22 | **通过** | 备份归档、manifest、错误/正确凭据恢复、恢复后条目数全部符合 |
| T23 | **通过** | 二次身份复核、错误口令拒绝、SAF 直写、导出范围正确、事后清理已执行 |
| T24 | **通过** | FeatureFlags 全 false；23 处 `0=1`；Room 82 与迁移未变；Release 构建通过 |

### 4.3 关键链路明细

#### 4.3.1 冷启动、创建、开库与持久化

1. 安装后冷启动进入单库解锁页，只显示库名、`Writable`、密码输入与最小操作入口，无 FATAL。
2. 创建 `KDX18_Release_Vault` 后直接进入活动库首页。
3. 新增 `KDX18_Entry`（用户名/密码）并保存，详情页正常显示。
4. 主动锁定 → 显示 `Vault locked / Content has been cleared`。
5. 错误口令 → 明确拒绝且无内容。
6. 正确口令 → 条目恢复显示。
7. `am force-stop` 后冷启动 → 仍为锁定页；再次正确解锁后条目仍在，证明内容由 KDBX 持久化而非本地投影。

#### 4.3.2 换库与失败

- “Switch database”立即撤销当前会话并回到解锁页。
- 选择 `KDX15B_Test_Vault` 后仅显示该库名；错误口令被拒绝，旧库内容不复活。
- 切回 `KDX18_Release_Vault` 并解锁，仅显示其 1 条内容，无跨库混入。

#### 4.3.3 T22 手动加密备份与恢复

- 备份成功页显示 1 条业务条目与 SHA-256；归档大小 1,989 字节。
- 归档内容仅：

```text
vault.kdbx   1453 bytes
manifest.json 401 bytes
```

- manifest 关键字段：

```json
{"format":"monica.single-kdbx.manual-backup","formatVersion":1,
 "vault":{"displayName":"KDX18_Release_Vault","entryCount":1,"snapshotSizeBytes":1453,
 "snapshotSha256":"3179abea…43b37","keyFile":null},
 "settings":{},
 "security":{"containsCredentialMaterial":false,"containsKeyFileBytes":false,"containsSessionCache":false}}
```

- 新增第二条目后，用错误口令恢复：提示“凭据校验失败 / 原活动库未改变”，库仍为 2 条。
- 用正确口令恢复：预览显示 `KDBX 业务条目：1 项`；确认后“保险库恢复成功 / 已加载条目：1 项”，列表回到 1 条。

#### 4.3.4 T23 逐次授权明文导出

- 高危警告页要求勾选两项责任确认后才启用“进入身份复核”。
- 错误主密码：提示核验失败，**未打开 SAF**。
- 正确主密码：打开 SAF，将 1 条记录以 CSV 直写至 Downloads。
- 导出文件内容仅含所选条目（含其明文密码值，属预期）；成功页显示“安全清理特别警示”。
- 测试导出文件已在验收后删除。

#### 4.3.5 旧 Monica 备份安全阻断

- 构造含 `monica_config/config.json` + 2 个 `passwords/password_*.json` 的旧式 ZIP。
- 选择后提示：`已隔离旧本地业务条目：2 条`，并说明不恢复为可编辑本地库、不混入活动 KDBX。
- 确认后显示：`当前活动库：未切换活动库`、`已加载条目：0 项`、`已隔离旧本地数据：2 项`。
- 返回活动库后仍为原 1 条内容，未被旧数据覆盖。

#### 4.3.6 自动填充

- 将 Monica 设为系统自动填充服务；Chrome 改为使用 Android 自动填充。
- 在本机 `http://localhost` 登录页（安全上下文）触发填充：
  - 默认设置（Autofill Verification 开启）：选择条目后弹出 Monica 验证，但单 KDBX 无应用主密码、无强生物识别，流程以 `Request expired / superseded` 结束，**不填充**。
  - 关闭 Autofill Verification 后：选择 `KDX18_Entry`，Chrome 用户名与密码字段被正确填充为 `kdx18user` 与对应密码。
- 根因见 F1。

#### 4.3.7 独立输入法（IME）

- 启用并切换 Monica IME 后，系统进程列表出现独立 `takagi.ru.monica:ime`。
- 在 Chrome 密码字段点击 IME 钥匙入口，弹出 **“Unlock in Monica / Master password”**，库名为 `KDX18_Release_Vault`，即正确的 KDBX 凭据 Broker。
- 输入正确 KDBX 口令后解锁 Activity 正常结束、会话被重新打开；但浏览器在 Activity 切换后失去输入连接，IME 面板未自动恢复，未能在 ADB 层捕获凭据列表与插入结果。
- 未发现应用主密码或明文库共享路径，符合“独立进程 + 请求范围授权”方向。

#### 4.3.8 Passkey 凭据流

- 通过 `navigator.credentials.create()`（localhost、residentKey、UV required）触发系统 Credential Manager。
- 将系统 `credential_service` 切为 `takagi.ru.monica/.passkey.MonicaCredentialProviderService` 后，选择器显示 Monica 图标与 `KDX18 Test / kdx18@example.test`，进入 Monica “Create Passkey”页，并绑定活动库 `KDX18_Release_Vault`。
- 点击“Create Passkey”后系统返回：

```text
PasskeyCreateActivity: Biometric auth failed: 11 - No fingerprints enrolled
CredMan CreateCredential call failed with CreateCredentialException.TYPE_UNKNOWN
浏览器结果：ERROR NotReadableError
```

- 根因是模拟器未录入指纹，且该模拟器控制台不提供指纹注入命令；属于设备 UV 前置条件缺失，不是已证实的业务缺陷。**T06 仍未完成 Release 实机验收。**

#### 4.3.9 禁用入口与旧数据入口

- `Database & Backup`：
  - 不显示 MDBX、附近设备同步、Bitwarden 条目。
  - “Local KeePass Database”页仅显示 `Local databases`（3 个本地库），无 WebDAV/OneDrive/Google Drive 远端来源。
- **仍可见**：`WebDAV Backup` 与 `OneDrive Backup`（旧 Monica 本地数据手动备份通道）。该通道只读取旧本地业务表；KDX-17 Debug 探针显示旧业务表为空。它不属于单 KDBX 新模态内容，但存在 F3 所述残余风险。

---

## 5. 发现与残余风险

| ID | 严重度 | 发现 | 影响 | 建议 |
| --- | --- | --- | --- | --- |
| **F1** | **P1 / 发布阻塞** | 单 KDBX 默认开启 `Autofill Verification`，其验证实现只接受“强生物识别”或 **Monica 应用主密码**；单 KDBX 首版按 ADR 0005 不提供这两项材料，导致默认配置下自动填充无法完成 | T10、U40–U42；用户需手动关闭验证才能填充，属安全降级 | 将活动库自动填充验证路由到 **KDBX 凭据 Broker**（复用 IME 的 `ActiveVaultUnlockActivity`），或在单 KDBX 模式明确提供设备凭据/数据库口令 UV；需另行授权修改业务代码 |
| **F2** | **P1 / 验证缺口** | 模拟器无指纹录入，Passkey 创建在 UV 阶段失败；Monica 创建页本身已正确进入并绑定活动库 | T06 无 Release 设备通过证据 | 在已录入强生物识别的真机/模拟器上重跑 T06；评估是否允许以 KDBX 口令作为 UV 回退（需符合 WebAuthn UV 语义） |
| **F3** | P2 | 旧 WebDAV/OneDrive 手动备份入口在单 KDBX 模式下仍显示；`WebDavHelper` 在加密 ZIP 前存在临时明文 JSON | 仅旧本地数据；新模态不读取/不写入；升级设备可能触发旧通道 | **建议在单 KDBX 模式隐藏这两个入口**，或至少标注“仅旧数据迁移、危险”；本次未修改（业务 UI 不在授权范围） |
| **F4** | P2 / 验证缺口 | `/sdcard` FUSE 忽略 `chmod 444`，无法构造设备只读 KDBX 源 | T05 无 Release 设备证据 | 在支持只读 SAF Provider 的环境或可 root 设备上复测；JVM/KDX-07 证据暂支撑代码路径 |
| **F5** | P3 | 30 MB 级库仍需完整解码做凭据复核，OOM 被安全捕获 | 大库恢复/导出可能失败但不会伪装成功 | 在 `kotpass` 增加 KDBX4 头部 SHA-256/HMAC 轻量校验入口（KDX-17 §6 建议），作为后续增强 |
| **F6** | P3 | KDBX4 头部轻量凭据校验未纳入本轮 | 大库首开/恢复内存峰值 | 同 F5，建议立项 |
| **F7** | P2 | 从 IME 启动 `ActiveVaultUnlockActivity` 后，浏览器失去输入连接，IME 面板不自动恢复；ADB 无法捕获凭据列表/插入 | T12 完整插入未取证 | 真机复测；评估 IME 在授权返回后主动 `requestShowSelf` 或保留面板状态 |
| **F8** | P3 / 环境 | Release 不可 `run-as`，无法读取私有沙盒 | T14 Release 私有目录未复测 | 沿用 KDX-17 Debug 沙盒证据；如需 Release 沙盒证据，使用可调试的审计构建或 root 设备 |

> **后续更新（2026-10-24，KDX-18-C）**：F1 已完成代码修复与 JVM 行为验证（活动库会话内 KDBX 复合凭据复核，保留强生物识别/Monica 主密码优先路由），但设备复测按用户要求暂缓；F1 与 T10 仍未关闭。详见 [KDX-18-C 修复记录](SINGLE_KDBX_KDX18C_F1_FIX.zh-CN.md)。

**已确认正向结论**：

- 新模式未把条目写入 Room；锁定/重启后内容仍从 KDBX 恢复。
- 备份不含密码/密钥文件/会话缓存；错误凭据不改变原库。
- 明文导出逐次授权、仅所选内容、可清理；无应用侧私有明文临时文件迹象。
- 旧 Monica 业务条目只隔离、不切换活动库、不混入 KDBX。
- Release logcat 无 FATAL、无测试秘密。

---

## 6. 项目级 G1 关卡判定

### 6.1 五项技术判据

| G1 判据 | 判定 | 本轮补充证据 |
| --- | --- | --- |
| 显式凭据建立会话 | **满足** | Release 冷启动/创建/错误口令/重启解锁；无应用主密码放行 |
| 活动内容不经原持久化投影泄露 | **满足** | 锁定重启后内容只从 KDBX 恢复；旧备份隔离不写入；Room 业务表保持 KDX-17 的 0 行结论 |
| 独立 IME 进程取得受限授权并被撤销 | **满足** | 真实 `:ime` 进程 + KDBX 凭据 Broker；KDX-04/10 生命周期证据仍在 |
| 锁定不破坏提交 | **满足** | 保存后锁定/强制停止/重启，条目仍完整可开（KDX-16 故障注入补充） |
| 凭据变更恢复不保存内部密钥文件副本或备用密码 | **满足** | KDX-16-B 24 组合证据未变；本轮未发现新的凭据持久化路径 |

### 6.2 Release 门槛

| 退出条件 | 结果 |
| --- | --- |
| `assembleRelease` 成功、SHA/APK 记录完整 | **满足** |
| mapping 留存并完成核心反混淆检查 | **满足** |
| Release APK 安装、冷启动、开库、锁定、入口隐藏 | **满足** |
| logcat 无 FATAL、无秘密泄露 | **满足** |
| 自动填充、IME、Passkey、T22、T23、旧备份阻断 | **部分满足**（F1/F2/F7） |

### 6.3 最终判定

**G1 技术判据：通过。**

**项目级 G1/Release 关闭：不通过（条件性未关闭）。**

阻塞原因：

1. **F1**：单 KDBX 默认自动填充验证不可用，属真实功能与安全体验缺陷，需代码修复后复测。
2. **F2**：Passkey 创建未在 Release 设备上完成 UV 与凭据落库，T06 无通过证据。
3. **T05/F4**：只读设备验收因环境限制未完成，仍依赖非 Release 证据。
4. **F3**：旧 WebDAV/OneDrive 入口处置尚未实施（隐藏或明确标注）。

因此：

- **KDX-18 状态：`阻塞`**（Release 构建子项完成，设备端到端未全部关闭）。
- **不得宣称项目级 G1 已关闭，也不得将本 Release 构件作为无条件正式发布版本。**
- 本报告可作为下一轮修复与复测的基线。

---

## 7. 交付物与工作区

| 项目 | 状态 |
| --- | --- |
| 本报告 | 新增 `docs/SINGLE_KDBX_FINAL_DELIVERY_REPORT.zh-CN.md` |
| Tracker | 更新 `docs/SINGLE_KDBX_IMPLEMENTATION_TRACKER.zh-CN.md` |
| 源码/构建/schema/FeatureFlags | **未修改** |
| ProGuard | **未修改**（无需修补） |
| Release 产物 | 保留在 `app/build/outputs/apk/release/` 与 `mapping/release/` |
| 设备测试数据 | 临时测试库 `KDX18_Release_Vault` 保留在模拟器（测试口令非真实秘密）；Downloads 中的备份/导出/只读副本/旧备份 ZIP/HTML 已删除 |
| 设备设置 | 系统自动填充与凭据提供方已恢复；Monica IME 已切回系统输入法；应用自动填充验证与“保持解锁两分钟”已恢复 |
| 模拟器锁屏 PIN | 按规范为 `1234`（本次为指纹流程设置了该系统 PIN） |
| Git | **未提交、未推送** |

---

## 8. 下一检查点（建议顺序）

1. **修复 F1**：为活动库自动填充提供 KDBX 凭据 UV（优先复用 `ActiveVaultUnlockActivity`/Broker），恢复默认安全设置下的可用性；补充 JVM + 设备用例。
2. **F2**：在录入强生物识别的真机/模拟器复跑 Passkey 创建与签名；记录 KDBX 字段落盘与只读零副作用证据。
3. **F4/T05**：使用只读 SAF Provider 或可 root 设备完成只读全入口设备验收。
4. **F3**：决定旧 WebDAV/OneDrive 入口“隐藏”或“明确旧数据警告”；修改需业务 UI 授权。
5. **F5/F6**：评估 `kotpass` 头部轻量凭据校验，作为大库恢复增强。
6. 修复后重新执行 KDX-18 会话 B，并更新本报告与 tracker，方可评估项目级 G1 关闭。
