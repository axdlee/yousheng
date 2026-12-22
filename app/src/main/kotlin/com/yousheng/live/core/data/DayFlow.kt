package com.yousheng.live.core.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.Calendar

/**
 * 每到当天零点（系统时区）发射一次当天零点时刻：页面停过午夜时「今日已用 token」/ 今日主题日期跟着刷新。
 * 此前 StudioViewModel 只发一次、AiSettingsViewModel 只在调用记录变化时重算（第十一轮审计）。
 */
fun dayStartFlow(clock: () -> Long = { System.currentTimeMillis() }): Flow<Long> = flow {
    while (true) {
        val start = Calendar.getInstance().apply { timeInMillis = clock(); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        emit(start)
        delay((start + 24 * 3600_000L - clock()).coerceAtLeast(1000L))
    }
}
