# Kakao Media Backup (카카오톡 사진 백업)

50~80대 중장년층 및 고령층 사용자가 복잡한 개발자 설정·API 키 입력·루팅·ADB 없이 **버튼 하나만으로** 카카오톡의 사진과 동영상을 수집하여 **Google 포토 클라우드 앨범** 또는 **휴대폰 갤러리 날짜별 폴더**에 원본 그대로 안전하게 백업하는 Android 애플리케이션입니다.

---

## 1. 주요 기능 요약

| 구분 | 구현 내용 |
| --- | --- |
| **고령층 맞춤 UI/UX** | Jetpack Compose + Material 3 기반, `#FEE500` 대형 메인 버튼(최소 높이 `64dp`, `20sp+` 굵은 글씨), 본문 `17sp+`, 제목 `28sp+`, 모든 아이콘-텍스트 병기, TalkBack 음성 라벨, 글자 크기 200% 확대 및 Galaxy Z Flip3 / Z Flip4 화면 회전 대응 |
| **무료 휴대폰 폴더 백업 (V1)** | OAuth 설정이나 로그인 없이 즉시 사용 가능. Android 11+ Scoped Storage(`MediaStore`)를 통해 `Pictures/KakaoMediaBackup/yyyy-MM-dd_HH-mm-ss/` 경로에 바이트 무변환 저장 및 SHA-256 쓰기 검증 수행 (클라우드 업로드와 완료 상태를 명확히 분리 표시) |
| **Google 포토 클라우드 백업 (V2)** | Google Identity Services(`AuthorizationClient`) 기반 OAuth 2.0 최소 권한(`photoslibrary.appendonly`) 연동, `카카오톡 백업_yyyy-MM-dd_HH-mm-ss` 앨범 자동 생성, 대용량 동영상 분할 Resumable Upload, `mediaItems:batchCreate` 등록 성공 개별 검증 |
| **원본 무결성 및 중복 방지** | 스트리밍 `SHA-256` 해시 계산, 이미지/동영상 재인코딩·리사이징·EXIF 제거 일절 없음, 만료 파일 및 캐시 썸네일 자동 분리(`UNAVAILABLE`), 기존 백업 중복 파일 건너뛰기 및 새 앨범 연결(`albums.batchAddMediaItems`) 유지 |
| **카카오톡 접근성 자동화** | 사용자 명시적 동의 및 직접 시작 시에만 동작(`com.kakao.talk` 범위 한정), `Resource ID → ContentDescription → Text → 노드 구조 분석 → 상대 좌표 비율` 5단계 탐색, 버전별 `KakaoUiAdapter`, 잠금/로그인/결제 화면 감지 시 즉시 안전 정지, 삭제·나가기 버튼 원천 차단, 알림바 상시 즉시 중단 버튼 제공 |
| **중단 후 완벽 재개** | Room DB + WorkManager(`DataSync` Foreground Service) 기반으로 강제 종료·네트워크 단절·재부팅 후에도 동일 `jobId`, `remoteAlbumId`, `resumableUploadUrl` 바이트 오프셋에서 이어서 실행 |

---

## 2. 기술 스택 및 요구 환경

- **Language**: Kotlin `2.2.21` (JVM Target 17)
- **Build System**: Gradle `8.11.1` (Kotlin DSL + Version Catalog `gradle/libs.versions.toml`), AGP `8.9.3`
- **SDK**: `minSdk = 30` (Android 11), `targetSdk = 36`, `compileSdk = 36`
- **UI**: Jetpack Compose (`BOM 2025.05.00`), Material 3
- **Architecture**: MVVM + Repository Pattern + Clean Orchestrator
- **Persistence & Async**: Room `2.7.2` (KSP), Jetpack DataStore `1.1.4`, WorkManager `2.10.1`, Kotlin Coroutines & Flow `1.10.1`
- **Auth & Cloud**: Google Identity Services (`play-services-auth:21.3.0`), Android Keystore (`AES/GCM/NoPadding` 256-bit), OkHttp `4.12.0` REST (`GooglePhotosApiClient`)
- **Test**: JUnit4, Robolectric `4.14.1`, OkHttp `MockWebServer`, Room Testing, Compose UI Test

---

## 3. 프로젝트 디렉토리 구조

```text
KakaoMediaBackup/
├── app/
│   └── src/
│       ├── main/
│       │   ├── java/com/kakaomediabackup/
│       │   │   ├── automation/       # 버전별 카카오톡 UI 어댑터, 5단계 탐색, 보안 화면 감지기
│       │   │   ├── auth/             # Google Identity Services OAuth 2.0 및 Keystore 토큰 암호화
│       │   │   ├── backup/           # 클라우드(V2) / 로컬(V1) 백업 실행 오케스트레이터
│       │   │   ├── data/             # 도메인 상태 모델 (9단계 MediaStatus 등)
│       │   │   ├── database/         # Room 엔티티, DAO, AppDatabase
│       │   │   ├── integrity/        # 스트리밍 SHA-256 해시, EXIF/동영상 메타데이터 및 썸네일 판별
│       │   │   ├── media/            # Share Intent 보안 파서, 임시 저장소, MediaStore 로컬 저장
│       │   │   ├── network/          # Google Photos API Resumable Upload & 지수 백오프 클라이언트
│       │   │   ├── repository/       # BackupRepository, SettingsRepository
│       │   │   ├── service/          # KakaoBackupAccessibilityService, 알림 즉시 중단 리시버
│       │   │   ├── ui/
│       │   │   │   ├── components/   # 64dp 대형 버튼, 카드, 접근성 동의 및 중복 선택 다이얼로그
│       │   │   │   ├── screens/      # 메인, 진행, 완료, 내역, 사용 방법, 설정 화면
│       │   │   │   └── theme/        # BackupDesign 컬러 팔레트 및 고령층 타이포그래피
│       │   │   ├── util/             # 한국어 날짜·용량 포맷, 민감정보 마스킹 로거(SafeLog)
│       │   │   ├── viewmodel/        # MainViewModel
│       │   │   └── worker/           # BackupUploadWorker (ForegroundInfo DataSync)
│       │   ├── res/                  # 자체 제작 클라우드 아이콘 벡터, 접근성 설정 XML, 문자열
│       │   └── AndroidManifest.xml
│       └── test/java/com/kakaomediabackup/  # 단위 및 통합 테스트 스위트
├── gradle/
│   └── libs.versions.toml            # Version Catalog
├── docs/
│   ├── GOOGLE_OAUTH_SETUP_GUIDE.md   # 개발자용 Google OAuth 최초 1회 설정 가이드
│   ├── USER_INSTALLATION_AND_USAGE_GUIDE.md # 고령층·가족용 쉬운 설치 및 사용 설명서
│   ├── TEST_RESULTS_REPORT.md        # 빌드 및 항목별 자동화 테스트 결과 보고서
│   ├── DEVICE_TEST_CHECKLIST.md      # Galaxy Z Flip3 / Z Flip4 실기기 검증 체크리스트
│   ├── KNOWN_LIMITATIONS.md          # 알려진 제한사항 및 외부 검증 구분 안내
│   └── PRIVACY_POLICY_DRAFT.md       # 개인정보 처리방침 초안
├── tests/
│   └── README.md                     # 테스트 구성 안내
├── build.gradle.kts
├── settings.gradle.kts
└── gradle.properties
```

---

## 4. 빌드 및 테스트 방법

```bash
# 1. Debug APK 빌드
./gradlew assembleDebug

# 2. 단위 및 통합 테스트 전체 실행
./gradlew testDebugUnitTest

# 3. 서명된 Release APK 빌드 (local.properties에 서명 키 설정 시 자동 서명)
./gradlew assembleRelease
```

### 배포 시 고유 패키지명 변경 방법
`gradle.properties` 파일의 `APP_APPLICATION_ID` 값을 원하는 고유 패키지명으로 변경한 뒤 빌드하면 됩니다.
```properties
APP_APPLICATION_ID=com.yourfamily.kakaobackup
```

---

## 5. 관련 문서 바로가기

- [개발자용 Google OAuth 최초 설정 가이드](docs/GOOGLE_OAUTH_SETUP_GUIDE.md)
- [사용자용 설치 및 사용 설명서](docs/USER_INSTALLATION_AND_USAGE_GUIDE.md)
- [UI 및 기능별 테스트 결과 보고서](docs/TEST_RESULTS_REPORT.md)
- [Galaxy Z Flip3 / Z Flip4 실기기 테스트 체크리스트](docs/DEVICE_TEST_CHECKLIST.md)
- [알려진 제한사항](docs/KNOWN_LIMITATIONS.md)
- [개인정보 처리방침 초안](docs/PRIVACY_POLICY_DRAFT.md)
