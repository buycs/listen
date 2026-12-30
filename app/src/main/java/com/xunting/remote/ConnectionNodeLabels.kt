package com.xunting.remote

/**
 * 通信节点展示短标签（App 远程控制状态与 Web 顶栏共用同一套映射，保持单行紧凑展示）。
 * 公共池故障切换时节点 ID 会实时变化，展示层只依赖 (mode, nodeId)，不解析节点文案。
 */
object ConnectionNodeLabels {
    const val MODE_LAN = "lan"
    const val NODE_EMQX_CN = "emqx-cn"
    const val NODE_EMQX_GLOBAL = "emqx-global"

    const val LAN = "局域网"
    const val PRIVATE = "自建节点"
    const val EMQX_CN = "EMQX 国内"
    const val EMQX_GLOBAL = "EMQX 国际"

    /** 公共池里尚未识别出具体节点（未连接或 ID 未知）时的兜底 */
    const val POOL_FALLBACK = "公共节点"

    /**
     * 节点 ID / 模式 → 短标签。
     * - [MODE_LAN]：局域网直连，固定「局域网」；
     * - [MqttNodePool.MODE_PRIVATE]：自建私有 Broker，固定「自建节点」；
     * - 其余（公共池）：按节点 ID 区分「EMQX 国内 / EMQX 国际」。
     */
    fun shortLabel(mode: String, nodeId: String): String = when (mode.trim().lowercase()) {
        MODE_LAN -> LAN
        MqttNodePool.MODE_PRIVATE -> PRIVATE
        else -> when (nodeId.trim().lowercase()) {
            NODE_EMQX_CN -> EMQX_CN
            NODE_EMQX_GLOBAL -> EMQX_GLOBAL
            else -> POOL_FALLBACK
        }
    }

    /** App 远程控制状态展示用：公网远程未开启时，Web 端只能走局域网直连 */
    fun forAppState(mqttMode: String, activeNodeId: String, remoteEnabled: Boolean): String =
        if (remoteEnabled) shortLabel(mqttMode, activeNodeId) else LAN

    /** 播控首页顶栏公网节点短胶囊文案（清晰区分国内 / 国际 / 私有节点及连接状态） */
    fun publicNodeChipLabel(
        mqttMode: String,
        activeNodeId: String,
        remoteEnabled: Boolean,
        phase: MqttConnPhase
    ): String {
        if (!remoteEnabled) return "未开启"
        return when (phase) {
            MqttConnPhase.CONNECTED -> when {
                mqttMode.trim().equals(MqttNodePool.MODE_PRIVATE, ignoreCase = true) -> "私有"
                activeNodeId.trim().equals(NODE_EMQX_CN, ignoreCase = true) -> "国内"
                activeNodeId.trim().equals(NODE_EMQX_GLOBAL, ignoreCase = true) -> "国际"
                else -> "公网"
            }
            MqttConnPhase.CONNECTING, MqttConnPhase.RECONNECTING -> "连接中"
            MqttConnPhase.AUTH_FAILED, MqttConnPhase.ERROR -> "异常"
            MqttConnPhase.OFFLINE_IDLE -> "离线"
            MqttConnPhase.UNCONFIGURED -> "待配置"
        }
    }
}
