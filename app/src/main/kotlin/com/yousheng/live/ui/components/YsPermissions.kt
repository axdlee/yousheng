package com.yousheng.live.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.core.net.toUri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * 运行时权限申请：用户拒绝一次（部分系统）或两次后系统不再弹窗（USER_FIXED），这时直接 launch 会毫无反应。
 * 这里统一处理：申请后仍未授权且系统不再给理由 = 已固定拒绝 → 弹一句说明并跳「应用信息」页，让「去授权」永远有去处（第十九轮）。
 * 首次拒绝（系统还会再弹）不弹说明，下一次点仍走系统弹窗。
 * [onResult] 收到 (是否授权, 是否已被系统固定拒绝)：固定拒绝时本组件会弹「去设置」说明，调用方不必再提示一遍。
 */
@Composable
fun rememberPermissionRequest(permission: String, label: String, onResult: (granted: Boolean, systemFixed: Boolean) -> Unit = { _, _ -> }): () -> Unit {
    val context = LocalContext.current
    var goSettings by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val activity = context.findActivity()
        val fixed = !granted && activity != null && !activity.shouldShowRequestPermissionRationale(permission)
        onResult(granted, fixed)
        if (fixed) goSettings = true
    }
    if (goSettings) {
        YsConfirmDialog(
            title = "需要「" + label + "」权限",
            text = "系统已经不再弹出询问。请到「应用信息 → 权限」里打开「" + label + "」，回来就能用。",
            confirmLabel = "去设置",
            danger = false,
            onConfirm = {
                goSettings = false
                runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, ("package:" + context.packageName).toUri())) }
            },
            onDismiss = { goSettings = false },
        )
    }
    return remember(permission) { { launcher.launch(permission) } }
}

/** 从 Compose 的 Context 一路 unwrap 到宿主 Activity（LocalContext 在对话框 / 页面里常是 ContextWrapper） */
internal fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}
