package takagi.ru.monica.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordWebsiteCodecTest {

    @Test
    fun parse_splitsCommaAndNewlineSeparatedUrls() {
        assertEquals(
            listOf("https://a.example", "https://b.example"),
            PasswordWebsiteCodec.parse("https://a.example\nhttps://b.example"),
        )
        assertEquals(
            listOf("https://a.example", "https://b.example", "https://c.example"),
            PasswordWebsiteCodec.parse("https://a.example, https://b.example\r\nhttps://c.example"),
        )
    }

    @Test
    fun isUrlLike_detectsUrlsAccurately() {
        assertTrue(PasswordWebsiteCodec.isUrlLike("http://192.168.1.100:8080/login"))
        assertTrue(PasswordWebsiteCodec.isUrlLike("https://github.com"))
        assertTrue(PasswordWebsiteCodec.isUrlLike("192.168.1.1:80"))
        assertTrue(PasswordWebsiteCodec.isUrlLike("localhost:3000"))
        assertTrue(PasswordWebsiteCodec.isUrlLike("nas.local:5000"))
        assertTrue(PasswordWebsiteCodec.isUrlLike("example.com"))

        // 用户自定义标题，不应被误判为 URL
        assertFalse(PasswordWebsiteCodec.isUrlLike("群晖NAS"))
        assertFalse(PasswordWebsiteCodec.isUrlLike("家庭路由器"))
        assertFalse(PasswordWebsiteCodec.isUrlLike("My Personal Account"))
        assertFalse(PasswordWebsiteCodec.isUrlLike("OpenWrt 管理后台"))
        assertFalse(PasswordWebsiteCodec.isUrlLike(""))
    }

    @Test
    fun formatFriendlyHost_preservesNonStandardPortsForLanServices() {
        // 局域网服务 IP 相同，不同端口号必须完整保留
        assertEquals("192.168.1.100:8080", PasswordWebsiteCodec.formatFriendlyHost("http://192.168.1.100:8080/login?ref=123"))
        assertEquals("192.168.1.100:9000", PasswordWebsiteCodec.formatFriendlyHost("http://192.168.1.100:9000/#/dashboard"))
        assertEquals("192.168.1.100:3000", PasswordWebsiteCodec.formatFriendlyHost("http://192.168.1.100:3000/"))

        // localhost 与 .local 域名
        assertEquals("localhost:3000", PasswordWebsiteCodec.formatFriendlyHost("http://localhost:3000/api"))
        assertEquals("nas.local:5000", PasswordWebsiteCodec.formatFriendlyHost("http://nas.local:5000/webman/index.cgi"))

        // 公网带非标端口
        assertEquals("git.corp.net:8443", PasswordWebsiteCodec.formatFriendlyHost("https://git.corp.net:8443/users/sign_in"))
    }

    @Test
    fun formatFriendlyHost_hidesDefaultPortsAndGenericLoginPaths() {
        // http 80 与 https 443 默认端口静默隐藏
        assertEquals("github.com", PasswordWebsiteCodec.formatFriendlyHost("https://github.com/login?return_to=xxx"))
        assertEquals("github.com", PasswordWebsiteCodec.formatFriendlyHost("https://github.com:443/session"))
        assertEquals("example.com", PasswordWebsiteCodec.formatFriendlyHost("http://example.com:80/index.html"))
        assertEquals("google.com", PasswordWebsiteCodec.formatFriendlyHost("https://www.google.com/"))
    }

    @Test
    fun formatFriendlyHost_preservesMeaningfulPathsForLanWithoutCustomPort() {
        // 局域网反代服务在 80/443 下通过路径区分
        assertEquals("192.168.1.1/openwrt", PasswordWebsiteCodec.formatFriendlyHost("http://192.168.1.1/openwrt/luci/"))
        assertEquals("192.168.1.100/nextcloud", PasswordWebsiteCodec.formatFriendlyHost("http://192.168.1.100/nextcloud/login"))

        // 通用登录页路径被过滤
        assertEquals("192.168.1.1", PasswordWebsiteCodec.formatFriendlyHost("http://192.168.1.1/login"))
    }

    @Test
    fun formatDisplayTitle_handlesVariousScenarios() {
        // 1. 标题为 URL，提纯为友好 Host
        assertEquals(
            "192.168.1.100:8080",
            PasswordWebsiteCodec.formatDisplayTitle("http://192.168.1.100:8080/login", "http://192.168.1.100:8080")
        )
        assertEquals(
            "github.com",
            PasswordWebsiteCodec.formatDisplayTitle("https://github.com/login", "https://github.com")
        )

        // 2. 标题为空，兜底用网址提纯
        assertEquals(
            "192.168.1.100:9000",
            PasswordWebsiteCodec.formatDisplayTitle("", "http://192.168.1.100:9000")
        )

        // 3. 用户自定义语义化标题，100% 保持原样不篡改
        assertEquals(
            "家庭NAS服务器",
            PasswordWebsiteCodec.formatDisplayTitle("家庭NAS服务器", "http://192.168.1.100:5000")
        )
        assertEquals(
            "公司GitLab",
            PasswordWebsiteCodec.formatDisplayTitle("公司GitLab", "https://git.corp.net:8443")
        )
    }

    @Test
    fun formatDisplayWebsiteSummary_splitsMainAndExtraCount() {
        val single = "http://192.168.1.100:8080"
        val (friendly1, count1) = PasswordWebsiteCodec.formatDisplayWebsiteSummary(single)
        assertEquals("192.168.1.100:8080", friendly1)
        assertEquals(0, count1)

        val multiple = "http://192.168.1.100:5000, https://nas.mydomain.me:5000, https://sub.nas.org"
        val (friendly2, count2) = PasswordWebsiteCodec.formatDisplayWebsiteSummary(multiple)
        assertEquals("192.168.1.100:5000", friendly2)
        assertEquals(2, count2)
    }
}
