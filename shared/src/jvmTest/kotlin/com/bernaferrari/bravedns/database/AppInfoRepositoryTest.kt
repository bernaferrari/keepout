package com.bernaferrari.bravedns.database

import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

class AppInfoRepositoryTest {
    @Test
    fun tombstoneAppPassesOldAndNewUidInDaoOrder() = runBlocking {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        val dao = recordingDao(calls)
        val repository = AppInfoRepository(dao)

        repository.tombstoneApp(oldUid = 10, newUid = 20, packageName = "pkg", tombstoneTs = 30L)
        repository.tombstoneApp(oldUid = 11, newUid = 21, packageName = null, tombstoneTs = 31L)

        val withPackage = calls.single { it.first == "tombstoneApp" && it.second.size == 5 }.second
        assertEquals(10, withPackage[0])
        assertEquals(20, withPackage[1])
        assertEquals("pkg", withPackage[2])
        assertEquals(30L, withPackage[3])
        val withoutPackage = calls.single { it.first == "tombstoneApp" && it.second.size == 4 }.second
        assertEquals(11, withoutPackage[0])
        assertEquals(21, withoutPackage[1])
        assertEquals(31L, withoutPackage[2])
    }

    @Test
    fun deleteByPackageNameChunksLargeListsAndIgnoresEmptyLists() = runBlocking {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        val repository = AppInfoRepository(recordingDao(calls))

        repository.deleteByPackageName(emptyList())
        assertEquals(0, calls.size)

        repository.deleteByPackageName((1..501).map { "pkg$it" })
        val deleteCalls = calls.filter { it.first == "deleteByPackageName" }
        assertEquals(2, deleteCalls.size)
        assertEquals(listOf(500, 1), deleteCalls.map { (it.second.first() as List<*>).size })
    }

    @Test
    fun rethinkBypassMethodsForwardPackageName() = runBlocking {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        val repository = AppInfoRepository(recordingDao(calls))

        repository.setRethinkToBypassProxy("com.bernaferrari.keepout", true)
        repository.setRethinkToBypassDnsAndFirewall("com.bernaferrari.keepout")

        assertEquals(listOf("com.bernaferrari.keepout", true), calls[0].second)
        assertEquals(listOf("com.bernaferrari.keepout"), calls[1].second)
    }

    private fun recordingDao(calls: MutableList<Pair<String, List<Any?>>>): AppInfoDAO =
        Proxy.newProxyInstance(AppInfoDAO::class.java.classLoader, arrayOf(AppInfoDAO::class.java)) { _, method, args ->
            calls += method.name to args.orEmpty().dropLast(1)
            Unit
        } as AppInfoDAO
}
