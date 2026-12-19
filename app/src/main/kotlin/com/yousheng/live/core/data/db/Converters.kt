package com.yousheng.live.core.data.db

import androidx.room.TypeConverter
import com.yousheng.live.core.model.AudioState
import com.yousheng.live.core.model.MaterialOrigin
import com.yousheng.live.core.model.OrderMode
import com.yousheng.live.core.model.PlayEventType
import com.yousheng.live.core.model.QueueItemStatus
import com.yousheng.live.core.model.ReviewStatus
import com.yousheng.live.core.model.SegmentKind
import com.yousheng.live.core.model.SessionState

/** 枚举以 name 字符串入库，便于 SQL 导出可读；重命名枚举值时必须写迁移。 */
class Converters {
    @TypeConverter fun originToString(v: MaterialOrigin): String = v.name
    @TypeConverter fun stringToOrigin(v: String): MaterialOrigin = MaterialOrigin.valueOf(v)
    @TypeConverter fun reviewToString(v: ReviewStatus): String = v.name
    @TypeConverter fun stringToReview(v: String): ReviewStatus = ReviewStatus.valueOf(v)
    @TypeConverter fun orderModeToString(v: OrderMode): String = v.name
    @TypeConverter fun stringToOrderMode(v: String): OrderMode = OrderMode.valueOf(v)
    @TypeConverter fun kindToString(v: SegmentKind): String = v.name
    @TypeConverter fun stringToKind(v: String): SegmentKind = SegmentKind.valueOf(v)
    @TypeConverter fun audioStateToString(v: AudioState): String = v.name
    @TypeConverter fun stringToAudioState(v: String): AudioState = AudioState.valueOf(v)
    @TypeConverter fun queueStatusToString(v: QueueItemStatus): String = v.name
    @TypeConverter fun stringToQueueStatus(v: String): QueueItemStatus = QueueItemStatus.valueOf(v)
    @TypeConverter fun eventTypeToString(v: PlayEventType): String = v.name
    @TypeConverter fun stringToEventType(v: String): PlayEventType = PlayEventType.valueOf(v)
    @TypeConverter fun sessionStateToString(v: SessionState): String = v.name
    @TypeConverter fun stringToSessionState(v: String): SessionState = SessionState.valueOf(v)
}
