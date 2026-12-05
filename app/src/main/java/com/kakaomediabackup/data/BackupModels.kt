package com.kakaomediabackup.data

import kotlinx.serialization.Serializable

/**
 * 백업 저장 방식.
 * - GOOGLE_PHOTOS_CLOUD: Google Photos Library API를 통한 클라우드 앨범 생성 및 직접 업로드 (V2)
 * - LOCAL_DEVICE_FOLDER: 휴대폰 갤러리(MediaStore Pictures/KakaoMediaBackup/...) 무료 저장 (V1 대체 모드)
 *   주의: 로컬 저장 완료는 클라우드 업로드 완료와 명확히 구분하여 표시한다.
 */
enum class BackupMode {
    GOOGLE_PHOTOS_CLOUD,
    LOCAL_DEVICE_FOLDER
}

/**
 * 개별 미디어 파일의 백업 생명주기 상태 (명세 9번 기준 9개 상태).
 */
enum class MediaStatus {
    PENDING,      // 대기 중
    SELECTED,     // 자동화에서 선택됨
    RECEIVED,     // 공유 Intent로 앱이 수신함
    VERIFIED,     // SHA-256 및 원본 메타데이터 검증 완료 (썸네일 아님 확인)
    UPLOADING,    // Google 포토 업로드 또는 로컬 MediaStore 기록 진행 중
    UPLOADED,     // 백업 저장 완료 (destinationMode로 클라우드/로컬 구분)
    DUPLICATE,    // 이전 백업과 동일한 SHA-256 중복 파일로 제외됨
    FAILED,       // 네트워크·API·I/O 오류로 실패 (재시도 가능)
    UNAVAILABLE   // 만료된 사진/동영상 또는 썸네일만 존재하여 원본 확보 불가
}

/**
 * 백업 작업(세션) 단위 상태.
 */
enum class BackupJobStatus {
    COLLECTING,             // 카카오톡에서 미디어 선택 및 공유 수집 중
    PROCESSING,             // 수신된 파일 검증 및 백업 진행 중
    PAUSED,                 // 사용자가 일시정지함
    AUTH_REQUIRED,          // Google 토큰 만료/철회로 재연결 필요
    QUOTA_EXCEEDED,         // Google 계정 용량 또는 기기 저장공간 부족
    COMPLETED,              // 모든 대상 백업 완료
    COMPLETED_WITH_ISSUES,  // 백업 종료되었으나 실패 또는 확인 필요 항목 존재
    CANCELLED               // 사용자가 백업 중단함
}

/**
 * 동일 SHA-256 해시 파일 발견 시 처리 정책.
 */
enum class DuplicatePolicy {
    SKIP_UPLOAD_KEEP_ALBUM_LINK, // 중복 업로드는 생략하되 가능한 경우 새 앨범에 등록 유지 (기본 권장)
    REUPLOAD_ALL,                // 중복이어도 이번 백업에 새로 저장
    ASK_EVERY_TIME               // 중복 파일 발견 시 사용자에게 선택 창 표시
}

/**
 * 임시 파일 정리 정책.
 * 백업 성공이 완전히 검증되기 전에는 절대 임시 파일을 삭제하지 않는다.
 */
enum class TempFileCleanupPolicy {
    IMMEDIATE_AFTER_VERIFIED_SUCCESS, // 백업 성공 검증 직후 임시 파일 즉시 정리 (기본값)
    KEEP_FOR_24_HOURS                 // 백업 성공 검증 후 24시간 뒤 자동 정리
}

/**
 * 카카오톡 접근성 자동화 진행 단계.
 */
enum class AutomationStage(val koreanDescription: String) {
    IDLE("대기 중"),
    LAUNCHING_KAKAOTALK("카카오톡을 실행하고 있어요"),
    SELECTING_CHATROOM("채팅방 목록을 확인하고 있어요"),
    OPENING_CHAT_MENU("채팅방 메뉴를 열고 있어요"),
    ENTERING_MEDIA_ARCHIVE("사진·동영상 모아보기로 이동하고 있어요"),
    ENABLING_MULTI_SELECT("여러 장 선택 기능을 켜고 있어요"),
    SELECTING_MEDIA_BATCH("사진과 동영상을 선택하고 있어요"),
    SCROLLING_FOR_MORE("다음 사진과 동영상을 찾고 있어요"),
    SHARING_SELECTED_BATCH("선택한 사진·동영상을 백업 앱으로 보내고 있어요"),
    SELECTING_SHARE_TARGET("백업 앱으로 전달을 완료하고 있어요"),
    WAITING_FOR_DRAWER_SCREEN("카카오톡 '사진/동영상' 전체 화면을 기다리고 있어요"),
    DOWNLOADING_BATCH("카카오톡이 사진을 휴대폰에 저장하고 있어요"),
    MOVING_FILES("저장된 사진을 백업 폴더로 옮기고 있어요"),
    PAUSED("자동 선택이 잠시 멈추었어요"),
    STOPPED_BY_SAFETY("안전을 위해 자동 조작을 멈추었어요"),
    COMPLETED("카카오톡 미디어 수집을 마쳤어요")
}

/**
 * 원본 파일에서 추출한 EXIF 및 미디어 메타데이터 요약.
 * 위치 좌표(GPS) 등 민감한 정보는 외부로 노출하지 않고 원본 바이트만 그대로 보존한다.
 */
@Serializable
data class MediaMetadataInfo(
    val width: Int? = null,
    val height: Int? = null,
    val dateTimeOriginal: String? = null,
    val cameraMake: String? = null,
    val cameraModel: String? = null,
    val orientation: Int? = null,
    val durationMs: Long? = null
)

/**
 * Google 계정 연결 상태 모델.
 */
data class GoogleAccountState(
    val isConnected: Boolean = false,
    val email: String? = null,
    val hasPhotosAppendScope: Boolean = false,
    val tokenExpiresAtEpochMs: Long = 0L,
    val statusMessage: String = "계정 연결이 필요합니다.",
    val isOAuthConfiguredHint: Boolean = true
)

/**
 * 사용자 환경 설정 모델.
 */
data class AppSettings(
    val preferredBackupMode: BackupMode = BackupMode.GOOGLE_PHOTOS_CLOUD,
    val duplicatePolicy: DuplicatePolicy = DuplicatePolicy.SKIP_UPLOAD_KEEP_ALBUM_LINK,
    val wifiOnlyUpload: Boolean = false,
    val tempCleanupPolicy: TempFileCleanupPolicy = TempFileCleanupPolicy.IMMEDIATE_AFTER_VERIFIED_SUCCESS,
    val accessibilityDisclosureAccepted: Boolean = false,
    val maxShareBatchSize: Int = 30
)
