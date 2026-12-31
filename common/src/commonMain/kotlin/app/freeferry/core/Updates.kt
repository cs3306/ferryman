package app.freeferry.core

import kotlinx.coroutines.flow.StateFlow

/** 查新版、下载、安装。应用和内核是一体的，一起升。 */
interface Updates {
    val state: StateFlow<Update>

    /** 每天自动查一次。 */
    val auto: StateFlow<Boolean>
    fun setAuto(on: Boolean)

    fun check()

    /** 下载、核对、安装。下载时不断开；装好后应用自己重新打开，原来连着的自己连回去。 */
    fun install()

    /** 停掉下载。已经开始安装就停不了了。 */
    fun cancel()

    /** 这一版不再主动提醒。 */
    fun later()
}

sealed interface Update {
    /** 没有更新的版本。[checkedAt] null＝还没查成过。 */
    data class Latest(val checkedAt: Long?) : Update
    data object Checking : Update

    /** [remind]＝该主动提醒一次。 */
    data class Found(val release: Release, val remind: Boolean) : Update
    data class Loading(val release: Release, val progress: Float) : Update
    data class Installing(val release: Release) : Update

    /** [release] null＝查新版没查成。 */
    data class Failed(val release: Release?, val reason: Reason) : Update

    enum class Reason {
        /** 连不上 GitHub。 */
        Unreachable,

        /** 签名、大小或指纹对不上，已经删掉。 */
        Untrusted,
        NoSpace,

        /** 应用所在的位置不能改。安装包已经替用户打开，要他自己装。 */
        Manual,

        /** 用户在系统的确认框里点了取消，或者系统不让装。 */
        Declined,
        Failed,
    }
}

data class Release(val version: String, val notes: List<String>, val xray: String, val mihomo: String, val bytes: Long)
