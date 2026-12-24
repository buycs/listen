package com.xunting

/**
 * 品牌与内置默认外部端点配置（发版前可单点替换）。
 */
object AppBrandConfig {
    /** 客户端统一展示名称（仅用于 UI 展示，严禁用于包名、库名或备份前缀） */
    const val APP_DISPLAY_NAME: String = "拾级伴听"

    /**
     * 内置默认公网控制页根地址：用户未在设置页手动填写、或配对 / 缓存被清除时自动以此地址兜底，
     * 保证配对码与「切回外出」始终指向可用的 HTTPS 公网页，而不是退化成局域网地址。
     */
    const val DEFAULT_PUBLIC_WEB_BASE_URL: String = "https://listen.xtbox.top"

    /** 历史默认公网地址：仅用于老用户配置/缓存的一次性平滑迁移识别，禁止作为业务默认展示 */
    const val LEGACY_DEFAULT_PUBLIC_WEB_BASE_URL: String = "https://listen.xunting.workers.dev"

    /** 公网控制页地址输入框占位提示：即内置默认地址，留空即使用 */
    const val PUBLIC_WEB_URL_PLACEHOLDER: String = DEFAULT_PUBLIC_WEB_BASE_URL

    /** 轻量化静态版本清单（检查更新） */
    const val VERSION_MANIFEST_URL: String = "$DEFAULT_PUBLIC_WEB_BASE_URL/version.json"

    /** 开源协议名称 */
    const val APP_LICENSE_NAME: String = "AGPL-3.0"

    /** 项目主页、使用说明与问题反馈 */
    const val PROJECT_HOME_URL: String = "https://github.com/buycs/listen"
    const val PROJECT_README_URL: String = "https://github.com/buycs/listen#readme"
    const val PROJECT_ISSUES_URL: String = "https://github.com/buycs/listen/issues"
    const val PROJECT_RELEASES_URL: String = "https://github.com/buycs/listen/releases"
}
