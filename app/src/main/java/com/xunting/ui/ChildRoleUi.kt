package com.xunting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy

/** 解析角色色点颜色（低饱和度预设色，非法回退鼠尾草绿） */
fun roleColorFromHex(colorHex: String): Color =
    runCatching { Color(android.graphics.Color.parseColor(colorHex)) }
        .getOrElse { Color(0xFF4E8A6E) }

@Composable
fun RoleColorDot(
    colorHex: String,
    modifier: Modifier = Modifier,
    size: Dp = 10.dp
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(roleColorFromHex(colorHex))
    )
}

/** 多孩角色摘要文案：默认未启用；>=2 时展示已启用 + 名称列表 */
fun childRoleSummaryText(roles: List<ChildRole>): String {
    return if (!ChildRolePolicy.isMultiRoleEnabled(roles)) {
        "添加 2 个角色自动开启"
    } else {
        "已启用 · ${roles.joinToString("、") { it.name }}"
    }
}
