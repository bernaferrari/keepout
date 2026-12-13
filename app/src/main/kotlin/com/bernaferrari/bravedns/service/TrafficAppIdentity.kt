package com.bernaferrari.bravedns.service

import Logger
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Resources
import com.bernaferrari.bravedns.R
import com.bernaferrari.bravedns.util.AndroidUidConfig
import com.bernaferrari.bravedns.util.Constants.Companion.EMPTY_PACKAGE_NAME
import com.bernaferrari.bravedns.util.Constants.Companion.INVALID_UID
import com.bernaferrari.bravedns.util.Utilities

/** Immutable name and package from the same catalog snapshot. */
internal data class TrafficAppIdentity(val name: String, val packageName: String = EMPTY_PACKAGE_NAME)

/** A UID identifies a group. No individual package can be credited with a shared UID's traffic. */
internal fun List<TrafficAppIdentity>.trafficOwner(context: Context): TrafficAppIdentity? {
    if (isEmpty()) return null
    if (size == 1) return first()
    val first = minBy { it.packageName }
    return TrafficAppIdentity(context.getString(R.string.ctbs_app_other_apps, first.name, (size - 1).toString()))
}

internal suspend fun trafficAppIdentity(context: Context, uid: Int): TrafficAppIdentity {
    if (uid == INVALID_UID) return TrafficAppIdentity(context.getString(R.string.network_log_app_name_unknown))
    FirewallManager.appsForTraffic(uid).trafficOwner(context)?.let { return it }
    // During catalog refresh, resolve the same UID through Android. Never reverse-lookup a label.
    val packages = Utilities.getPackageInfoForUid(context, uid).orEmpty().distinct()
    if (packages.isEmpty()) {
        val system = AndroidUidConfig.fromFileSystemUid(uid)
        val name = if (system.uid == INVALID_UID) {
            context.getString(R.string.network_log_app_name_unnamed, uid.toString())
        } else {
            system.name
        }
        return TrafficAppIdentity(name)
    }
    val pkg = packages.min()
    val name = applicationLabel(context, pkg)
    return if (packages.size == 1) TrafficAppIdentity(name, pkg)
    else TrafficAppIdentity(context.getString(R.string.ctbs_app_other_apps, name, packages.lastIndex.toString()))
}

private fun applicationLabel(context: Context, pkg: String): String {
    val info = Utilities.getApplicationInfo(context, pkg) ?: return pkg
    return try {
        context.packageManager.getApplicationLabel(info).toString().ifBlank { pkg }
    } catch (e: PackageManager.NameNotFoundException) {
        Logger.w(Logger.LOG_TAG_FIREWALL, "Package removed during label lookup", e)
        pkg
    } catch (e: Resources.NotFoundException) {
        Logger.w(Logger.LOG_TAG_FIREWALL, "Missing application label", e)
        pkg
    }
}
