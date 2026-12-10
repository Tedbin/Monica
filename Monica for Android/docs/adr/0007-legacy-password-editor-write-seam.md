# Legacy 密码编辑器保留独立 KDBX 写入端口

`no-bitwarden` 分支的普通业务写入已收敛到 `VaultContentWrite`。legacy 密码编辑器（`PasswordViewModel` + `KeePass*Executor` + `KeePassCompatibilityBridge`）仍保留自己的字段映射，但其 KDBX 写入必须经过 `LegacyKdbxEntryWritePort`，不能直接依赖 `KeePassKdbxService`，也不能改走 `VaultContentWrite`。

状态：已接受 (Accepted)。

## 背景

候选架构评审建议把 legacy 编辑器也接入 `VaultContentWrite`，形成单一 typed 写入 seam。实施前核对发现两者字段模型不等价：

1. legacy 创建需要先把 Room 行写入以获得自增 id，并把该 id 作为 `MonicaLocalId` 兼容字段写入 KDBX；active draft 没有本地 id 概念，且把 `Monica` 前缀字段视为保留字段过滤。
2. legacy 条目携带自定义图标、SSO、API Key、GPG、WIFI、SSH、附加 URL 编码等字段；`ActiveVaultPasswordDraft` 不建模这些内容。
3. 若强行改走 `VaultContentWrite`，上述字段会在下一次保存时丢失，违反 KeePass 内容保真与旧数据兼容要求。

## 决策

- legacy 编辑器继续使用现有字段映射与 Room 投影。
- 其 KDBX 写入统一经过 `LegacyKdbxEntryWritePort`（upsert / update / upsertWithPasskeys / delete），生产适配器是 `KeePassCompatibilityBridge`。
- 创建顺序保持 Room 行先写、KDBX 后写；KDBX 失败必须回滚 Room 行，禁止 Room-only 成功。
- active-vault 写入继续使用 `VaultContentWrite`。两条 seam 并存，但都遵守“KDBX 是唯一权威”的约束。
- 不为了统一接口而扩展 `ActiveVaultPasswordDraft` 去承载 legacy 专属字段；如未来要合并，必须先重新设计条目身份分配与兼容字段模型。

## 影响

- legacy 写入不再直接接触 11k 行存储引擎，测试可用假端口驱动。
- 架构评审不应再次建议“legacy 直接改走 VaultContentWrite”，除非上述字段模型与身份约束已经解除。
- legacy 创建路径的 Room 回滚必须有测试覆盖（见 `LegacyKdbxEntryWritePortTest`）。
