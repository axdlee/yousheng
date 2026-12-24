package com.yousheng.live.feature.playback

import androidx.compose.runtime.Immutable

/** 云端好声音弹层内的试听状态（独立于全局 PlaybackLink.results / snackbar，避免在弹层外弹提示或弹两次） */
@Immutable
sealed interface CloudPreviewState {
    data object Idle : CloudPreviewState
    data class Synthesizing(val label: String, val chars: Int, val startedAt: Long = System.currentTimeMillis()) : CloudPreviewState
    data class Playing(val label: String, val startedAt: Long = System.currentTimeMillis(), val resumeAfter: Boolean = false) : CloudPreviewState
    data class Done(val label: String) : CloudPreviewState
    data class Failed(val message: String) : CloudPreviewState
}
