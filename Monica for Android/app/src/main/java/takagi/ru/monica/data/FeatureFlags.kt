package takagi.ru.monica.data

/**
 * 全局功能特性开关。
 * 在本地精简分支（no-bitwarden）中，通过软隔离/桩化（Stubbing）方式屏蔽非本地后端功能，
 * 同时保留类定义与数据库结构以最小化与上游（origin/main）合并时的冲突。
 */
object FeatureFlags {
    /**
     * 控制是否启用 Bitwarden 云同步与相关界面入口。
     * 当设为 false 时：
     * 1. 拦截所有后台 WorkManager、前台 AutoSync 与 Mutation 变动同步请求；
     * 2. 隐藏设置中的 Bitwarden 入口、快速设置中的关联入口、备份恢复中的卡片；
     * 3. 存储目标选择器、分类/移动选择器、概览页均不展示 Bitwarden 库；
     * 4. 彻底杜绝与 Bitwarden 服务器的网络通信。
     */
    const val ENABLE_BITWARDEN: Boolean = false

    /**
     * 控制是否启用 MDBX 自研加密数据库与相关界面入口。
     * 当设为 false 时：
     * 1. 软隔离/桩化 MDBX 后台同步、快照与提交历史调度；
     * 2. 隐藏设置、同步备份、开发者选项中的 MDBX 入口；
     * 3. 存储目标选择器、概览页均屏蔽 MDBX 数据库；
     * 4. 彻底杜绝加载与执行 Rust MDBX2 原生引擎 (libmdbx_ffi.so)。
     */
    const val ENABLE_MDBX: Boolean = false

    /** Controls binding a password entry to a separate note. Embedded notes remain available. */
    const val ENABLE_PASSWORD_BOUND_NOTES: Boolean = false

    /** Controls remote KeePass sources and their foreground/background synchronization. */
    const val ENABLE_KEEPASS_REMOTE_SYNC: Boolean = false

    /**
     * 控制是否启用独立的 Monica 本地业务存储目标。
     * 当设为 false 时：
     * 1. 普通业务条目只保存到本地 KeePass KDBX，屏蔽 Monica 本地业务库；
     * 2. 保留 Room 用于 KeePass 登记、查询投影、写入恢复和应用元数据，不停用 PasswordDatabase 或 SteamDatabase；
     * 3. 普通列表、搜索、收藏、详情、回收站、自动填充和 Credential Provider 隔离本地条目；
     * 4. 受限的旧本地数据导出/迁移通道仍可读取旧本地数据。
     */
    const val ENABLE_MONICA_LOCAL_STORAGE: Boolean = false

    /**
     * 控制是否启用附近设备同步（局域网同步/LAN Sync）与相关界面入口。
     * 当设为 false 时：
     * 1. 拦截并停止 DeviceSyncService、DeviceSyncCoordinator、RustLanSync 等后台服务与网络监听；
     * 2. 隐藏同步与备份页面、密码库顶栏菜单中的附近设备同步入口；
     * 3. 彻底杜绝局域网设备发现（mDNS/广播）、配对与传输通信。
     */
    const val ENABLE_NEARBY_SYNC: Boolean = false
}
