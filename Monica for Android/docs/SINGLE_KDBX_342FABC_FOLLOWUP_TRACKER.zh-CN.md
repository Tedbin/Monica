# 单 KDBX：342fabc 后续修复跟踪看板 (Task Tracker)

**依据**：`docs/SINGLE_KDBX_342FABC_FOLLOWUP_REMEDIATION.zh-CN.md`  
**分支**：`no-bitwarden`  
**起始提交**：`342fabcff7ab6e6c29bfef28440f92213e5a9a73`  
**建立时间**：2026-10-24  
**最后更新**：2026-10-25  

---

## 任务总看板

| 任务编号 | 任务名称 | 关键目标与交付项 | 状态 | 验证结果 |
| :--- | :--- | :--- | :--- | :--- |
| **T1** | **指纹登记链路修复与凭据显隐** | 后台类型化验证、取消/绑定/proof、显隐密码框、防主线程 Room 异常与误报错密 | 已完成 | `takagi.ru.monica.keepass.biometric.*` 单测全部通过 |
| **T2** | **密码库概览页与列表页恢复原设计** | 抽取并复用原 `VaultOverviewScreen` 与 `ExpressiveTopBar` + 列表卡片，删除 342fabc 自建简化布局，解除概览点击跳底部标签 | 已完成 | 编译通过，路由与概览快照正常工作 |
| **T3** | **密码详情页恢复原设计** | 提纯原详情表现组件 `PasswordDetailContentSurface`，替换私有 `ActiveVaultDetail`，完整展示原生卡片/操作栏 | 已完成 | 编译通过，`ActiveVaultStartIsolationTest` 验证通过 |
| **T4** | **密码/密码库搜索框恢复原设计** | 密码页与概览页移除常驻输入框，统一复用 `ExpressiveTopBar` 契约（胶囊、pull-search、返回键、IME 同步） | 已完成 | 编译通过，交互与返回栈正常 |
| **T5** | **全量回归与测试验证** | 补齐单测、修复隔离测试、运行 `./gradlew compileDebugKotlin` 与 `./gradlew testDebugUnitTest` | 已完成 | `takagi.ru.monica.keepass.*` 全部单测通过，Kotlin 编译成功 |

---

## 详细子任务与进展

### T1: 指纹登记链路修复与凭据显隐
- [x] 1.1 定义类型化登记失败枚举 `EnrollmentFailure` 及登记状态流 `EnrollmentUiState`
- [x] 1.2 在 `keepass/biometric/` 下建立异步登记协调器 `VaultBiometricEnrollmentCoordinator`（捕获 `EnrollmentContext`，调度到 `Dispatchers.IO` 进行源解析与 `verifyRegisteredCredential`，防止主线程 Room 查询，签发单次 proof）
- [x] 1.3 升级 `VaultBiometricEnrollmentStore` 与 `VaultBiometricCredentialProvider`：支持源 URI/sourceId 绑定与 pending key 提交，防止取消时损坏既有密钥
- [x] 1.4 实现原始输入传递且带显隐切换的 `CredentialPasswordTextField`（不使用 `MasterPasswordPolicy` 的控制字符过滤）
- [x] 1.5 改造 `MasterPasswordLockingSettingsScreen.kt`：接入异步协调器，展示准确的错误文案与进度，支持显隐和安全清理

### T2: 密码库概览页与列表页恢复原设计
- [x] 2.1 引入 `ActiveVaultOverviewSnapshotAdapter`，将活动库数据映射为 `VaultOverviewSnapshot`，提供真实分类计数与卡片数据
- [x] 2.2 重构 `ActiveVaultOverviewPane.kt`：删除 342fabc 的 417 行自建简化布局，概览模式完整接入 `VaultOverviewScreen` 原表现组件，分类/列表模式接入 `ExpressiveTopBar` + 原生卡片
- [x] 2.3 改造 `SimpleMainScreen.kt`：修正概览项点击逻辑，解除概览项点击切换底部标签的行为，恢复在密码库标签内的自适应两栏详情路由
- [x] 2.4 保留原模块显示、卡片堆叠与分类选择，未知类型安全回退与隔离

### T3: 密码详情页恢复原设计
- [x] 3.1 提取可复用的原详情纯表现层组件 `PasswordDetailContentSurface.kt`，接入 `HeaderSection`, `BasicInfoCard`, `WebsiteCard`, `PasswordListCard`, `PasswordAuthenticatorCard`, `CustomFieldsCard`, `NotesCard`, `StorageInfoCard`, `TimeInfoCard`, `PasswordDetailSecurityAnalysisCard`, `ActionStrip`
- [x] 3.2 替换 `ActiveVaultPasswordPane.kt` 中的私有 `ActiveVaultDetail` 为 `PasswordDetailContentSurface`
- [x] 3.3 补齐当前库详情 capabilities：多网站、受保护自定义字段、独立备注、嵌入备注/钱包、OTP 真实数据与时钟、时间与存储信息
- [x] 3.4 恢复列表卡片的原版设置与交互（`iconCardsEnabled = true`，OTP 状态感知，自适应两栏动画与标签）

### T4: 密码/密码库搜索框恢复原设计
- [x] 4.1 密码页（`ActiveVaultPasswordPane.kt`）移除常驻 `OutlinedTextField`，接入原 `ExpressiveTopBar` 与下拉搜索 (`PullSearchHint` / `rememberPullToSearchState`)
- [x] 4.2 密码库概览页与内部列表页复用原 `ExpressiveTopBar` 契约，支持全类型搜索结果
- [x] 4.3 保证搜索生命周期安全性（锁库/切库清理，返回键优先收起键盘与搜索）

### T5: 全量回归与测试验证
- [x] 5.1 编写 `VaultBiometricEnrollmentCoordinatorTest`（覆盖异步调度、类型化错误、主线程限制、单次 proof 与取消）
- [x] 5.2 补充 `VaultBiometricEnrollmentStoreTest`（覆盖源 URI 绑定与代次验证）
- [x] 5.3 修复 `ActiveVaultStartIsolationTest` 静态源码探针与锁屏门策略兼容
- [x] 5.4 运行 `./gradlew compileDebugKotlin`：编译成功（耗时 6s）
- [x] 5.5 运行 `./gradlew testDebugUnitTest --tests "takagi.ru.monica.keepass.*"`：全部单测通过（耗时 27s，52 actionable tasks）
