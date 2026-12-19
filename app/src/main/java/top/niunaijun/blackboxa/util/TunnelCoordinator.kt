package top.niunaijun.blackboxa.util

import android.content.Context
import top.niunaijun.blackboxa.view.vpn.WireGuardVpnService
import top.niunaijun.blackboxa.view.vpn.XrayVpnService

/** Android allows one VPN at a time: starting one tunnel stops the other. */
object TunnelCoordinator {
    enum class Mode { DIRECT, PROXY, WIREGUARD, XRAY }

    fun activeMode(context: Context): Mode = when {
        XrayVpnService.isRunning -> Mode.XRAY
        WireGuardVpnService.isRunning -> Mode.WIREGUARD
        NetworkIpChecker.isVpnActive(context) -> Mode.WIREGUARD
        else -> Mode.DIRECT
    }

    fun modeLabel(context: Context): String = when (activeMode(context)) {
        Mode.XRAY -> "Xray (VLESS/VMess)"
        Mode.WIREGUARD -> "VPN / WireGuard"
        Mode.PROXY -> "Proxy per slot"
        Mode.DIRECT -> "Direct"
    }

    /** Call before starting Xray. */
    fun stopOthersForXray(context: Context) {
        WireGuardVpnService.stop(context)
    }

    /** Call before starting WireGuard. */
    fun stopOthersForWireGuard(context: Context) {
        XrayVpnService.stop(context)
    }
}
