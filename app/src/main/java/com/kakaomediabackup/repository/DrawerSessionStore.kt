package com.kakaomediabackup.repository

import android.content.Context
import com.kakaomediabackup.automation.AutomationRuntimeController
import com.kakaomediabackup.data.AutomationStage
import com.kakaomediabackup.media.DrawerFileMover

/**
 * 사진/동영상 전체 화면 백업의 설정(폴더 이름)과 지난 세션 숫자를 기기에 남긴다.
 * 앱이 꺼졌다 켜져도 완료 화면 숫자와 '지금 옮기기'가 동작하도록 하기 위함.
 */
class DrawerSessionStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("drawer_session", Context.MODE_PRIVATE)

    var folderName: String
        get() = DrawerFileMover.sanitizeFolderName(prefs.getString(KEY_FOLDER, DrawerFileMover.DEFAULT_FOLDER).orEmpty())
        set(value) = prefs.edit().putString(KEY_FOLDER, DrawerFileMover.sanitizeFolderName(value)).apply()

    fun save(s: AutomationRuntimeController.AutomationSessionState) {
        if (s.activeJobId == null) return
        prefs.edit()
            .putString(KEY_JOB, s.activeJobId)
            .putLong(KEY_START, s.drawerSessionStartMs)
            .putInt(KEY_TOTAL, s.drawerTotalCount ?: -1)
            .putInt(KEY_REQUESTED, s.drawerRequestedCount)
            .putInt(KEY_BATCHES, s.drawerBatchesDone)
            .putInt(KEY_MOVED, s.drawerMovedCount)
            .putInt(KEY_MOVE_FAILED, s.drawerMoveFailedCount)
            .putBoolean(KEY_NO_PERM, s.drawerMoveSkippedNoPermission)
            .putString(KEY_TAG, s.drawerStopTag)
            .putString(KEY_MSG, s.safetyHaltMessage)
            .putString(KEY_DUMP, s.drawerLastDumpPath)
            .putString(KEY_STATUS, s.drawerStatusText)
            .putBoolean(KEY_FINISHED, s.drawerFinished)
            .putString(KEY_STAGE, s.stage.name)
            .apply()
    }

    fun load(): AutomationRuntimeController.AutomationSessionState? {
        val job = prefs.getString(KEY_JOB, null) ?: return null
        val stage = runCatching { AutomationStage.valueOf(prefs.getString(KEY_STAGE, "").orEmpty()) }.getOrDefault(AutomationStage.PAUSED)
        val restoredStage = when (stage) {
            AutomationStage.COMPLETED, AutomationStage.STOPPED_BY_SAFETY -> stage
            else -> AutomationStage.PAUSED // 앱이 꺼지는 바람에 중간에 끊긴 경우
        }
        return AutomationRuntimeController.AutomationSessionState(
            isUserArmed = false,
            isPaused = false,
            activeJobId = job,
            stage = restoredStage,
            maxBatchSize = AutomationRuntimeController.MAX_BATCH_LIMIT,
            safetyHaltMessage = prefs.getString(KEY_MSG, null),
            drawerTotalCount = prefs.getInt(KEY_TOTAL, -1).takeIf { it >= 0 },
            drawerRequestedCount = prefs.getInt(KEY_REQUESTED, 0),
            drawerBatchesDone = prefs.getInt(KEY_BATCHES, 0),
            drawerMovedCount = prefs.getInt(KEY_MOVED, 0),
            drawerMoveFailedCount = prefs.getInt(KEY_MOVE_FAILED, 0),
            drawerMoveSkippedNoPermission = prefs.getBoolean(KEY_NO_PERM, false),
            drawerStopTag = prefs.getString(KEY_TAG, null),
            drawerLastDumpPath = prefs.getString(KEY_DUMP, null),
            drawerSessionStartMs = prefs.getLong(KEY_START, 0L),
            drawerStatusText = prefs.getString(KEY_STATUS, null),
            drawerFinished = prefs.getBoolean(KEY_FINISHED, false)
        )
    }

    fun clear() {
        val folder = prefs.getString(KEY_FOLDER, null)
        prefs.edit().clear().apply()
        if (folder != null) prefs.edit().putString(KEY_FOLDER, folder).apply()
    }

    private companion object {
        const val KEY_FOLDER = "folder"
        const val KEY_JOB = "job"
        const val KEY_START = "start"
        const val KEY_TOTAL = "total"
        const val KEY_REQUESTED = "requested"
        const val KEY_BATCHES = "batches"
        const val KEY_MOVED = "moved"
        const val KEY_MOVE_FAILED = "move_failed"
        const val KEY_NO_PERM = "no_perm"
        const val KEY_TAG = "tag"
        const val KEY_MSG = "msg"
        const val KEY_DUMP = "dump"
        const val KEY_STATUS = "status"
        const val KEY_FINISHED = "finished"
        const val KEY_STAGE = "stage"
    }
}
