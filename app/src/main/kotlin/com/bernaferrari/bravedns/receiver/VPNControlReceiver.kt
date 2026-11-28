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

package com.bernaferrari.bravedns.receiver

import Logger
import Logger.LOG_TAG_VPN
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import com.bernaferrari.bravedns.service.PersistentState
import com.bernaferrari.bravedns.service.VpnController
import com.bernaferrari.bravedns.util.Utilities.isAtleastU
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

class VpnControlReceiver: BroadcastReceiver(), KoinComponent {
    private val persistentState by inject<PersistentState>()
    companion object {
        private const val TAG = "VpnCtrlRecr"
        private const val ACTION_START = "com.bernaferrari.bravedns.intent.action.VPN_START"
        private const val ACTION_STOP = "com.bernaferrari.bravedns.intent.action.VPN_STOP"
        private const val STOP_REASON = "tasker_stop"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == null) {
            Logger.w(LOG_TAG_VPN, "$TAG Received null action intent")
            return
        }

        val allowedPackages = persistentState.appTriggerPackages.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        Logger.d(LOG_TAG_VPN, "$TAG Allowed packages: $allowedPackages")
        if (allowedPackages.isEmpty()) {
            Logger.i(LOG_TAG_VPN, "$TAG No allowed packages, ignoring intent")
            return
        }

        val callerPkg = getCallerPkg(context)
        if (callerPkg == null) {
            Logger.w(LOG_TAG_VPN, "$TAG Received intent with null package name")
            return
        }

        if (!allowedPackages.contains(callerPkg)) {
            Logger.w(LOG_TAG_VPN, "$TAG Received intent from untrusted package: $callerPkg")
            return
        }

        if (intent.action == ACTION_START) {
            handleVpnStart(context)
        }
        if (intent.action == ACTION_STOP) {
            handleVpnStop(context)
        }
    }

    @Suppress("DEPRECATION")
    private fun handleVpnStart(context: Context) {
        if (VpnController.isOn()) {
            Logger.i(LOG_TAG_VPN, "$TAG VPN is already running, ignoring start intent")
            return
        }
        val prepareVpnIntent: Intent? =
            try {
                Logger.i(LOG_TAG_VPN, "$TAG Attempting to prepare VPN before starting")
                VpnService.prepare(context)
            } catch (_: NullPointerException) {
                // This shouldn't happen normally as Broadcast Intent sender apps like Tasker
                // won't come up as early as Always-on VPNs
                // Context can be null in case of auto-restart VPNs:
                // ref stackoverflow.com/questions/73147633/getting-null-in-context-while-auto-restart-with-broadcast-receiver-in-android-ap
                Logger.w(LOG_TAG_VPN, "$TAG Device does not support system-wide VPN mode")
                return
            }
        if (prepareVpnIntent == null) {
            Logger.i(LOG_TAG_VPN, "$TAG VPN is prepared, invoking start")
            VpnController.start(context)
            return
        }
    }

    @Suppress("DEPRECATION")
    private fun handleVpnStop(context: Context) {
        if (!VpnController.hasTunnel() && !VpnController.sessionActive.value) {
            Logger.i(LOG_TAG_VPN, "$TAG VPN is not running, ignoring stop intent")
            return
        }
        if (VpnController.isAlwaysOn(context)) {
            Logger.w(LOG_TAG_VPN, "$TAG VPN is always-on, ignoring stop intent")
            return
        }

        Logger.i(LOG_TAG_VPN, "$TAG VPN stopping")
        VpnController.stop(STOP_REASON, context)
    }

    private fun getCallerPkg(context: Context): String? {
        // package name of the app that sent the broadcast
        // Only the OS-provided identity is an authentication boundary. Older Android
        // versions cannot authenticate this broadcast protocol, so fail closed.
        if (!isAtleastU()) return null
        val uid = sentFromUid
        if (uid < 0) return null
        val packages = context.packageManager.getPackagesForUid(uid)?.toSet().orEmpty()
        return sentFromPackage?.takeIf { it in packages }
    }
}
