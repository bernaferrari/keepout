package com.bernaferrari.bravedns.service

import com.bernaferrari.bravedns.util.Constants.Companion.UID_EVERYBODY
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnDnsQueryRouterDnsModeTest {
    @Test
    fun dnsModeDomainRuleUsesCallbackForAppAndEverybody() {
        val seen = mutableListOf<Pair<String, Int>>()
        val rule: (String, Int) -> Pair<DomainRulesManager.Status, String?> = { domain, uid ->
            seen += domain to uid
            val status = when (uid) {
                1000, UID_EVERYBODY -> DomainRulesManager.Status.BLOCK
                else -> DomainRulesManager.Status.NONE
            }
            status to null
        }

        assertEquals(
            DomainRulesManager.Status.BLOCK,
            selectDnsModeDomainRule(1000, "sub.example.com", rule)?.first
        )
        assertTrue(seen.contains("sub.example.com" to 1000))

        seen.clear()
        assertEquals(
            DomainRulesManager.Status.BLOCK,
            selectDnsModeDomainRule(2000, "sub.example.com", rule)?.first
        )
        assertTrue(seen.contains("sub.example.com" to UID_EVERYBODY))
    }
}
