/*
 * Copyright 2023 RethinkDNS and its authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.bernaferrari.bravedns.service

import Logger
import Logger.LOG_TAG_PROXY
import com.bernaferrari.bravedns.database.AppInfo
import com.bernaferrari.bravedns.database.ProxyAppMappingRepository
import com.bernaferrari.bravedns.database.ProxyApplicationMapping
import com.celzero.firestack.backend.Backend
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

object ProxyManager : KoinComponent {

    private val db: ProxyAppMappingRepository by inject()

    const val ID_ORBOT_BASE = "ORBOT"
    const val ID_WG_BASE = "wg"
    const val ID_TCP_BASE = "TCP"
    const val ID_S5_BASE = "S5"
    const val ID_HTTP_BASE = "HTTP"
    const val ID_NONE = "SYSTEM" // no proxy
    const val ID_RPN_WIN = "RPN-WIN" // rpn win proxy

    const val TCP_PROXY_NAME = "Rethink-Proxy"
    const val ORBOT_PROXY_NAME = "Orbot"

    private val VALID_PROXY_ID_PREFIXES =
        listOf(
            ID_ORBOT_BASE,
            ID_WG_BASE,
            ID_TCP_BASE,
            ID_S5_BASE,
            ID_HTTP_BASE,
            ID_RPN_WIN
        )
    private val USER_SET_PROXY_ID_PREFIXES =
        listOf(
            ID_WG_BASE,
            ID_ORBOT_BASE,
            ID_S5_BASE,
            ID_HTTP_BASE
        )

    // we are using ProxyAppMapTuple instead of ProxyApplicationMapping for the pamSet as the equals
    // and hash method implementation is overridden and cannot be used for the pamSet
    data class ProxyAppMapTuple(val uid: Int, val packageName: String, val proxyId: String)

    // TODO: consider adding other proxy modes (e.g, Wireguard, Rethink, etc.)
    enum class ProxyMode(val value: Int) {
        SOCKS5(0),
        HTTP(1),
        ORBOT_SOCKS5(2),
        ORBOT_HTTP(3);

        companion object {
            fun get(v: Int?): ProxyMode? {
                if (v == null) return null
                return when (v) {
                    SOCKS5.value -> SOCKS5
                    HTTP.value -> HTTP
                    ORBOT_SOCKS5.value -> ORBOT_SOCKS5
                    ORBOT_HTTP.value -> ORBOT_HTTP
                    else -> null
                }
            }
        }

        fun isCustomSocks5(): Boolean {
            return this == SOCKS5
        }

        fun isCustomHttp(): Boolean {
            return this == HTTP
        }

        fun isOrbotSocks5(): Boolean {
            return this == ORBOT_SOCKS5
        }

        fun isOrbotHttp(): Boolean {
            return this == ORBOT_HTTP
        }
    }

    private val cache = ProxyMappingCache<ProxyAppMapTuple>()
    private val pamSet: Set<ProxyAppMapTuple> get() = cache.snapshot

    private suspend fun rows(): Set<ProxyAppMapTuple> =
        db.getApps().mapTo(linkedSetOf()) { ProxyAppMapTuple(it.uid, it.packageName, it.proxyId) }

    private suspend fun writeAndReload(write: suspend () -> Unit): Int = cache.update {
        write()
        rows()
    }

    suspend fun load(): Int = cache.update { rows() }

    fun getProxyIdForApp(uid: Int): String {
        return pamSet.asSequence()
            .filter { it.uid == uid }
            .map { it.proxyId }
            .firstOrNull { it.isNotEmpty() } ?: ID_NONE
    }

    // get the proxy id for the app, if not found return the default proxy id.
    // proxyId cannot be empty.
    suspend fun updateProxyIdForApp(uid: Int, nonEmptyProxyId: String, proxyName: String) {
        if (!isValidProxyPrefix(nonEmptyProxyId)) {
            Logger.e(LOG_TAG_PROXY, "cannot update $nonEmptyProxyId; setNoProxyForApp instead?")
            return
        }

        writeAndReload { db.updateProxyIdForApp(uid, nonEmptyProxyId, proxyName) }
    }

    suspend fun updateProxyIdForPackage(
        uid: Int,
        packageName: String,
        nonEmptyProxyId: String,
        proxyName: String
    ) {
        if (!isValidProxyPrefix(nonEmptyProxyId)) {
            Logger.e(LOG_TAG_PROXY, "cannot update $nonEmptyProxyId; setNoProxyForPackage instead?")
            return
        }

        writeAndReload { db.updateProxyIdForPackage(uid, packageName, nonEmptyProxyId, proxyName) }
    }

    fun trackedApps(): MutableSet<FirewallManager.AppInfoTuple> {
        return pamSet.map { FirewallManager.AppInfoTuple(it.uid, it.packageName) }.toMutableSet()
    }

    suspend fun setProxyIdForAllApps(proxyId: String, proxyName: String) {
        // ID_NONE or empty proxy-id is not allowed; see removeProxyForAllApps()
        if (!isValidProxyPrefix(proxyId)) {
            Logger.e(LOG_TAG_PROXY, "Invalid proxy id: $proxyId")
            return
        }
        writeAndReload { db.updateProxyForAllApps(proxyId, proxyName) }
        Logger.i(LOG_TAG_PROXY, "added all apps to proxy: $proxyId")
    }

    suspend fun updateProxyNameForProxyId(proxyId: String, proxyName: String) {
        // pamSet does not store proxy-name, so nothing to update there
        writeAndReload { db.updateProxyNameForProxyId(proxyId, proxyName) }
    }

    suspend fun setProxyIdForUnselectedApps(proxyId: String, proxyName: String) {
        // ID_NONE or empty proxy-id is not allowed
        if (!isValidProxyPrefix(proxyId)) {
            Logger.e(LOG_TAG_PROXY, "Invalid proxy id: $proxyId")
            return
        }
        writeAndReload { db.updateProxyForUnselectedApps(proxyId, proxyName) }
        Logger.i(LOG_TAG_PROXY, "added unselected apps to interface: $proxyId")
    }

    suspend fun getAllSelectedApps(): Set<ProxyAppMapTuple> {
        // return all apps that are part of some proxy
        return pamSet.filter { it.proxyId != "" }
            .map { ProxyAppMapTuple(it.uid, it.packageName, it.proxyId) }
            .toSet()
    }

    suspend fun getAppsCountForProxy(proxyId: String): Int {
        // return the count of apps that are part of the proxy
        return pamSet.count { it.proxyId == proxyId }
    }

    suspend fun setNoProxyForApp(uid: Int) {
        val noProxy = ""
        writeAndReload { db.updateProxyIdForApp(uid, noProxy, noProxy) }
    }

    suspend fun setNoProxyForPackage(uid: Int, packageName: String) {
        val noProxy = ""
        writeAndReload { db.updateProxyIdForPackage(uid, packageName, noProxy, noProxy) }
    }

    suspend fun setNoProxyForAllApps() {
        val noProxy = ""
        Logger.i(LOG_TAG_PROXY, "Removing all apps from proxy")
        writeAndReload { db.updateProxyForAllApps(noProxy, noProxy) }
    }

    suspend fun removeProxyId(proxyId: String) {
        Logger.i(LOG_TAG_PROXY, "Removing all apps from proxy with id: $proxyId")
        writeAndReload { db.removeAllAppsForProxy(proxyId) }
    }

    suspend fun deleteApps(m: Collection<FirewallManager.AppInfoTuple>) {
        m.forEach { deleteApp(it.uid, it.packageName) }
    }

    suspend fun addApps(m: Collection<AppInfo?>) {
        m.forEach { addNewApp(it) }
    }

    suspend fun updateApps(m: Collection<FirewallManager.AppInfoTuple>) {
        m.forEach {
            val newInfo = FirewallManager.getAppInfoByPackage(it.packageName) ?: return@forEach
            updateApp(it.uid, newInfo.uid, it.packageName)
        }
    }

    suspend fun addApp(appInfo: AppInfo?) {
        addNewApp(appInfo)
    }

    suspend fun updateApp(oldUid: Int, newUid: Int, packageName: String) {
        if (oldUid != newUid) {
            writeAndReload { db.updateUidForApp(oldUid, newUid, packageName) }
        }
    }

    suspend fun purgeDupsBeforeRefresh() {
        writeAndReload { db.dedupeByUidAndPackage() }
    }

    suspend fun addNewApp(appInfo: AppInfo?, proxyId: String = "", proxyName: String = "") {
        if (appInfo == null) {
            Logger.e(LOG_TAG_PROXY, "AppInfo is null, cannot add to proxy")
            return
        }
        val pam =
            ProxyApplicationMapping(
                uid = appInfo.uid,
                packageName = appInfo.packageName,
                appName = appInfo.appName,
                proxyName = proxyName,
                isActive = true,
                proxyId = proxyId
            )
        cache.update { old ->
            if (old.any { it.uid == pam.uid && it.packageName == pam.packageName }) {
                old
            } else {
                val existing = db.mappingsForPackage(pam.uid, pam.packageName)
                if (existing.isNotEmpty()) {
                    old + existing.map { ProxyAppMapTuple(it.uid, it.packageName, it.proxyId) }
                } else {
                    db.insert(pam)
                    old + ProxyAppMapTuple(pam.uid, pam.packageName, pam.proxyId)
                }
            }
        }
        Logger.i(LOG_TAG_PROXY, "Adding app for mapping: ${pam.appName}, ${pam.uid}")
    }

    suspend fun deleteApp(uid: Int, packageName: String) {
        cache.update { old ->
            db.deleteApp(uid, packageName)
            old.filterNot { it.uid == uid && it.packageName == packageName }.toSet()
        }
        Logger.i(LOG_TAG_PROXY, "deleting app for mapping: $uid, $packageName")
    }

    suspend fun deleteAppIfNeeded(uid: Int, packageName: String) {
        val fm = FirewallManager.getAppInfoByPackage(packageName)
        // if there is no app info for the package, then delete the app from the mapping
        if (fm == null) {
            deleteApp(uid, packageName)
            return
        } else {
            // the app can be tombstoned, so do not delete the app from the mapping
            Logger.i(LOG_TAG_PROXY, "deleteAppIfNeeded: app($uid, $packageName) is available in firewall manager, not deleting, tombstone: ${fm.tombstoneTs}")
        }
    }

    suspend fun deleteAppByPkgName(packageName: String) {
        cache.update { old ->
            db.deleteAppByPkgName(packageName)
            old.filterNot { it.packageName == packageName }.toSet()
        }
        Logger.i(LOG_TAG_PROXY, "deleting app for mapping by package name: $packageName")
    }

    suspend fun clear() {
        cache.update {
            db.deleteAll()
            emptySet()
        }
        Logger.d(LOG_TAG_PROXY, "deleting all apps for mapping")
    }

    suspend fun tombstoneApp(oldUid: Int) {
        // tombstone the app in the database and reload the cache
        val newUid = if (oldUid > 0) -1 * oldUid else oldUid // negative uid to indicate tombstone app
        if (newUid == oldUid) {
            Logger.w(LOG_TAG_PROXY, "no change in uid, not tombstoning: $oldUid")
            return
        }
        cache.update {
            db.tombstoneApp(oldUid, newUid)
            rows()
        }
        Logger.i(LOG_TAG_PROXY, "tombstoning app for mapping: $oldUid, $newUid")
    }

    fun isAnyAppSelected(proxyId: String): Boolean {
        return pamSet.any { it.proxyId == proxyId }
    }

    fun getProxyIdsForApp(uid: Int): Set<String> {
        return pamSet.asSequence()
            .filter { it.uid == uid && it.proxyId.isNotEmpty() }
            .map { it.proxyId }
            .toSet()
    }

    fun getProxyIdsForApp(uid: Int, packageName: String): Set<String> {
        return pamSet.asSequence()
            .filter { it.uid == uid && it.packageName == packageName && it.proxyId.isNotEmpty() }
            .map { it.proxyId }
            .toSet()
    }

    private fun isValidProxyPrefix(pid: String): Boolean {
        if (pid.isEmpty() || pid == ID_NONE) return false
        return hasKnownPrefix(pid, VALID_PROXY_ID_PREFIXES)
    }

    fun getAppCountForProxy(proxyId: String): Int {
        return pamSet.count { it.proxyId == proxyId }
    }

    fun isNotLocalAndRpnProxy(ipnProxyId: String): Boolean {
        if (ipnProxyId.isEmpty()) return false
        // check if the proxy id is not the base, block, exit, auto or ingress
        // all these are special cases and should not be considered as proxied traffic
        return ipnProxyId != Backend.Base &&
            ipnProxyId != Backend.Block &&
            ipnProxyId != Backend.Exit &&
            ipnProxyId != Backend.Auto &&
            ipnProxyId != Backend.Ingress &&
            !ipnProxyId.endsWith(Backend.RPN)
    }

    fun isAnyUserSetProxy(proxyId: String): Boolean {
        return hasKnownPrefix(proxyId, USER_SET_PROXY_ID_PREFIXES) ||
            proxyId.endsWith(Backend.RPN)
    }

    private fun hasKnownPrefix(proxyId: String, prefixes: List<String>): Boolean {
        return prefixes.any { proxyId.startsWith(it) }
    }

    fun isRpnProxy(ipnProxyId: String): Boolean {
        if (ipnProxyId.isEmpty()) return false
        // check if the proxy id is not the base, block, exit, auto or ingress
        // all these are special cases and should not be considered as proxied traffic
        return ipnProxyId.endsWith(Backend.RPN) || ipnProxyId == Backend.Auto
    }

    fun stats(): String {
        val sb = StringBuilder()
        sb.append("   apps: ${pamSet.size}\n")
        sb.append("   wg: ${WireguardManager.getNumberOfMappings()}\n")
        sb.append("   active wgs: ${WireguardManager.getActiveWgCount()}\n")
        sb.append("   isOneWgActive: ${WireguardManager.oneWireGuardEnabled()}\n")

        return sb.toString()
    }
}
