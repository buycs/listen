package com.xunting

/**
 * 品牌与内置默认外部端点配置（发版前可单点替换）。
 */
object AppBrandConfig {
    /**
     * 内置默认公网控制页根地址：用户未在设置页手动填写、或配对 / 缓存被清除时自动以此地址兜底，
     * 保证配对码与「切回外出」始终指向可用的 HTTPS 公网页，而不是退化成局域网地址。
     */
    const val DEFAULT_PUBLIC_WEB_BASE_URL: String = "https://listen.xunting.workers.dev"

    /** 公网控制页地址输入框占位提示：即内置默认地址，留空即使用 */
    const val PUBLIC_WEB_URL_PLACEHOLDER: String = DEFAULT_PUBLIC_WEB_BASE_URL
}
