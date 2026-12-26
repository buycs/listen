package com.xunting.sync

/**
 * 区分「未挂载任何网盘时的根目录 HTTP 500 空态」与「真实服务/鉴权/业务报错」纯策略（JVM 可单测）。
 */
object OpenListEmptyStoragePolicy {
    private val EMPTY_STORAGE_SIGNATURES = listOf(
        "storage not found",
        "please add a storage"
    )

    fun isRootPath(remotePath: String?): Boolean {
        val raw = remotePath?.trim().orEmpty()
        if (raw.isEmpty()) return true
        return WebDavXmlParser.normalizeRemotePath(raw) == "/"
    }

    fun hasEmptyStorageBodySignature(responseBody: String?): Boolean {
        val body = responseBody?.lowercase().orEmpty()
        if (body.isBlank()) return false
        return EMPTY_STORAGE_SIGNATURES.any { body.contains(it) }
    }

    /**
     * 仅在访问 WebDAV 根目录（`/` 或空路径）且返回 HTTP 500 时判定是否属于正常空列表：
     * - 若已通过 OpenList 管理 API 拿到明确挂载数（confirmedMountCount != null），严格以 == 0 为准；
     *   已挂载网盘后的 500 必须保留报错，绝不吞掉真实故障；
     * - 若无法拿到挂载数（null），回退校验响应体是否命中空存储特征文案；
     * - 非根目录 500、401/403/429/502 等一律保留报错。
     */
    fun isUnmountedRootEmpty(
        httpCode: Int,
        remotePath: String?,
        responseBody: String?,
        confirmedMountCount: Int?
    ): Boolean {
        if (httpCode != 500) return false
        if (!isRootPath(remotePath)) return false
        if (confirmedMountCount != null) {
            return confirmedMountCount == 0
        }
        return hasEmptyStorageBodySignature(responseBody)
    }
}
