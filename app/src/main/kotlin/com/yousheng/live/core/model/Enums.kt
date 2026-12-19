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
    /** 手作阶段切换（选材/制作/展示/包装）：内容随阶段改变 */
    SET_STAGE,
    /** 仅分发器内部撤销使用，不对外暴露 */
    SET_FAVORITE, UNBLOCK,
    /** 按住说话的内部生命周期命令（悬浮窗 → 服务），不在 F-20 白名单 */
    PTT_BEGIN, PTT_END,
}

enum class AudioState { PENDING, SYNTHESIZING, READY, FAILED, NOT_REQUIRED }

enum class QueueItemStatus { PENDING, PLAYING, DONE, SKIPPED }

enum class PlayEventType { START, COMPLETE, SKIP, FAVORITE, BLOCK, TAKEOVER_BEGIN, TAKEOVER_END, PAUSE, RESUME, PRESET_CHANGE, PLAN_EXHAUSTED, SEGMENT_EXHAUSTED }

enum class SessionState { IDLE, PLAYING, PAUSED, TAKEOVER, MUSIC_ONLY, SILENCE, STOPPED }

/** 手作阶段（PRD「手作阶段切换」）：每个阶段偏好一组栏目；切阶段只调本场比重，不改方案库。 */
enum class CraftStage(val key: String, val label: String, val categories: List<String>, val note: String) {
    SELECT("select", "选材", listOf("gourd-craft", "history", "aesthetics"), "多讲选材、来历与审美"),
    MAKE("make", "制作", listOf("thoughts", "warm", "craft"), "多留白，少打断手作"),
    SHOW("show", "展示", listOf("work-story", "gourd-culture", "method"), "多讲作品故事与寓意"),
    PACK("pack", "包装", listOf("jokes", "riddles", "nostalgia"), "轻松收尾，闲聊与笑话");

    companion object {
        fun of(key: String?): CraftStage = entries.firstOrNull { it.key == key } ?: SELECT
    }
}
