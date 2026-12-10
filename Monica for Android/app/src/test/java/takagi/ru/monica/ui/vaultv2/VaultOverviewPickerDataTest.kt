package takagi.ru.monica.ui.vaultv2

import java.util.Date
import org.junit.Assert.*
import org.junit.Test
import takagi.ru.monica.data.ItemType
import takagi.ru.monica.data.PasswordEntry
import takagi.ru.monica.data.SecureItem
import takagi.ru.monica.data.model.BankCardData
import takagi.ru.monica.data.model.CardBrand
import takagi.ru.monica.data.model.CardWalletDataCodec

class VaultOverviewPickerDataTest {
    private val sources = listOf(VaultOverviewSource("local", "Personal", "Monica"),
        VaultOverviewSource("bitwarden:2", "Work", "Bitwarden"),
        VaultOverviewSource("keepass:3", "Locked", "KeePass", locked = true))

    private fun card(id: Long, bank: String, number: String, vault: Long? = null): VaultV2Item {
        val item = SecureItem(id = id, title = "Everyday", itemType = ItemType.BANK_CARD, createdAt = Date(10),
            bitwardenVaultId = vault, itemData = CardWalletDataCodec.encodeBankCardData(BankCardData(
                cardNumber = number, cardholderName = "Private holder", bankName = bank, cvv = "private-cvv",
                expiryMonth = "01", expiryYear = "2030", pin = "private-pin")))
        return VaultV2Item("bank_card:$id", VaultV2ItemType.BANK_CARD, item.title, "private notes", false, "$id",
            listOf("private searchable value"), secureItem = item)
    }

    private fun password(id: Long, username: String, vault: Long? = null) = buildVaultV2PasswordItems(listOf(
        PasswordEntry(id = id, title = "GitHub", username = username, password = "private-password", website = "",
            notes = "private-notes", bitwardenVaultId = vault, createdAt = Date(10)),
    )).single()

    private fun prepare(
        items: List<VaultV2Item>,
        sources: List<VaultOverviewSource> = this.sources,
        cards: Boolean?,
        priorityIdentities: List<String> = emptyList(),
        decrypt: ((String) -> String)? = null,
        nativeThreshold: Int = OVERVIEW_PICKER_NATIVE_THRESHOLD,
        openNative: (ByteArray) -> Long? = { null },
        filterNative: (Long, String, Int) -> IntArray? = { _, _, _ -> null },
        closeNative: (Long) -> Unit = {},
    ): OverviewPickerIndex = OverviewPickerPreparer(
        decrypt = decrypt,
        nativeThreshold = nativeThreshold,
        openNative = openNative,
        filterNative = filterNative,
        closeNative = closeNative,
    ).prepare(OverviewPickerRequest(items, sources, cards, priorityIdentities))

    @Test fun bankMetadataAndAccountSearchDistinguishDuplicateTitlesWithoutIndexingSecrets() {
        val cards = listOf(card(1, "招商银行", "6222021234561234"), card(2, "Work Bank", "4111111111114321", vault = 2))
        prepare(cards, cards = true).use { picker ->
            assertEquals("招商银行 · Private holder", picker.entries[0].detail)
            assertEquals("1234", picker.entries[0].cardLast4)
            assertEquals(CardBrand.UNIONPAY, picker.entries[0].cardBrand)
            assertEquals(CardBrand.VISA, picker.entries[1].cardBrand)
            assertEquals(listOf(cards[0]), picker.filter("招商", VaultOverviewScope.All).map { it.item })
            assertEquals(listOf(cards[1]), picker.filter(" 4321 ", VaultOverviewScope.Bitwarden(2)).map { it.item })
            assertTrue(picker.filter("4321", VaultOverviewScope.Local).isEmpty())
            val indexedText = picker.entries.joinToString("\u0000") { it.searchText }
            listOf("6222021234561234", "4111111111114321", "private-cvv", "private-pin", "Private holder", "private notes")
                .forEach { assertFalse("Unexpected field: $it", indexedText.contains(it, ignoreCase = true)) }
        }
        val passwords = listOf(password(1, "Alice@example.test"), password(2, "MÜNCHEN.АЛИСА", 2))
        prepare(passwords, cards = false).use { picker ->
            assertEquals("Alice@example.test", picker.entries.first().detail)
            assertEquals(listOf(passwords[0]), picker.filter("ALICE@", VaultOverviewScope.All).map { it.item })
            assertEquals(listOf(passwords[1]), picker.filter("münchen.алиса", VaultOverviewScope.All).map { it.item })
            assertTrue(picker.filter("private", VaultOverviewScope.All).isEmpty())
        }
    }

    @Test fun preparationSeparatesWalletTypesAndSkipsLockedUnknownAndDuplicateItems() {
        val password = password(1, "alice")
        val locked = password(2, "locked").let { it.copy(passwordEntry = it.passwordEntry!!.copy(keepassDatabaseId = 3)) }
        val unknown = password(3, "unknown", vault = 99)
        val bank = card(4, "Bank", "4111111111111234")
        val document = bank.copy(key = "document:5", type = VaultV2ItemType.DOCUMENT,
            secureItem = bank.secureItem!!.copy(id = 5, itemType = ItemType.DOCUMENT))
        val address = bank.copy(key = "billing_address:6", type = VaultV2ItemType.BILLING_ADDRESS,
            secureItem = bank.secureItem!!.copy(id = 6, itemType = ItemType.BILLING_ADDRESS))
        val note = bank.copy(key = "note:7", title = "A note", type = VaultV2ItemType.NOTE, subtitle = "private-note-body",
            secureItem = bank.secureItem!!.copy(id = 7, itemType = ItemType.NOTE))
        val items = listOf(password, bank, locked, unknown, document, address, note, bank)
        prepare(items, cards = true).use {
            assertEquals(listOf(bank, document, address), it.entries.map(OverviewPickerEntry::item))
            assertTrue(it.filter("", VaultOverviewScope.KeePass(3)).isEmpty())
            assertTrue(it.filter("", VaultOverviewScope.KeePass(404)).isEmpty())
        }
        prepare(items, cards = false).use {
            assertEquals(listOf(password, note), it.entries.map(OverviewPickerEntry::item))
            assertTrue(it.filter("private-note-body", VaultOverviewScope.All).isEmpty())
            assertEquals(listOf(note), it.filter("a note", VaultOverviewScope.All).map(OverviewPickerEntry::item))
        }
    }

    @Test fun damagedCardsStillAppearAndInvalidNativeIndicesCannotSelectAnotherDatabase() {
        val good = card(1, "Bank", "4111111111111234")
        val damaged = good.copy(key = "bank_card:2", secureItem = good.secureItem!!.copy(id = 2, itemData = "damaged"))
        val remote = card(3, "Work", "4111111111119876", vault = 2)
        prepare(listOf(good, damaged, remote), cards = true).use {
            assertEquals(3, it.entries.size)
            assertEquals(CardBrand.UNKNOWN, it.entries[1].cardBrand)
        }
        listOf(intArrayOf(-1), intArrayOf(3), intArrayOf(1, 0), intArrayOf(0, 0), intArrayOf(2)).forEach { bad ->
            prepare(
                listOf(good, damaged, remote),
                cards = true,
                nativeThreshold = 0,
                openNative = { 7L },
                filterNative = { _, _, _ -> bad },
            ).use {
                assertTrue(it.usesNative)
                assertEquals(listOf(good), it.filter("1234", VaultOverviewScope.Local).map(OverviewPickerEntry::item))
            }
        }
    }

    @Test fun overviewSearchIncludesEveryItemTypeWithoutLeakingLockedDatabasesOrSecrets() {
        val login = password(1, "alice@example.test")
        val bank = card(2, "Alice Bank", "4111111111111234")
        val work = password(3, "alice-work", vault = 2)
        val locked = password(4, "alice-locked").let {
            it.copy(passwordEntry = it.passwordEntry!!.copy(keepassDatabaseId = 3))
        }
        prepare(listOf(login, bank, work, locked, bank), cards = null).use { index ->
            assertEquals(listOf(login, bank, work), index.filter("alice", VaultOverviewScope.All).map { it.item })
            assertEquals(listOf(login, bank), index.filter("alice", VaultOverviewScope.Local).map { it.item })
            assertEquals(listOf(work), index.filter("alice", VaultOverviewScope.Bitwarden(2)).map { it.item })
            assertTrue(index.filter("alice", VaultOverviewScope.KeePass(3)).isEmpty())
            assertTrue(index.filter("private", VaultOverviewScope.All).isEmpty())
            assertTrue(index.filter("4111111111111234", VaultOverviewScope.All).isEmpty())
        }
    }

    @Test fun cachedPreparationSurvivesRepeatedQueriesAndNativeUnavailability() {
        var opens = 0
        var decodes = 0
        val card = card(1, "Bank", "4111111111111234")
        prepare(
            listOf(card),
            cards = true,
            decrypt = { decodes++; it },
            nativeThreshold = 0,
            openNative = { opens++; null },
        ).use {
            repeat(10) { _ ->
                assertEquals(1, it.filter("BANK", VaultOverviewScope.All).size)
                assertEquals(0, it.filter("missing", VaultOverviewScope.Local).size)
            }
            assertEquals(1, opens)
            assertEquals(1, decodes)
            assertSame(it.entries[0], it.filter("1234", VaultOverviewScope.Local).single())
        }
    }

    @Test fun existingFrequentEntriesLeadBothPickersInOrderAcrossSearchAndDatabaseFilters() {
        val groups = listOf(
            false to listOf(password(1, "alice"), password(2, "bob"), password(3, "alice-work", vault = 2), password(4, "alice-other")),
            true to listOf(card(1, "Bank", "4111111111110001"), card(2, "Other", "4111111111110002"),
                card(3, "Work Bank", "4111111111110003", vault = 2), card(4, "Second Bank", "4111111111110004")),
        )
        for ((wallet, items) in groups) {
            val pinned = items[2].overviewIdentity()
            val recommended = items[1].overviewIdentity()
            val priorities = listOf(pinned, "missing", recommended, pinned)
            var opens = 0
            prepare(
                items + items[2],
                cards = wallet,
                priorityIdentities = priorities,
                nativeThreshold = 0,
                openNative = { opens++; null },
            ).use { picker ->
                assertEquals(listOf(items[2], items[1], items[0], items[3]), picker.entries.map { it.item })
                assertEquals(listOf(items[1], items[0], items[3]),
                    picker.filter("", VaultOverviewScope.Local).map { it.item })
                assertEquals(listOf(items[2]), picker.filter("", VaultOverviewScope.Bitwarden(2)).map { it.item })
                repeat(3) {
                    assertEquals(listOf(items[2], items[0], items[3]),
                        picker.filter(if (wallet) "BANK" else "ALICE", VaultOverviewScope.All).map { it.item })
                }
                assertTrue(picker.filter("", VaultOverviewScope.KeePass(3)).isEmpty())
                assertEquals(1, opens)
            }
        }
    }
}
