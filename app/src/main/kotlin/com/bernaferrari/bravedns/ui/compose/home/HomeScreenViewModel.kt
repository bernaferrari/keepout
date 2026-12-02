package com.bernaferrari.bravedns.ui.compose.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bernaferrari.bravedns.data.AppConfig
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.service.VpnController
import com.bernaferrari.bravedns.database.ConnectionTrackerRepository
import com.bernaferrari.bravedns.database.DnsLogRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.bernaferrari.bravedns.service.BraveVPNService
import com.bernaferrari.bravedns.service.PauseTimer
import com.bernaferrari.bravedns.ui.compose.dns.DnsResolverStatus
import com.bernaferrari.bravedns.ui.compose.dns.readDnsResolverStatus
import org.koin.core.annotation.KoinViewModel

@KoinViewModel
class HomeScreenViewModel(
    private val persistentState: PersistentState,
    private val appConfig: AppConfig,
    private val connectionTrackerRepository: ConnectionTrackerRepository,
    private val dnsLogRepository: DnsLogRepository,
) : ViewModel() {

    private val presentation = MutableStateFlow(currentPresentation())
    private val _uiState = MutableStateFlow(HomeScreenUiState(logsEnabled = persistentState.logsEnabled).withVpn(presentation.value))
    val uiState: StateFlow<HomeScreenUiState> = _uiState.asStateFlow()

    /** Device facts the Activity reads on start and resume (always-on, Private DNS, notifications). */
    private val environment = MutableStateFlow(HomeEnvironment())

    /** Set by Welcome's "Turn on protection"; the success card shows once protection is on. */
    private val protectedCardArmed = MutableStateFlow(false)

    private val dnsStatus = MutableStateFlow(DnsResolverStatus.Configured)

    init {
        viewModelScope.launch {
            presentation.collectLatest { value ->
                if (_uiState.value.isVpnActive && value.status in TRANSIENT_STATUSES) delay(STATUS_GRACE_MILLIS)
                _uiState.update { it.withVpn(value) }
            }
        }
        observeVpnState()
        observeLogsCount()
        observeLastDay()
        observePause()
        observeHealth()
    }

    fun updateEnvironment(value: HomeEnvironment) {
        environment.value = value
    }

    fun armProtectedCard() {
        protectedCardArmed.value = true
    }

    fun dismissProtectedCard() {
        protectedCardArmed.value = false
    }

    private fun observeHealth() {
        combine(environment, protectedCardArmed, dnsStatus, _uiState) { env, armed, resolver, state ->
            val protectedOn = canCelebrateProtection(state.protectionStatus, env, resolver.hasIssue)
            Triple(homeHealthIssue(env, state.isVpnActive, state.isPaused, resolver.hasIssue),
                homeCard(env, protectedOn, armed), resolver)
        }.distinctUntilChanged().onEach { (health, card, resolver) ->
            _uiState.update { it.copy(health = health, card = card, dnsStatus = resolver) }
        }.launchIn(viewModelScope)
    }

    /** The pause countdown while paused; 0 while paused means "until I resume". */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observePause() {
        VpnController.connectionStatus
            .map { it == BraveVPNService.State.PAUSED }
            .distinctUntilChanged()
            .flatMapLatest { paused ->
                if (paused) PauseTimer.pauseCountDownFlow() else flowOf(0L)
            }
            .onEach { remaining -> _uiState.update { it.copy(pauseRemainingMillis = remaining) } }
            .launchIn(viewModelScope)
    }

    /** Ignore one transient resolver error while the transport is starting. */
    suspend fun pollDnsHealth() = kotlinx.coroutines.coroutineScope {
        var previous = DnsResolverStatus.Configured
        while (isActive) {
            val status = withContext(Dispatchers.IO) {
                readDnsResolverStatus(appConfig.getDnsType(), appConfig.getBraveMode().isDnsActive())
            }
            if (!status.hasIssue || status == previous) dnsStatus.value = status
            previous = status
            delay(DNS_POLL_MILLIS)
        }
    }

    /** The last 24 hours, sliding: the window start moves every few minutes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeLastDay() {
        val since = flow {
            while (true) {
                emit(System.currentTimeMillis() - DAY_MILLIS)
                delay(WINDOW_STEP_MILLIS)
            }
        }
        since.flatMapLatest { start ->
            combine(
                connectionTrackerRepository.observeVerdictCounts(start),
                dnsLogRepository.observeBlockedSince(start),
                connectionTrackerRepository.observeTopBlockedApps(start),
            ) { verdicts, dnsBlocked, top -> Triple(verdicts, dnsBlocked, top) }
        }.conflate().onEach { (verdicts, dnsBlocked, top) ->
            _uiState.update {
                it.copy(
                    allowedToday = verdicts.allowed,
                    blockedToday = verdicts.blocked,
                    dnsBlockedToday = dnsBlocked,
                    topBlocked = top,
                )
            }
        }.flowOn(Dispatchers.IO).launchIn(viewModelScope)
    }

    private companion object {
        const val DAY_MILLIS = 24 * 60 * 60 * 1000L
        const val WINDOW_STEP_MILLIS = 5 * 60 * 1000L
        const val STATUS_GRACE_MILLIS = 350L
        val TRANSIENT_STATUSES = setOf(HomeProtectionStatus.Waiting, HomeProtectionStatus.Failing, HomeProtectionStatus.NoNetwork)
        const val DNS_POLL_MILLIS = 5_000L
        val DNS_KEYS = setOf("connected_dns_name", "dns_type")
    }

    private fun observeVpnState() {
        persistentState.vpnEnabled.onEach { syncDnsStatus() }.launchIn(viewModelScope)
        VpnController.sessionActive.onEach { syncDnsStatus() }.launchIn(viewModelScope)

        // Paused is a state of its own now ([HomeProtectionStatus.Paused]), so it syncs too.
        VpnController.connectionStatus.onEach { syncDnsStatus() }.launchIn(viewModelScope)
        // Home follows resolver and logging changes made anywhere.
        persistentState.preferenceKeyChanges()
            .onEach { key ->
                when (key) {
                    PersistentState.LOCAL_LOGS -> _uiState.update { it.copy(logsEnabled = persistentState.logsEnabled) }
                    in DNS_KEYS -> syncDnsStatus()
                    else -> Unit
                }
            }
            .launchIn(viewModelScope)
    }

    private fun observeLogsCount() {
        appConfig.dnsLogsCount.onEach { count ->
            _uiState.update { it.copy(dnsLogsCount = count) }
        }.launchIn(viewModelScope)

        appConfig.networkLogsCount.onEach { count ->
            _uiState.update { it.copy(networkLogsCount = count) }
        }.launchIn(viewModelScope)
    }

    fun syncDnsStatus() {
        presentation.value = currentPresentation()
        viewModelScope.launch {
            val (dnsName, keepoutDns) = withContext(Dispatchers.IO) {
                persistentState.connectedDnsName to appConfig.isRethinkDnsConnected()
            }
            _uiState.update {
                it.copy(
                    dnsName = dnsName,
                    dnsIsKeepout = keepoutDns,
                )
            }
        }
    }
}

private fun HomeScreenUiState.withVpn(value: HomeVpnPresentation) = copy(
    isVpnActive = value.active,
    protectionStatus = value.status,
    isProtectionFailing = value.failing,
    isPaused = value.status == HomeProtectionStatus.Paused,
)

private fun currentPresentation() = homeVpnPresentation(
    VpnController.state(), VpnController.sessionActive.value, VpnController.isUnderlyingVpnNetworkEmpty(),
)
