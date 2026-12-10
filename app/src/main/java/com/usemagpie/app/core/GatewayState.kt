package com.usemagpie.app.core

/** 网关运行状态（供 UI 展示）。 */
data class GatewayStatus(
    val running: Boolean = false,
    val pid: Long = -1,
    val panelPort: Int = 3430,
    val gatewayPort: Int = 3425,
    val uptimeMs: Long = 0,
    val lastError: String? = null,
)
