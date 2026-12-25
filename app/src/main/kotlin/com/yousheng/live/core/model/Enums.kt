package com.yousheng.live.core.model

/** 素材来源（PRD F-10）：精选 / AI 原创 / 用户录入 / AI 赏析仿作。AI 产出必须标注，不得伪装为精选。 */
enum class MaterialOrigin { CURATED, AI, USER, AI_COMMENTARY }

enum class ReviewStatus { UNREVIEWED, APPROVED, REJECTED }

/** 段内顺序：循环（固定顺序游标）/ 随机 / 智能（最久未播优先 + 冷却）。 */
enum class OrderMode { LOOP, RANDOM, SMART }

/** 段的类型：播讲（按栏目取素材）/ 音乐留白 / 静默留白。音频类留白段以时间为主。 */
enum class SegmentKind { SPEECH, MUSIC, SILENCE }

/** 按条数或按分钟计量；按分钟时到达目标后完整播完最后一条，不半句切断。 */
enum class SegmentUnit { COUNT, MINUTES }

/** 命令来源：所有入口走同一个 CommandDispatcher 与状态机。 */
enum class CommandSource { UI, NOTIFICATION, OVERLAY, VOICE, REMOTE, ADB }

enum class ApplyMode { NOW, AFTER_ITEM }

enum class CommandStatus { APPLIED, QUEUED, NEED_CONFIRM, FAILED }

/** 命令白名单（PRD F-20）。未实现的动作只登记，不放无功能按钮。 */
enum class CommandAction {
    PAUSE, RESUME, SKIP_ITEM, HUMAN_TAKEOVER, SET_PRESET, SET_VOICE, SET_VOLUME,
    MUSIC_ONLY, SILENCE, INSERT_SEGMENT, ADJUST_PLAN, REFRESH, SET_AI_RATIO,
    BLOCK_CURRENT, FAVORITE_CURRENT, PLAN_PATCH, STOP, SET_AUTOGEN,
    /** 仅 UI 使用：取消进行中的焕新/补货（需求：进行中可取消） */
    CANCEL_REFRESH,
    /** 仅 UI 使用：音色试听（F-16 统一测试句；不进入直播队列） */
    PREVIEW,
    /** 仅 UI 使用：提前把所选素材 / 整个栏目的语音合成进缓存，播到时不用等（用户 12-20） */
    PRE_SYNTH,
    /** 仅 UI 使用：素材页点播——把所选素材按顺序插到当前条之前立即播；没有会话时先开场 */
    PLAY_MATERIALS,
    /** 仅 UI 使用：首页「接下来」队列里移除一条未播条目 */
    REMOVE_QUEUE,
    /** 手作阶段切换（选材/制作/展示/包装）：内容随阶段改变 */
    SET_STAGE,
    /** 仅分发器内部撤销使用，不对外暴露 */
    CANCEL_INSERT, RESTORE_SESSION_MATERIAL, SET_FAVORITE, UNBLOCK,
    /** 按住说话的内部生命周期命令（悬浮窗 → 服务），不在 F-20 白名单 */
    PTT_BEGIN, PTT_END,
}

enum class AudioState { PENDING, SYNTHESIZING, READY, FAILED, NOT_REQUIRED }

enum class QueueItemStatus { PENDING, PLAYING, DONE, SKIPPED }

enum class PlayEventType { START, COMPLETE, SKIP, FAVORITE, UNFAVORITE, BLOCK, TAKEOVER_BEGIN, TAKEOVER_END, PAUSE, RESUME, PRESET_CHANGE, PLAN_EXHAUSTED, SEGMENT_EXHAUSTED }

/** 跳过原因（PRD F-09/F-20 分析项，第十轮结构化）。只有 USER_NEXT / PREEMPTED 算观众不爱听、进偏好统计；切模式/屏蔽/缺素材/播放错误/停止都是系统或模式原因。 */
/** 跳过原因：USER_NEXT=用户主动切下一条（计入不爱听偏好）；PREEMPTED=被插播/点播打断（只展示原因，不计入不爱听统计） */
enum class SkipReason {
    USER_NEXT, PREEMPTED, MODE_SWITCH, BLOCKED, MISSING, PLAY_ERROR, STOP, UNREADABLE, SESSION_SKIP;
    fun label(): String = when (this) { USER_NEXT -> "手动换下一条"; PREEMPTED -> "被点播打断"; MODE_SWITCH -> "切到只听音乐/留白"; BLOCKED -> "已屏蔽"; MISSING -> "素材不存在"; PLAY_ERROR -> "播放错误"; STOP -> "停止播讲"; UNREADABLE -> "内容读不出来"; SESSION_SKIP -> "本场不再播放" }
}

enum class SessionState { IDLE, PLAYING, PAUSED, TAKEOVER, MUSIC_ONLY, SILENCE, STOPPED }

