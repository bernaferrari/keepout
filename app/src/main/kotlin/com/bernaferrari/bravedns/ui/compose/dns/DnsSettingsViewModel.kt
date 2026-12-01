package com.bernaferrari.bravedns.ui.compose.dns

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bernaferrari.bravedns.data.AppConfig
import com.bernaferrari.bravedns.scheduler.WorkScheduler
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.service.BlockFreeDnsMode
import com.bernaferrari.bravedns.service.VpnController
import com.bernaferrari.bravedns.util.Constants
import com.bernaferrari.bravedns.util.Constants.Companion.INIT_TIME_MS
import com.bernaferrari.bravedns.util.Utilities.isAtleastR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.annotation.KoinViewModel

data class DnsSettingsUiState(
    val connectedDnsName: String = "--",
    val connectedDnsType: String = "--",
    val dnsLatency: String = "",
    val dnsType: AppConfig.DnsType = AppConfig.DnsType.DOH,
    val isSmartDnsEnabled: Boolean = false,
    val isSystemDnsEnabled: Boolean = false,
    val isRethinkDnsConnected: Boolean = false,
    val fetchFavIcon: Boolean = false,
    val preventDnsLeaks: Boolean = false,
    val enableDnsAlg: Boolean = false,
    val periodicallyCheckBlocklistUpdate: Boolean = false,
    val useCustomDownloadManager: Boolean = false,
    val enableDnsCache: Boolean = false,
    val proxyDns: Boolean = false,
    val useSystemDnsForUndelegatedDomains: Boolean = false,
    val useFallbackDnsToBypass: Boolean = false,
    val blockFreeDnsMode: BlockFreeDnsMode = BlockFreeDnsMode.AUTO,
    val blocklistEnabled: Boolean = false,
    val numberOfLocalBlocklists: Int = 0,
    val bypassBlockInDns: Boolean = false,
    val splitDns: Boolean = false,
    val dnsRecordTypesAutoMode: Boolean = false,
    val allowedDnsRecordTypesSize: Int = 0,
    val isShowSplitDns: Boolean = false,
    val isShowBypassDnsBlock: Boolean = false,
    val isRefreshing: Boolean = false,
    val resolverStatus: DnsResolverStatus = DnsResolverStatus.Configured,
    /** Rethink DNS runs on its own resolver ("Max") rather than Cloudflare's edge ("Sky"). */
    val isRethinkMax: Boolean = false,
    /** Name of the fallback DNS chosen in DNS › Advanced (formerly Network). */
    val fallbackDnsName: String = "",
    /** The on-device blocklists were downloaded at least once. */
    val localBlocklistsDownloaded: Boolean = false,
)

@KoinViewModel
class DnsSettingsViewModel(
    private val persistentState: PersistentState,
    private val appConfig: AppConfig,
    private val workScheduler: WorkScheduler,
) : ViewModel() {

    private val _uiState = MutableStateFlow(DnsSettingsUiState())
    val uiState: StateFlow<DnsSettingsUiState> = _uiState.asStateFlow()

    init {
        updateUiState()
    }

    fun updateUiState() {
        viewModelScope.launch {
            val type = appConfig.getDnsType()
            val isSmart = appConfig.isSmartDnsEnabled()
            val isSystem = appConfig.isSystemDns()
            val isRethink = appConfig.isRethinkDnsConnected()
            val connectedName = persistentState.connectedDnsName

            _uiState.update {
                val changed = it.dnsType != type || it.connectedDnsName != connectedName
                it.copy(
                    resolverStatus = if (changed) DnsResolverStatus.Configured else it.resolverStatus,
                    dnsLatency = if (changed) "" else it.dnsLatency,
                    dnsType = type,
                    isSmartDnsEnabled = isSmart,
                    isSystemDnsEnabled = isSystem,
                    isRethinkDnsConnected = isRethink,
                    connectedDnsName = connectedName,
                    fetchFavIcon = persistentState.fetchFavIcon,
                    preventDnsLeaks = persistentState.preventDnsLeaks,
                    enableDnsAlg = persistentState.enableDnsAlg,
                    periodicallyCheckBlocklistUpdate = persistentState.periodicallyCheckBlocklistUpdate,
                    useCustomDownloadManager = persistentState.useCustomDownloadManager,
                    enableDnsCache = persistentState.enableDnsCache,
                    proxyDns = persistentState.proxyDns,
                    useSystemDnsForUndelegatedDomains = persistentState.useSystemDnsForUndelegatedDomains,
                    useFallbackDnsToBypass = persistentState.useFallbackDnsToBypass,
                    blockFreeDnsMode = BlockFreeDnsMode.fromMode(persistentState.blockFreeDnsMode),
                    blocklistEnabled = persistentState.blocklistEnabled,
                    numberOfLocalBlocklists = persistentState.numberOfLocalBlocklists,
                    bypassBlockInDns = persistentState.bypassBlockInDns,
                    splitDns = persistentState.splitDns,
                    dnsRecordTypesAutoMode = persistentState.dnsRecordTypesAutoMode,
                    allowedDnsRecordTypesSize = persistentState.getAllowedDnsRecordTypes().size,
                    isShowSplitDns = isAtleastR() || persistentState.enableDnsAlg,
                    isShowBypassDnsBlock = persistentState.enableDnsAlg,
                    fallbackDnsName = fallbackDnsName(),
                    localBlocklistsDownloaded = persistentState.localBlocklistTimestamp != INIT_TIME_MS,
                )
            }
            updateRethinkNetwork()
            refreshDnsStatus()
        }
    }

    private fun fallbackDnsName(): String =
        (Constants.DEFAULT_DNS_LIST.firstOrNull { it.url == persistentState.defaultDnsUrl }
            ?: Constants.DEFAULT_DNS_LIST.firstOrNull())?.name.orEmpty()

    private fun updateRethinkNetwork() {
        viewModelScope.launch(Dispatchers.IO) {
            // Same probe the Rethink DNS list used for its Sky/Max toggle.
            val isMax = appConfig.getRethinkPlusEndpoint()?.url?.contains(Constants.MAX_ENDPOINT) == true
            _uiState.update { it.copy(isRethinkMax = isMax) }
        }
    }

    suspend fun refreshDnsStatus() = withContext(Dispatchers.IO) {
        val type = appConfig.getDnsType()
        val resolverName = persistentState.connectedDnsName
        val status = readDnsResolverStatus(type, appConfig.getBraveMode().isDnsActive())
        val latency = if (status == DnsResolverStatus.InUse) VpnController.p50(resolverTransportId(type)) else -1L
        _uiState.update {
            if (it.dnsType != type || it.connectedDnsName != resolverName) it
            else it.copy(resolverStatus = status, dnsLatency = if (latency > 0) "$latency ms" else "")
        }
    }

    /** Rethink DNS network: the same switch the Rethink DNS list's Sky/Max toggle made. */
    fun setRethinkMax(max: Boolean) {
        _uiState.update { it.copy(isRethinkMax = max) }
        viewModelScope.launch(Dispatchers.IO) {
            if (max) appConfig.switchRethinkDnsToMax() else appConfig.switchRethinkDnsToSky()
            withContext(Dispatchers.Main) { updateUiState() }
        }
    }

    /** Fallback DNS, the same preference the Network screen's "Choose fallback DNS" wrote. */
    fun setDefaultDnsUrl(url: String) {
        persistentState.defaultDnsUrl = url
        updateUiState()
    }

    fun refreshDns() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true) }
            VpnController.refresh()
            delay(2000)
            _uiState.update { it.copy(isRefreshing = false) }
            updateUiState()
        }
    }

    fun setFavIconEnabled(enabled: Boolean) {
        persistentState.fetchFavIcon = enabled
        updateUiState()
    }

    fun setPreventDnsLeaksEnabled(enabled: Boolean) {
        persistentState.preventDnsLeaks = enabled
        updateUiState()
    }

    fun setDnsAlgEnabled(enabled: Boolean) {
        persistentState.enableDnsAlg = enabled
        updateUiState()
    }

    fun setPeriodicallyCheckBlocklistUpdate(enabled: Boolean) {
        persistentState.periodicallyCheckBlocklistUpdate = enabled
        if (enabled) {
            workScheduler.scheduleBlocklistUpdateCheckJob()
        } else {
            workScheduler.cancelBlocklistUpdateCheckJob()
        }
        updateUiState()
    }

    fun setUseCustomDownloadManager(enabled: Boolean) {
        persistentState.useCustomDownloadManager = enabled
        updateUiState()
    }

    fun setEnableDnsCache(enabled: Boolean) {
        persistentState.enableDnsCache = enabled
        updateUiState()
    }

    fun setProxyDns(enabled: Boolean) {
        persistentState.proxyDns = enabled
        updateUiState()
    }

    fun setUseSystemDnsForUndelegatedDomains(enabled: Boolean) {
        persistentState.useSystemDnsForUndelegatedDomains = enabled
        updateUiState()
    }

    fun setUseFallbackDnsToBypass(enabled: Boolean) {
        persistentState.useFallbackDnsToBypass = enabled
        updateUiState()
    }

    fun setBlockFreeDnsMode(mode: BlockFreeDnsMode) {
        persistentState.blockFreeDnsMode = mode.mode
        updateUiState()
    }

    fun setBypassBlockInDns(enabled: Boolean) {
        persistentState.bypassBlockInDns = enabled
        updateUiState()
    }

    fun setSplitDns(enabled: Boolean) {
        persistentState.splitDns = enabled
        updateUiState()
    }

    fun enableSystemDns() {
        viewModelScope.launch(Dispatchers.IO) {
            appConfig.enableSystemDns()
            withContext(Dispatchers.Main) { updateUiState() }
        }
    }

    fun enableSmartDns() {
        viewModelScope.launch(Dispatchers.IO) {
            appConfig.enableSmartDns()
            withContext(Dispatchers.Main) { updateUiState() }
        }
    }
}
