# KeePass-Only 业务存储，保留 Room 辅助持久化

`no-bitwarden` 分支选择 KDBX 作为唯一可用的业务条目持久化目标，软隔离 Monica 本地业务库，并保留 Room 的数据库登记、查询投影、写入恢复协调和应用元数据。现有 KeePass 列表、自动填充及保存恢复依赖 Room，彻底禁用它会要求全面重构；保留辅助持久化也能维护已有数据和上游接口兼容。

状态：已接受并实施完成 (Accepted & Implemented)。无可写 KeePass 目标时要求用户选择、创建、解锁或修复数据库；业务写入不能回退成本地保存。旧本地内容保留为受限的迁移/导出来源，应用级备份和设备安全存储仍可用；跨库副本、Steam 与 Passkey 的兼容范围见 [实施计划](../KEEPASS_ONLY_IMPLEMENTATION_PLAN.zh-CN.md)。此决策取代旧架构指南中的 Monica 离线草稿箱方案，不改变禁用 Bitwarden、MDBX、KeePass 远程同步和关联笔记的既有约束。
