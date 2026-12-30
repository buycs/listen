package com.xunting.remote

/**
 * 公共免费 MQTT 节点定义（App 端与 Web 端保持完全一致的默认顺序）
 */
data class PublicMqttNode(
    val id: String,
    val label: String,
    val host: String,
    val tlsPort: Int = 8883,
    val wssPort: Int = 8084,
    val wsPath: String = "/mqtt"
)

/**
 * 内置公共 MQTT 节点池及防脑裂 Sticky 故障切换状态机（仅保留 2 个主力 EMQX 节点）。
 * - 按池顺序建连，连上第一个健康节点后即锁定使用；
 * - 断开时先在当前节点做短退避重连（2s -> 5s），连续失败 2 次后自动切换到池内下一个节点。
 */
object MqttNodePool {

    const val MODE_POOL = "pool"
    const val MODE_PRIVATE = "private"

    val DEFAULT_NODES: List<PublicMqttNode> = listOf(
        PublicMqttNode(
            id = "emqx-cn",
            label = "EMQX 国内节点",
            host = "broker-cn.emqx.io",
            tlsPort = 8883,
            wssPort = 8084,
            wsPath = "/mqtt"
        ),
        PublicMqttNode(
            id = "emqx-global",
            label = "EMQX 国际节点",
            host = "broker.emqx.io",
            tlsPort = 8883,
            wssPort = 8084,
            wsPath = "/mqtt"
        )
    )

    /**
     * 公共池原地抗抖短退避（2s -> 4s -> 8s），连续失败达到 4 次才切换到另一个主力节点，
     * 避免短时 Wi-Fi 抖动导致在 EMQX 国内/国际节点之间频繁来回切换。
     */
    val SHORT_RETRY_BACKOFF_MS: LongArray = longArrayOf(2_000L, 4_000L, 8_000L)
    const val FAILURES_BEFORE_SWITCH = 4

    /** 兼容旧版缓存：若传入已被移除的旧节点 ID 或空值，平滑回退到默认首个节点（EMQX 国内节点） */
    fun resolveNodeOrDefault(
        nodeId: String?,
        nodes: List<PublicMqttNode> = DEFAULT_NODES
    ): PublicMqttNode {
        val clean = nodeId?.trim().orEmpty()
        return nodes.firstOrNull { it.id == clean } ?: nodes.first()
    }
}

/**
 * 可单测的公共池 Sticky 切换器
 */
class PoolFailoverTracker(
    private val nodes: List<PublicMqttNode> = MqttNodePool.DEFAULT_NODES,
    private val maxFailuresPerNode: Int = MqttNodePool.FAILURES_BEFORE_SWITCH
) {
    private var currentIndex: Int = 0
    private var consecutiveFailuresOnCurrent: Int = 0

    @Synchronized
    fun currentNode(): PublicMqttNode = nodes[currentIndex]

    @Synchronized
    fun currentIndex(): Int = currentIndex

    /** 根据缓存节点 ID 恢复游标；若旧节点已移除则平滑回退到索引 0（EMQX 国内节点） */
    @Synchronized
    fun selectNodeOrDefault(nodeId: String?): PublicMqttNode {
        val clean = nodeId?.trim().orEmpty()
        val found = nodes.indexOfFirst { it.id == clean }
        currentIndex = if (found >= 0) found else 0
        consecutiveFailuresOnCurrent = 0
        return nodes[currentIndex]
    }

    /** 连接成功后锁定当前节点，清零失败计数 */
    @Synchronized
    fun onConnected() {
        consecutiveFailuresOnCurrent = 0
    }

    /**
     * 记录一次连接失败：
     * - 未达阈值时保持当前节点，返回下一次短退避时间；
     * - 连续失败达到阈值（默认 2 次）时立即切到下一个节点，清零计数并返回立即切换退避时间（1000ms）。
     */
    @Synchronized
    fun onFailure(): FailureDecision {
        consecutiveFailuresOnCurrent++
        return if (consecutiveFailuresOnCurrent >= maxFailuresPerNode) {
            currentIndex = (currentIndex + 1) % nodes.size
            consecutiveFailuresOnCurrent = 0
            FailureDecision(switched = true, nextNode = nodes[currentIndex], delayMs = 1_000L)
        } else {
            val backoffIdx = (consecutiveFailuresOnCurrent - 1).coerceIn(0, MqttNodePool.SHORT_RETRY_BACKOFF_MS.lastIndex)
            FailureDecision(
                switched = false,
                nextNode = nodes[currentIndex],
                delayMs = MqttNodePool.SHORT_RETRY_BACKOFF_MS[backoffIdx]
            )
        }
    }

    /** 手动按顺序切换到池内下一个公共节点，并清零当前失败计数 */
    @Synchronized
    fun advanceToNextNode(): PublicMqttNode {
        currentIndex = (currentIndex + 1) % nodes.size
        consecutiveFailuresOnCurrent = 0
        return nodes[currentIndex]
    }

    /** 重置到首个优先节点（如手动重连或模式切换时） */
    @Synchronized
    fun resetToPrimary() {
        currentIndex = 0
        consecutiveFailuresOnCurrent = 0
    }

    data class FailureDecision(
        val switched: Boolean,
        val nextNode: PublicMqttNode,
        val delayMs: Long
    )
}
