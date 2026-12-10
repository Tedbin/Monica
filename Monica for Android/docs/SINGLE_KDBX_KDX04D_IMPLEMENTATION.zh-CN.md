# 单 KDBX 直接解锁：KDX-04-D 生产生命周期接线与正式 IPC 实现记录

状态：已实现并通过 Debug 编译、JVM 单测与模拟器设备验收；KDX-04 父任务保持 `进行中`；G1 不能判定通过。
日期：2026-10-21。
前置：[KDX-04-A 实现](SINGLE_KDBX_KDX04A_IMPLEMENTATION.zh-CN.md)、[KDX-04-B 实现](SINGLE_KDBX_KDX04B_IMPLEMENTATION.zh-CN.md)、[KDX-04-C 生命周期接线设计](SINGLE_KDBX_KDX04C_LIFECYCLE_WIRING_DESIGN.zh-CN.md)、[KDX-04-C IPC 契约评审](SINGLE_KDBX_KDX04C_IPC_CONTRACT_REVIEW.zh-CN.md)、[ADR 0005](adr/0005-credential-constrained-kdbx-unlock.md)。

## 1. 授权与范围

用户以“授权并确认”批准了：

- 生产生命周期接线实现（C1–C5）。
- 正式 IPC 实现：新增 AIDL 与生产 Manifest 中的非导出服务。
- 确认 IPC 评审中的语义：用户在场证明、服务端签发请求/租约 ID、首版同步有界内存读取、主任务移除无条件撤销全部租约。

本次仍明确不做：IME 迁移、正式 UI/Compose/导航、业务条目接入、KDX-05、KDX-06、KDBX 写入提交、Release/R8 验收。检查点完成后已按用户要求创建提交 `f94abca0`（`no-bitwarden`），未推送。

## 2. 交付文件

### 2.1 生产运行时与生命周期

- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultRuntime.kt`（新增）
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultProcessIdentity.kt`（新增）
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultGrantStore.kt`（新增）
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAndroidLifecycleWiring.kt`（修改）
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultLifecycleCoordinator.kt`（修改）
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccessAuthority.kt`（修改）
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultAccess.kt`（修改）
- `app/src/main/java/takagi/ru/monica/MonicaApplication.kt`（修改）
- `app/src/main/java/takagi/ru/monica/MainActivity.kt`（修改）

### 2.2 正式 IPC

- `app/src/main/aidl/takagi/ru/monica/keepass/IActiveVaultReader.aidl`（新增）
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultIpcProtocol.kt`（新增）
- `app/src/main/java/takagi/ru/monica/keepass/ActiveVaultReaderService.kt`（新增）
- `app/src/main/AndroidManifest.xml`（新增非导出服务声明）

### 2.3 仅 Debug 的跨进程验收客户端

- `app/src/debug/java/takagi/ru/monica/kdx04c/Kdx04cClientService.kt`（新增）
- `app/src/debug/AndroidManifest.xml`（新增 `android:process=":ime"` 的调试服务）

### 2.4 测试与文档

- `app/src/test/java/takagi/ru/monica/keepass/kdx04/ActiveVaultGrantStoreTest.kt`（新增）
- `app/src/test/java/takagi/ru/monica/keepass/kdx04/ActiveVaultProcessIdentityTest.kt`（新增）
- `app/src/test/java/takagi/ru/monica/keepass/kdx04/ActiveVaultLifecycleProviderTest.kt`（新增）
- `app/src/androidTest/java/takagi/ru/monica/keepass/kdx04/Kdx04cRuntimeAndIpcDeviceTest.kt`（新增）
- 本文件、两份 KDX-04-C 文档的状态更新、实现 tracker。

## 3. 生命周期接线（C1–C5）

### 3.1 主进程唯一运行时

`ActiveVaultRuntime` 在 `MonicaApplication.onCreate` 中初始化，但在非主进程立即退出：

- API 28+ 使用 `Application.getProcessName()`；API 26–27 读取 `/proc/self/cmdline`。
- 只有进程名与 `packageName` 完全相等时才创建 `ActiveVaultAccessAuthority`、协调器与接线。
- `:ime` 进程只设置 `isInitialized = true`，`isVaultOwnerProcess = false`，不创建第二份授权。

授权对象使用 `SystemClock.elapsedRealtime()` 单调时钟，避免墙钟回拨延长会话。

### 3.2 屏幕与前后台

- 主进程使用 `ContextCompat.registerReceiver(..., RECEIVER_NOT_EXPORTED)` 注册唯一屏幕接收器，注册/注销幂等。
- `ACTION_SCREEN_OFF` → 立即撤销会话与全部租约。
- `ACTION_SCREEN_ON` / `ACTION_USER_PRESENT` → 只记录信号，不恢复授权。
- `ActivityLifecycleCallbacks` 在首个 Activity 启动时检查 `PowerManager.isInteractive` 与 `KeyguardManager.isKeyguardLocked`：设备已锁定时直接撤销；否则才进入前台。
- 后台超时从 `SessionManager.getAutoLockTimeout()` 读取：
  - `< 0`：后台不启动计时；
  - `0`：进入后台立即撤销；
  - `> 0`：按分钟换算为毫秒。

### 3.3 主任务移除与进程重启

- `MainActivity.onDestroy` 在 `isFinishing && !isChangingConfigurations` 时调用 `ActiveVaultRuntime.onMainTaskRemoved()`。
- `onMainTaskRemoved()` 立即撤销授权并清空运行时会话与 grant。
- 进程重启时运行时是空对象；不读取 `SessionManager`、SharedPreferences、设备密钥或旧密码来恢复授权。

### 3.4 有界状态

- `usedRequestIds` 上限 4096，按插入顺序淘汰最旧 ID；淘汰不会让活动租约重新变为有效。
- 生命周期接线记录上限 128 条，避免进程生命周期内无限增长。
- 每次打开新库、锁定、锁屏、任务移除、进程重启都会清空 grant 与会话引用。

## 4. 正式 IPC

### 4.1 服务边界

`ActiveVaultReaderService` 在 `app/src/main/AndroidManifest.xml` 中声明为：

```xml
<service
    android:name=".keepass.ActiveVaultReaderService"
    android:exported="false"
    android:stopWithTask="false" />
```

没有 Intent Filter，只能通过显式绑定访问。

### 4.2 调用者校验

每次事务都从 Binder 读取真实调用者，不接受客户端自报身份：

- `Binder.getCallingUid()` 必须等于本应用 UID；
- `Binder.getCallingPid()` 必须大于 0 且不等于服务进程 PID；
- `/proc/<pid>/cmdline`（失败时回退 `ActivityManager.runningAppProcesses`）解析出的进程名必须严格等于 `"<packageName>:ime"`。

主进程内调用、其他应用、其他内部进程都会被拒绝为 `CODE_CALLER_REJECTED`。

### 4.3 用户在场证明

- 授权 grant 只能由主进程内的 `ActiveVaultRuntime.issueGrant(uid, pid, purpose)` 签发。
- AIDL 没有 open、lock 或 grant 签发方法。
- grant 绑定真实 UID、PID 与 purpose，一次性使用，默认 60 秒、最长 5 分钟、最多 32 个。
- 错误调用者或错误 purpose 不会消耗 grant；只有 UID/PID/purpose 全部匹配时才移除并检查是否过期。
- 锁定、锁屏、任务移除、进程重启和新开库都会清空 grant。

### 4.4 服务端签发 ID

- 请求 ID 由服务调用 `ActiveVaultRuntime.newRequestId()`（16 字节 `SecureRandom`）生成。
- 租约 ID 由 `ActiveVaultAccessAuthority` 生成并绑定会话、锁世代、源修订、用途和调用者。
- 客户端不能提交或选择请求 ID、租约 ID、UID、PID。

### 4.5 读写面与载荷上限

- 支持的 IPC 用途仅 `AUTOFILL`、`IME`、`PASSKEY`；`HOME`、`ATTACHMENT`、`BACKUP_EXPORT` 被拒绝。
- `list` / `search` 只返回元数据（UUID、标题、用户名、URL、分组路径），不返回密码、备注或自定义字段。
- `detail` 返回密码、备注与自定义字段。
- 上限：50 条、单字段 4096 字符、总字符 65536、查询 256 字符、UUID 128 字符、自定义字段 64 个；超限返回 `CODE_PAYLOAD_TOO_LARGE`。
- 读取在服务主线程内完成，调用方按同步 Binder 事务等待；首版没有回调或异步结果通道。
- 服务不提供写入、提交或恢复接口；`ActiveVaultAccessAuthority.write` 仍返回 `WriteUnavailable`。

### 4.6 租约终止

- 最多 32 个活动租约，每个调用者（UID+PID）最多 2 个。
- 客户端通过 `linkToDeath` 注册死亡通知；客户端进程死亡时服务移除租约并调用 `cancelRequest`。
- `complete` / `cancel` 成功后立即移除服务端记录；后续读取返回 `CODE_UNKNOWN_LEASE`。
- 锁定、过期、源变更等终止性失败会移除记录并返回稳定错误码。
- 服务解绑/销毁时取消全部租约。

### 4.7 错误码

`ActiveVaultIpcProtocol` 提供稳定整数码：`OK`、`LOCKED`、`EXPIRED`、`REQUEST_COMPLETED`、`REQUEST_CANCELLED`、`UNKNOWN_LEASE`、`SOURCE_CHANGED`、`CALLER_REJECTED`、`GRANT_INVALID`、`PAYLOAD_TOO_LARGE`、`TOO_MANY_REQUESTS`、`VERSION_MISMATCH`、`INVALID_REQUEST`、`ENTRY_NOT_FOUND`、`LIFECYCLE_UNAVAILABLE`、`WRONG_PURPOSE`、`INTERNAL`。回复不包含异常消息、源路径或 KDBX 内容。

## 5. 测试与验收证据

### 5.1 构建与静态验证

| 命令 | 结果 |
| --- | --- |
| `./gradlew compileDebugKotlin --console=plain` | 成功（2 分 24 秒），仅既有弃用警告 |
| `./gradlew compileDebugAndroidTestKotlin --console=plain` | 成功（12 秒） |
| `./gradlew assembleDebug assembleDebugAndroidTest --console=plain` | 成功（1 分 12 秒） |
| `./gradlew testDebugUnitTest --tests 'takagi.ru.monica.keepass.kdx04.*'` | 成功，39 个用例，0 失败 |

首次 AIDL 编译失败：显式声明 `getInterfaceVersion()` 被 AIDL 编译器判定为保留方法。已改为显式事务号接口（版本协商放在 `clientVersion` Bundle 字段），重新编译成功。

### 5.2 JVM 用例

| 测试类 | 用例数 | 结果 |
| --- | --- | --- |
| `ActiveVaultAccessAuthorityTest` | 19 | 通过 |
| `ActiveVaultGrantStoreTest` | 6 | 通过 |
| `ActiveVaultLifecycleProviderTest` | 5 | 通过 |
| `ActiveVaultLifecycleTest` | 7 | 通过 |
| `ActiveVaultProcessIdentityTest` | 2 | 通过 |

覆盖：grant 一次性、UID/PID/purpose 绑定、过期与 TTL 上限、错误调用者不消耗、HOME/非法 PID 拒绝、数量上限与淘汰；主进程/IME 进程名判定；后台超时 `0`、负数与 provider 覆盖；显式锁定；接线记录 128 条上限。

### 5.3 设备验收

设备：`emulator-5554`，`sdk_gphone16k_x86_64`，Android API 37，x86_64。

- `Kdx04cRuntimeAndIpcDeviceTest`：`OK (5 tests)`，Time 4.298，`adb shell am instrument` 退出状态 0。
- `Kdx04bLifecycleAndIpcDeviceTest` 回归：`OK (5 tests)`，Time 2.177，退出状态 0。
- `ActiveVaultAccessAuthorityDeviceTest` 回归：`OK (7 tests)`，Time 0.196，退出状态 0。

五个 04-D 设备用例：

1. 主进程拥有运行时；`:ime` 客户端通过生产 AIDL 获得租约，列表/搜索/详情正确；列表不泄露秘密；完成后再读为 `UNKNOWN_LEASE`；grant 不能复用；主进程锁定后跨进程读取返回 `LOCKED`。
2. grant 为一次性且 purpose 绑定；错误 purpose 不消耗 grant；HOME 与非法 PID 无法签发。
3. 主任务移除撤销跨进程租约，并阻止新的 grant 签发。
4. 客户端进程真实死亡（`Process.killProcess`）后服务取消租约、租约计数归零、旧请求 ID 不能复用、旧租约 ID 为 `UNKNOWN_LEASE`；重启后的新进程获得新 PID 并可正常申请新租约。
5. 真实 `KEYCODE_SLEEP` 触发生产运行时接收器撤销会话；亮屏/解锁不恢复；重新开库成功。

验收过程中修正了两个测试自身问题：客户端服务连接与 reader 连接之间的就绪竞态，以及 `assertEquals` 重载误用；修正后复跑通过。测试 APK 与主 APK 均为 Debug 变体。

## 6. 未覆盖与限制

- **IME 迁移未开始**：`:ime` 仍使用原有 Room/SessionManager 数据路径；本检查点只提供并验证了新 IPC，没有让真实 IME 消费租约。
- **无真实业务/UI 调用方**：生产服务目前只由仅 Debug 的 `Kdx04cClientService` 驱动；主进程没有正式开库入口，因此运行时不会自动持有会话。
- **主任务移除**：设备用例直接调用 `MainActivity.onDestroy` 使用的同一个运行时钩子，没有执行真实“最近任务滑除”。`MainActivity` 接线只经过编译验证。
- **前后台超时**：provider/边界行为由 JVM 用例覆盖；设备用例没有通过真实 Activity 启动/停止来驱动 `ActivityLifecycleCallbacks`。
- **低内存**：仍未直接触发 LMK；此前的 `am force-stop` 只作为系统回收模拟。
- **同步读取**：首版为同步、内存字段读取，未实现异步回调、附件或大对象分页。
- **Release/R8**：未执行 `assembleRelease`、混淆 mapping 或真机 Release 验收。
- **未开始 KDX-05/KDX-06、正式数据源选型、KDBX 写入提交、正式 UI/导航。**

## 7. 工作区与 Git 状态

- 未修改 Gradle、Room schema、数据库版本、共享 DAO 或 `FeatureFlags`。
- 未使用真实用户密码、密钥文件、私钥、token 或真实 KDBX 内容；测试仅使用 KDX-02 虚构夹具。
- 已创建提交 `f94abca0`（`no-bitwarden`），未推送、未发布 Issue、未安装新依赖、未启动子 agent。
- KDX-04 父任务保持 `进行中`；G1 不能判定通过。

## 8. 下一检查点

需要在单独授权后推进：

1. IME 读取路径迁移到新租约 IPC，并保留本进程解锁与“不恢复主会话”的边界。
2. 真实主任务滑除与后台超时的设备验收。
3. LMK/内存压力下的主进程死亡与 `:ime` 失去授权体验。
4. 异步读取或大载荷分页（若附件/Passkey 需要）。
5. KDX-05/KDX-06、正式开库入口与 UI。
