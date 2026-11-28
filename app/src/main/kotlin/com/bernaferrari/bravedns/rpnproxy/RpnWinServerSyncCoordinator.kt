/*
 * Copyright 2025 RethinkDNS and its authors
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
package com.bernaferrari.bravedns.rpnproxy

import Logger
import Logger.LOG_TAG_PROXY
import com.bernaferrari.bravedns.database.CountryConfig
import com.bernaferrari.bravedns.database.CountryConfigRepository
import com.bernaferrari.bravedns.database.RpnProxyRepository
import com.bernaferrari.bravedns.service.VpnController
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds

private fun rethrowIfCancellation(error: Exception) {
    if (error is kotlinx.coroutines.CancellationException) throw error
}

@Suppress("TooGenericExceptionCaught")
internal class RpnWinServerSyncCoordinator(
    private val db: RpnProxyRepository,
    private val countryConfigRepo: CountryConfigRepository,
    private val entitlementStore: RpnWinEntitlementStore,
    private val registrationCoordinatorProvider: () -> WinRegistrationCoordinator,
    private val winServerControllerProvider: () -> RpnWinServerController,
    private val winRegistrationMutex: Mutex,
    private val serverKeyMeta: ConcurrentHashMap<String, RpnProxyManager.ServerKeyMeta>,
    private val winId: Int,
    private val autoServerId: String,
    private val autoCountryCode: String,
    private val ensureAutoServerExists: suspend () -> Unit,
    private val syncWinServers: suspend (Set<CountryConfig>) -> Unit,
    private val notifyServerAddedToTun: (String) -> Unit,
    private val emitRemovedServers: (List<CountryConfig>) -> Unit,
    private val tag: String,
) {
    suspend fun load(): Int {
        // need to read the filepath from database and load the file
        // there will be an entry in the database for each RPN proxy
        val rp = try {
            db.getAllProxies()
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$tag; init load, failed to get proxies from DB: ${e.message}", e)
            emptyList()
        }
        Logger.i(LOG_TAG_PROXY, "$tag; init load, db size: ${rp.size}")
        rp.forEach {
            try {
                if (it.configPath.isEmpty() && it.id != winId) {
                    Logger.w(LOG_TAG_PROXY, "$tag; load, config path is empty for ${it.name}")
                    return@forEach
                }

                if (it.id != winId && !File(it.configPath).exists()) { // WIN uses canonical internal paths
                    Logger.w(LOG_TAG_PROXY, "$tag; load, file not found: ${it.configPath} for ${it.name}")
                    return@forEach
                }
                when (it.id) {
                    winId -> {
                        // Canonical internal files are selected by the store, never by imported
                        // absolute DB paths. Fresh installs need no external-storage relocation.
                        val entitlement = entitlementStore.getWinEntitlement() ?: byteArrayOf()
                        val state = entitlementStore.getWinExistingData() ?: byteArrayOf()
                        Logger.i(LOG_TAG_PROXY, "$tag; load, WIN entitlement/state sizes: ${entitlement.size}/${state.size}")
                    }
                }
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                Logger.w(LOG_TAG_PROXY, "$tag; err loading rpn proxy: ${it.name}, ${e.message}")
            }
        }

        // Populate WIN servers cache from DB at startup
        try {
            // Ensure AUTO server exists in database
            ensureAutoServerExists()

            val dbServers = countryConfigRepo.getAllConfigs()
            winServerControllerProvider().replaceCache(dbServers)
            Logger.i(LOG_TAG_PROXY, "$tag; load: cached ${dbServers.size}, WIN servers from DB (AUTO server ensured)")
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.w(LOG_TAG_PROXY, "$tag; load: failed to cache WIN servers: ${e.message}")
        }

        return rp.size
    }

    suspend fun registerProxy(type: RpnProxyManager.RpnType): Boolean {
        // in case of update failure, call register with null
        when (type) {
            RpnProxyManager.RpnType.WIN -> {
                val ok = registrationCoordinatorProvider().register()
                if (!ok) return false
                // Fetch servers from API and sync to database and cache
                val (servers, removedSelectedIds) = fetchAndConstructWinLocations()
                if (servers.isEmpty()) {
                    Logger.w(LOG_TAG_PROXY, "$tag; no win servers found, retry")
                    retryLocationFetch()
                } else {
                    syncWinServers(servers)
                    // Notify about removed servers if any were selected
                    if (removedSelectedIds.isNotEmpty()) {
                        Logger.w(LOG_TAG_PROXY, "$tag; ${removedSelectedIds.size} selected servers were removed from the list")
                        // Notification will be shown by ServerSelectionFragment when it detects the change
                    }
                }
                return ok
            }
            else -> {
                Logger.e(LOG_TAG_PROXY, "$tag; err; invalid type for register: $type")
                return false
            }
        }
    }

    suspend fun retryLocationFetch() {
        for (i in 1..5) {
            Logger.i(LOG_TAG_PROXY, "$tag; retrying to fetch win properties, attempt: $i")
            val (servers, removedSelectedIds) = fetchAndConstructWinLocations()
            if (servers.isNotEmpty()) {
                Logger.i(LOG_TAG_PROXY, "$tag; win servers found after retry, attempt: $i, size: ${servers.size}")
                syncWinServers(servers)
                // Notify about removed servers if any were selected
                if (removedSelectedIds.isNotEmpty()) {
                    Logger.w(LOG_TAG_PROXY, "$tag; retryLocationFetch: ${removedSelectedIds.size} selected servers were removed")
                }
                break
            }
            delay(1000L.milliseconds)
        }
    }

    /**
     * Full update pipeline:
     *  1. Ask the tunnel to refresh and return updated WIN state bytes
     *     ([VpnController.updateWin]).
     *  2a. If the tunnel returns bytes → persist them with [updateWinConfigState].
     *  2b. If the tunnel returns null → fall back to [registerProxy] (full re-register).
     *     If that also fails return null so callers can show an error.
     *  3. Fetch server locations from the tunnel ([fetchAndConstructWinLocations]).
     *     If empty, retry up to 3 times with 1 s back-off.
     *  4. Sync fetched locations to DB + in-memory cache ([syncWinServers]).
     *  5. Re-add every currently-enabled server key back into the tunnel
     *     ([VpnController.addNewWinServer]) so WireGuard peers are refreshed.
     *  6. If any previously-selected servers are absent from the new location list,
     *     emit them on [serverRemovedEvent] for the UI to surface a notification.
     *
     * Return contract
     *  - `null` → hard failure; caller should show an error / retry.
     *  - empty list → update succeeded but tunnel reported no locations yet; treat as
     *                 success, show retry / await next cycle.
     *  - non-empty → full success; contains the refreshed [CountryConfig] list.
     */
    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth")
    suspend fun updateWinProxy(): List<CountryConfig>? {
        Logger.i(LOG_TAG_PROXY, "$tag; updateWinProxy: starting WIN proxy update")


        if (!registrationCoordinatorProvider().register()) return null
        winRegistrationMutex.withLock {
            val bytes = VpnController.updateWin() ?: return null
            if (!entitlementStore.updateWinConfigState(bytes)) {
                Logger.w(LOG_TAG_PROXY, "$tag; updateWinProxy: failed to persist current registration state")
            }
        }

        var fetchResult: Pair<Set<CountryConfig>, List<String>> = Pair(emptySet(), emptyList())
        val maxFetchRetries = 3
        for (attempt in 1..maxFetchRetries) {
            fetchResult = try {
                fetchAndConstructWinLocations()
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                Logger.e(LOG_TAG_PROXY, "$tag; updateWinProxy: fetchAndConstructWinLocations threw on attempt $attempt: ${e.message}", e)
                Pair(emptySet(), emptyList())
            }

            if (fetchResult.first.isNotEmpty()) {
                Logger.i(LOG_TAG_PROXY, "$tag; updateWinProxy: fetched ${fetchResult.first.size} locations on attempt $attempt")
                break
            }

            if (attempt < maxFetchRetries) {
                Logger.w(LOG_TAG_PROXY, "$tag; updateWinProxy: no locations on attempt $attempt, retrying in 1s…")
                delay(2_000L)
            }
        }

        val (newServers, removedSelectedIds) = fetchResult

        if (newServers.isEmpty()) {
            Logger.w(LOG_TAG_PROXY, "$tag; updateWinProxy: no locations after $maxFetchRetries attempts; cache unchanged")
            // Return empty list (not null) bytes persisted successfully, just no locations yet
            return emptyList()
        }

        try {
            syncWinServers(newServers)
        } catch (e: Exception) {
            rethrowIfCancellation(e)
            Logger.e(LOG_TAG_PROXY, "$tag; updateWinProxy: syncWinServers threw: ${e.message}", e)
            // Non-fatal; continue to re-add servers and notify UI
        }

        // Read enabled configs from the freshly-synced cache so we never re-add stale keys.
        val enabledConfigs = winServerControllerProvider().enabledNonAutoConfigs()

        for (config in enabledConfigs) {
            try {
                val result = VpnController.addNewWinServer(config.key)
                if (result.first) {
                    // Update the in-memory timestamp so uptime display shows the last
                    // time this server was (re-)added to the tunnel.
                    notifyServerAddedToTun(config.key)
                    Logger.i(LOG_TAG_PROXY, "$tag; updateWinProxy: re-added server key=${config.key}")
                } else {
                    Logger.w(LOG_TAG_PROXY, "$tag; updateWinProxy: failed to re-add server key=${config.key}: ${result.second}")
                    // Mark as disabled in cache + DB so the UI reflects the real state
                    winServerControllerProvider().markDisabledInCache(config.key)
                    try {
                        val dbConfig = countryConfigRepo.getById(config.id)
                        if (dbConfig != null) {
                            dbConfig.isEnabled = false
                            countryConfigRepo.update(dbConfig)
                        }
                    } catch (dbErr: Exception) {
                        rethrowIfCancellation(dbErr)
                        Logger.w(LOG_TAG_PROXY, "$tag; updateWinProxy: could not mark server disabled in DB: ${dbErr.message}")
                    }
                }
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                Logger.e(LOG_TAG_PROXY, "$tag; updateWinProxy: exception re-adding server key=${config.key}: ${e.message}", e)
            }
        }

        if (removedSelectedIds.isNotEmpty()) {
            // Resolve full CountryConfig objects for the removed IDs so the UI can
            // display country names / flags in ServerRemovalNotificationBottomSheet.
            val removedConfigs = try {
                countryConfigRepo.getAllConfigs()
                    .filter { removedSelectedIds.contains(it.id) && !it.id.equals(autoServerId, true) }
            } catch (e: Exception) {
                rethrowIfCancellation(e)
                Logger.w(LOG_TAG_PROXY, "$tag; updateWinProxy: could not resolve removed configs: ${e.message}")
                emptyList()
            }

            if (removedConfigs.isNotEmpty()) {
                Logger.w(LOG_TAG_PROXY, "$tag; updateWinProxy: emitting removal event for ${removedConfigs.size} server(s)")
                // Emit on the shared-flow so any active ServerSelectionFragment shows the sheet
                emitRemovedServers(removedConfigs)
            }
        }

        val currentServers = winServerControllerProvider().snapshot()
        Logger.i(LOG_TAG_PROXY, "$tag; updateWinProxy: complete, ${currentServers.size} servers in cache, " +
                "${enabledConfigs.size} re-added to tunnel, ${removedSelectedIds.size} removed-selected notified")
        return currentServers
    }

    /**
     * Fetches WIN server locations from the API and syncs with database and cache.
     * Returns a Pair of:
     * - First: Set of new/updated servers from API
     * - Second: List of removed server IDs that were in the selected list (for notifications)
     */
    @Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements")
    suspend fun fetchAndConstructWinLocations(): Pair<Set<CountryConfig>, List<String>> {
         // Fetch from API
         val locationsRes = try {
             VpnController.getRpnLocations(RpnProxyManager.RpnType.WIN)
         } catch (e: Exception) {
             rethrowIfCancellation(e)
             Logger.e(LOG_TAG_PROXY, "$tag; fetchAndConstructWinLocations: exception getting RPN props: ${e.message}", e)
             return Pair(emptySet(), emptyList())
         }

         val locations = locationsRes.first
         if (locations == null) {
             Logger.w(LOG_TAG_PROXY, "$tag; err; win props is null")
             return Pair(emptySet(), emptyList())
         }

         val count = try {
             locations.len()
         } catch (e: Exception) {
             rethrowIfCancellation(e)
             Logger.e(LOG_TAG_PROXY, "$tag; fetchAndConstructWinLocations: exception getting locations count: ${e.message}", e)
             return Pair(emptySet(), emptyList())
         }

         if (count == 0L) {
             Logger.w(LOG_TAG_PROXY, "$tag; err; no locations found in win props")
             return Pair(emptySet(), emptyList())
         }

         val newServers = mutableSetOf<CountryConfig>()
         for(i in 0 until count) {
             try {
                 val loc = locations.get(i)
                 if (loc == null) {
                     Logger.w(LOG_TAG_PROXY, "$tag; err; location is null at index $i")
                     continue
                 }

                  // Validate essential fields
                  if (!RpnWinLocationMapper.hasEssentialFields(loc.cc, loc.name, loc.key)) {
                      Logger.w(LOG_TAG_PROXY, "$tag; err; location has null or empty essential fields at index $i, cc=${loc.cc}, name=${loc.name}, key=${loc.key}")
                      continue
                  }

                 // Additional validation for address
                 val address = loc.addrs ?: ""
                 if (address.isEmpty()) {
                     Logger.w(LOG_TAG_PROXY, "$tag; warning; location at index $i has empty address, cc=${loc.cc}, name=${loc.name}")
                 }

                  val id = RpnWinLocationMapper.serverId(loc.cc, loc.name, loc.key)
                 val cfg = CountryConfig(
                     id = id,
                     cc = loc.cc,
                     name = loc.name,
                     address = address,
                     city = loc.city,
                     key = loc.key,
                     load = loc.load,
                     link = loc.link,
                     premium = loc.premium,
                     count = loc.count,
                     isActive = true
                 )
                 newServers.add(cfg)
             } catch (e: Exception) {
                 rethrowIfCancellation(e)
                 Logger.w(LOG_TAG_PROXY, "$tag; err; error processing location at index $i: ${e.message}", e)
             }
         }

         // Get existing servers from DB to identify removed ones
         val existingServers = try {
             countryConfigRepo.getAllConfigs()
         } catch (e: Exception) {
             rethrowIfCancellation(e)
             Logger.e(LOG_TAG_PROXY, "$tag; err; failed to get existing servers: ${e.message}", e)
             emptyList()
         }

          val existingIds = existingServers.map { it.id }.toSet()
          val auto = existingServers.firstOrNull { it.id.contains(autoServerId, ignoreCase = true) }
              ?: RpnWinAutoServer.create(autoServerId, autoCountryCode, System.currentTimeMillis())
          newServers.add(auto)
          val newIds = newServers.map { it.id }.toSet()
          val removedIds = RpnWinLocationMapper.removedIds(existingIds, newIds)

          // Check if any removed servers were in the selected list
          val removedSelected = RpnWinLocationMapper.removedSelected(
              existing = existingServers,
              removedIds = removedIds,
              isInTunnel = { serverKeyMeta.containsKey(it) },
          )
          val removedSelectedIds = removedSelected.selectedIds
          if (removedSelected.keysToRemove.isNotEmpty()) {
              removedSelected.keysToRemove.forEach { key ->
                  Logger.w(LOG_TAG_PROXY, "$tag; removed server (key=$key) was in tunnel")
                  serverKeyMeta.remove(key)
              }
              Logger.i(LOG_TAG_PROXY, "$tag; cleared ${removedSelected.keysToRemove.size} server keys from serverKeyMeta")
          }

         Logger.i(LOG_TAG_PROXY, "$tag; fetchAndConstructWinLocations: new=${newServers.size}, existing=${existingIds.size}, removed=${removedIds.size}, removedSelected=${removedSelectedIds.size}")

         return Pair(newServers, removedSelectedIds)
    }
}
