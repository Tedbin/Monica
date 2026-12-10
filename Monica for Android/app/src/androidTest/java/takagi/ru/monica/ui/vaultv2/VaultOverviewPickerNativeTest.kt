package takagi.ru.monica.ui.vaultv2

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.Date
import kotlin.system.measureNanoTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import takagi.ru.monica.data.ItemType
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.SecureItem
import takagi.ru.monica.data.model.BankCardData
import takagi.ru.monica.data.model.CardWalletDataCodec
import takagi.ru.monica.rustcore.RustVaultPickerCore

@RunWith(AndroidJUnit4::class)
class VaultOverviewPickerNativeTest {
    private val sources = listOf(
        VaultOverviewSource("local", "Personal", "Monica"),
        VaultOverviewSource("bitwarden:2", "Work", "Bitwarden"),
        VaultOverviewSource("keepass:3", "Locked", "KeePass", locked = true),
        VaultOverviewSource("mdbx:4", "Project", "MDBX"),
    )
    private val scopes = listOf(
        VaultOverviewScope.All,
        VaultOverviewScope.Local,
        VaultOverviewScope.Bitwarden(2),
        VaultOverviewScope.KeePass(3),
        VaultOverviewScope.Mdbx(4),
        VaultOverviewScope.KeePass(404),
    )

    private fun login(id: Long, title: String, username: String, vault: Long? = null): VaultV2Item {
        val entry = PasswordEntry(
            id = id,
            title = title,
            username = username,
            password = "",
            website = "",
            bitwardenVaultId = vault,
            createdAt = Date(10),
        )
        return VaultV2Item(
            key = "password:$id",
            type = VaultV2ItemType.PASSWORD,
            title = title,
            subtitle = username,
            isFavorite = false,
            sortKey = title,
            searchableValues = emptyList(),
            passwordEntry = entry,
        )
    }

    private fun rows(count: Int): List<VaultV2Item> = List(count) { index ->
        val title = if (index % 7 == 0) "日常卡 招商银行 München АЛИСА" else "Account $index"
        val entry = PasswordEntry(
            id = index.toLong(),
            title = title,
            username = "user$index@example.test",
            password = "",
            website = "",
            bitwardenVaultId = if (index % 4 == 1) 2 else null,
            keepassDatabaseId = if (index % 4 == 2) 3 else null,
            mdbxDatabaseId = if (index % 4 == 3) 4 else null,
            createdAt = Date(10),
        )
        VaultV2Item(
            key = "password:$index",
            type = VaultV2ItemType.PASSWORD,
            title = title,
            subtitle = entry.username,
            isFavorite = false,
            sortKey = title,
            searchableValues = emptyList(),
            passwordEntry = entry,
        )
    }

    private fun prepare(
        items: List<VaultV2Item>,
        native: Boolean,
        priorityIdentities: List<String> = emptyList(),
    ): OverviewPickerIndex = OverviewPickerPreparer(
        nativeThreshold = if (native) 0 else Int.MAX_VALUE,
        openNative = if (native) RustVaultPickerCore::open else { _: ByteArray -> null },
    ).prepare(OverviewPickerRequest(items, sources, cards = null, priorityIdentities = priorityIdentities))

    @Test fun realJniMatchesFallbackForUnicodeAccountsAndEveryDatabaseAndReleasesItsIndex() {
        for (size in listOf(0, 1, 64, 512, 4096)) {
            val items = rows(size)
            prepare(items, native = true).use { nativeIndex ->
                prepare(items, native = false).use { kotlinIndex ->
                    assertTrue(nativeIndex.usesNative)
                    for (query in listOf("", "   ", "  USER1@  ", "招商", "MÜNCHEN", "АЛИСА", "•••• 12", "not-found")) {
                        for (scope in scopes) {
                            assertEquals(
                                "$size/$query/$scope",
                                kotlinIndex.filter(query, scope),
                                nativeIndex.filter(query, scope),
                            )
                        }
                    }
                    nativeIndex.close()
                    assertFalse(nativeIndex.usesNative)
                    assertEquals(kotlinIndex.filter("user", VaultOverviewScope.All),
                        nativeIndex.filter("user", VaultOverviewScope.All))
                }
            }
        }
    }

    @Test fun indexCreationAndSearchAreRefusedOnTheAnimationThread() {
        val items = rows(512)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            OverviewPickerPreparer(nativeThreshold = 0).prepare(
                OverviewPickerRequest(items, sources, cards = null)
            ).use { index ->
                assertFalse(index.usesNative)
                assertTrue(index.filter("account", VaultOverviewScope.All).isNotEmpty())
            }
        }
    }

    @Test fun priorityPrefixKeepsNativeSearchAndDatabaseMappingCorrect() {
        val items = rows(1024)
        // All three are in accessible sources and match "ACCOUNT"; the KeePass source
        // above is deliberately locked, so its rows never enter the picker index.
        val frequent = listOf(items[1023], items[1], items[3])
        prepare(items, native = true, priorityIdentities = frequent.map { it.overviewIdentity() }).use { picker ->
            assertTrue(picker.usesNative)
            assertEquals(frequent, picker.filter("ACCOUNT", VaultOverviewScope.All).take(3).map { it.item })
            prepare(items, native = false, priorityIdentities = frequent.map { it.overviewIdentity() }).use { fallback ->
                for (query in listOf("", "  ACCOUNT  ", "user1024@", "101", "missing")) {
                    for (scope in scopes) {
                        assertEquals("$query/$scope", fallback.filter(query, scope), picker.filter(query, scope))
                    }
                }
            }
            assertEquals(listOf(items.last()), picker.filter("user1023@", VaultOverviewScope.Mdbx(4)).map { it.item })
            assertTrue(picker.filter("user1023@", VaultOverviewScope.Local).isEmpty())
        }
    }

    @Test fun measuresCachedSearchIncludingJniValidationAndResultMapping() {
        val results = JSONArray()
        for (size in listOf(64, 512, 1000, 10_000, 50_000)) {
            val items = rows(size)
            var nativeIndex: OverviewPickerIndex? = null
            val buildMs = measureNanoTime {
                nativeIndex = prepare(items, native = true)
            } / 1_000_000.0
            nativeIndex!!.use { nativePicker ->
                prepare(items, native = false).use { kotlinPicker ->
                    val queries = listOf("USER1", "招商", "missing", "account")
                    fun median(native: Boolean, scope: VaultOverviewScope): Double {
                        fun search(index: Int) = if (native) {
                            nativePicker.filter(queries[index % queries.size], scope)
                        } else {
                            kotlinPicker.filter(queries[index % queries.size], scope)
                        }
                        repeat(12) { search(it) }
                        return List(40) { index -> measureNanoTime { search(index) } / 1_000_000.0 }.sorted()[20]
                    }
                    results.put(JSONObject().put("rows", size).put("nativeIndexBuildMs", buildMs)
                        .put("kotlinAllMs", median(false, VaultOverviewScope.All))
                        .put("rustAllMs", median(true, VaultOverviewScope.All))
                        .put("kotlinScopeMs", median(false, VaultOverviewScope.Local))
                        .put("rustScopeMs", median(true, VaultOverviewScope.Local)))
                }
            }
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.getExternalFilesDir("overview-verification"), "vault-picker-performance.json")
            .writeText(results.toString(2))
    }

    @Test fun overviewSearchUsesTheNativeIndexForMixedItemsAndPreservesDatabaseScope() {
        val logins = rows(1024)
        val bank = SecureItem(
            id = 2048,
            title = "Everyday card",
            itemType = ItemType.BANK_CARD,
            itemData = CardWalletDataCodec.encodeBankCardData(BankCardData(
                cardNumber = "4111111111115678",
                bankName = "München Bank",
                cardholderName = "DEMO",
                expiryMonth = "09",
                expiryYear = "2030",
            )),
        )
        val card = VaultV2Item(
            key = "bank_card:2048",
            type = VaultV2ItemType.BANK_CARD,
            title = bank.title,
            subtitle = "",
            isFavorite = false,
            sortKey = "2048",
            searchableValues = emptyList(),
            secureItem = bank,
        )
        val items = logins + card
        prepare(items, native = true).use { index ->
            assertTrue("The overview must use Rust above the native threshold", index.usesNative)
            prepare(items, native = false).use { fallback ->
                for (query in listOf("", "USER1024@", "MÜNCHEN", "5678", "not-found")) {
                    for (scope in scopes) {
                        assertEquals("$query/$scope", fallback.filter(query, scope), index.filter(query, scope))
                    }
                }
            }
            assertEquals(listOf(card), index.filter("5678", VaultOverviewScope.Local).map { it.item })
            assertTrue(index.filter("5678", VaultOverviewScope.Bitwarden(2)).isEmpty())
        }
    }
}
