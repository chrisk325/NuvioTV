package com.nuvio.tv.core.vpn

import androidx.activity.ComponentActivity

/**
 * The Play Store build has no VPN: Google Play only allows VpnService in apps whose core
 * purpose is a VPN. [WireGuardVpn] stays unsupported, so its settings are hidden.
 */
internal object WireGuardVpnInstaller {
    @Suppress("UNUSED_PARAMETER")
    fun install(activity: ComponentActivity) = Unit
}
