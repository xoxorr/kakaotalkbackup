package com.kakaomediabackup.util

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.accessibility.AccessibilityManager
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 날짜·용량 한국어 포맷팅 및 기기 환경 점검 유틸리티.
 */
object FormatUtils {

    private val folderTimestampFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.KOREA)

    private val readableKoreanFormatter: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy년 M월 d일 a h:mm", Locale.KOREAN)

    /**
     * 기기 현재 시간대 기준으로 'yyyy-MM-dd_HH-mm-ss' 타임스탬프를 생성한다.
     */
    fun formatBackupTimestamp(
        instant: Instant = Instant.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        return folderTimestampFormatter.format(instant.atZone(zoneId))
    }

    /**
     * 명세 규격에 맞는 Google 포토 앨범 이름을 생성한다.
     * 형식: 카카오톡 백업_yyyy-MM-dd_HH-mm-ss
     */
    fun buildGooglePhotosAlbumTitle(
        instant: Instant = Instant.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        return "카카오톡 백업_${formatBackupTimestamp(instant, zoneId)}"
    }

    /**
     * 명세 규격에 맞는 휴대폰 로컬 백업 상대 경로를 생성한다.
     * 형식: Pictures/KakaoMediaBackup/yyyy-MM-dd_HH-mm-ss/
     */
    fun buildLocalBackupRelativePath(timestampFolder: String): String {
        val clean = timestampFolder.trim('/')
        return "Pictures/KakaoMediaBackup/$clean/"
    }

    /**
     * 고령층 사용자가 읽기 편한 한국어 날짜·시간 문자열로 변환한다.
     */
    fun formatReadableDateTime(
        epochMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        if (epochMillis <= 0L) return "기록 없음"
        return readableKoreanFormatter.format(Instant.ofEpochMilli(epochMillis).atZone(zoneId))
    }

    /**
     * 바이트 크기를 KB / MB / GB 단위의 읽기 쉬운 문자열로 변환한다.
     */
    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.KOREA, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.KOREA, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.KOREA, "%.0f KB", bytes / kb)
            else -> "${bytes} B"
        }
    }

    /**
     * 현재 앱의 접근성 서비스가 시스템 설정에서 활성화되어 있는지 확인한다.
     */
    fun isAccessibilityServiceEnabled(context: Context, serviceClass: Class<*>): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return false
        val enabledServices = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val expectedComponentPrefix = "${context.packageName}/${serviceClass.name}"
        val expectedShortPrefix = "${context.packageName}/.${serviceClass.simpleName}"
        val viaManager = enabledServices.any { info ->
            val id = info.id ?: ""
            id.equals(expectedComponentPrefix, ignoreCase = true) ||
                id.equals(expectedShortPrefix, ignoreCase = true) ||
                id.contains(serviceClass.name, ignoreCase = true)
        }
        if (viaManager) return true
        val secure = runCatching {
            android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
        }.getOrNull().orEmpty()
        return secure.split(':').any { it.contains(serviceClass.name, ignoreCase = true) ||
            it.equals(expectedShortPrefix, ignoreCase = true) }
    }

    /**
     * 기기에 카카오톡(com.kakao.talk)이 설치되어 있는지 확인한다.
     */
    fun isPackageInstalled(context: Context, packageName: String): Boolean {
        return try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    /**
     * 현재 인터넷 연결이 사용 가능한지 확인한다.
     */
    fun isNetworkConnected(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * 현재 Wi-Fi(비종량제) 네트워크에 연결되어 있는지 확인한다.
     */
    fun isUnmeteredWifiConnected(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }
}
