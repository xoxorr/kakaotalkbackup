package com.kakaomediabackup.media

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import android.provider.MediaStore
import com.kakaomediabackup.util.SafeLog
import java.io.File

/**
 * 카카오톡 저장 버튼으로 받은 파일 중 '이번 백업을 시작한 뒤에 새로 생긴 것'만 전용 폴더로 옮긴다.
 *
 * - 복사가 아니라 이동(이름 바꾸기)이다. 같은 저장소 안이라 용량을 더 쓰지 않는다.
 * - '모든 파일 접근'(MANAGE_EXTERNAL_STORAGE) 권한이 있어야 한다. 없으면 아무것도 하지 않고 알려 준다.
 * - 원래 카카오톡 폴더에 있던 예전 파일은 건드리지 않는다(갤러리 등록 시각 DATE_ADDED가 시작 시각 이후인 것만).
 * - 이름이 겹치면 덮어쓰지 않고 '이름 (1).jpg'처럼 번호를 붙인다.
 * - 옮긴 뒤 미디어 스캔으로 갤러리에 반영한다.
 */
class DrawerFileMover(private val context: Context) {

    data class MoveResult(
        val moved: Int,
        val failed: Int,
        val skippedNoPermission: Boolean,
        val candidates: Int
    )

    private data class Candidate(val id: Long, val path: String, val relativePath: String, val name: String)

    fun hasAllFilesAccess(): Boolean = runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)

    fun targetDirectory(folderName: String): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), sanitizeFolderName(folderName))

    fun moveNewFiles(sinceEpochMs: Long, folderName: String): MoveResult {
        if (!hasAllFilesAccess()) return MoveResult(0, 0, skippedNoPermission = true, candidates = 0)
        val targetDir = targetDirectory(folderName)
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            SafeLog.w("Mover", "target mkdirs failed")
            return MoveResult(0, 0, skippedNoPermission = false, candidates = 0)
        }
        val targetRelative = "${Environment.DIRECTORY_PICTURES}/${targetDir.name}/"
        val candidates = queryCandidates(sinceEpochMs, targetRelative, targetDir)
        var moved = 0
        var failed = 0
        val scanPaths = ArrayList<String>()
        val now = System.currentTimeMillis()
        for (c in candidates) {
            val src = File(c.path)
            if (!src.exists()) continue
            // 아직 쓰는 중일 수 있는 파일(3초 안에 바뀐 것, 크기 0)은 다음 차례로 미룬다
            if (src.length() <= 0L || now - src.lastModified() < 3_000L) continue
            val dest = uniqueDestination(targetDir, src.name)
            val ok = runCatching { src.renameTo(dest) }.getOrDefault(false) || moveViaMediaStore(c, targetRelative, dest.name)
            if (ok) {
                moved++
                scanPaths.add(c.path)
                scanPaths.add(dest.absolutePath)
            } else {
                failed++
            }
        }
        if (scanPaths.isNotEmpty()) {
            runCatching { MediaScannerConnection.scanFile(context, scanPaths.toTypedArray(), null, null) }
        }
        return MoveResult(moved, failed, skippedNoPermission = false, candidates = candidates.size)
    }

    private fun queryCandidates(sinceEpochMs: Long, targetRelative: String, targetDir: File): List<Candidate> {
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DATA,
            MediaStore.Files.FileColumns.RELATIVE_PATH,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.OWNER_PACKAGE_NAME
        )
        val sinceSec = (sinceEpochMs / 1000L) - 2L
        val selection = "${MediaStore.Files.FileColumns.DATE_ADDED} >= ? AND " +
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?) AND " +
            "${MediaStore.Files.FileColumns.IS_PENDING} = 0"
        val args = arrayOf(
            sinceSec.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
        )
        val out = ArrayList<Candidate>()
        runCatching {
            context.contentResolver.query(uri, projection, selection, args, null)?.use { cur ->
                val iId = cur.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val iData = cur.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATA)
                val iRel = cur.getColumnIndexOrThrow(MediaStore.Files.FileColumns.RELATIVE_PATH)
                val iName = cur.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val iOwner = cur.getColumnIndexOrThrow(MediaStore.Files.FileColumns.OWNER_PACKAGE_NAME)
                while (cur.moveToNext()) {
                    val path = cur.getString(iData) ?: continue
                    val rel = cur.getString(iRel).orEmpty()
                    val owner = cur.getString(iOwner).orEmpty()
                    if (!isKakaoFile(owner, rel)) continue
                    if (rel.equals(targetRelative, ignoreCase = true) || path.startsWith(targetDir.absolutePath + "/")) continue
                    out.add(Candidate(cur.getLong(iId), path, rel, cur.getString(iName).orEmpty()))
                }
            }
        }.onFailure { SafeLog.w("Mover", "query failed: ${it.javaClass.simpleName}") }
        return out
    }

    private fun moveViaMediaStore(c: Candidate, targetRelative: String, newName: String): Boolean = runCatching {
        val itemUri = android.content.ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), c.id)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.RELATIVE_PATH, targetRelative)
            put(MediaStore.MediaColumns.DISPLAY_NAME, newName)
        }
        context.contentResolver.update(itemUri, values, null, null) > 0
    }.getOrDefault(false)

    companion object {
        const val DEFAULT_FOLDER = "카톡서랍백업"

        fun sanitizeFolderName(raw: String): String {
            val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "").trim().trim('.')
            return cleaned.take(40).ifEmpty { DEFAULT_FOLDER }
        }

        /** 카카오톡이 만든 파일인지: 소유 앱이 카카오톡이거나 폴더 경로에 KakaoTalk이 들어 있음. */
        fun isKakaoFile(ownerPackage: String, relativePath: String): Boolean =
            ownerPackage == "com.kakao.talk" || relativePath.contains("kakao", ignoreCase = true)

        /** 겹치지 않는 이름: a.jpg → a (1).jpg → a (2).jpg ... */
        fun uniqueName(existing: (String) -> Boolean, name: String): String {
            if (!existing(name)) return name
            val dot = name.lastIndexOf('.')
            val base = if (dot > 0) name.substring(0, dot) else name
            val ext = if (dot > 0) name.substring(dot) else ""
            var i = 1
            while (true) {
                val candidate = "$base ($i)$ext"
                if (!existing(candidate)) return candidate
                i++
            }
        }

        fun uniqueDestination(dir: File, name: String): File = File(dir, uniqueName({ File(dir, it).exists() }, name))
    }
}
