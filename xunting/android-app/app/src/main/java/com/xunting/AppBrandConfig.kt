package com.xunting

/**
 * 开源品牌与默认外部端点配置（发版前可单点替换）。
 */
object AppBrandConfig {
    /** 默认公网控制页根地址（开源默认留空，未配置时优先走局域网直连，避免生成无效示例二维码） */
    const val DEFAULT_PUBLIC_WEB_BASE_URL: String = ""

    /** 公网控制页地址输入框占位提示 */
    const val PUBLIC_WEB_URL_PLACEHOLDER: String = "https://listen.example.com"
}
