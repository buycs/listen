package com.xunting.data.model

/**
 * 资源库唯一来源标识。
 * 严禁根据路径前缀（如 baidu/、quark/）推断来源；所有请求、实体与播放单元都必须显式携带。
 */
object LibrarySource {
    const val LOCAL = "LOCAL"
    const val NETDISK = "NETDISK"

    fun normalize(raw: String?): String {
        val clean = raw?.trim()?.uppercase().orEmpty()
        return if (clean == NETDISK) NETDISK else LOCAL
    }

    /**
     * 解析实体/请求来源：显式值优先；仅兼容历史无 source 数据时依据是否具备远端路径（元数据，非路径前缀）回退。
     */
    fun resolve(explicit: String?, hasRemote: Boolean): String {
        val clean = explicit?.trim()?.uppercase().orEmpty()
        return when (clean) {
            LOCAL -> LOCAL
            NETDISK -> NETDISK
            else -> if (hasRemote) NETDISK else LOCAL
        }
    }

    fun resolve(explicit: String?, remotePath: String?): String =
        resolve(explicit, !remotePath.isNullOrBlank())
}
