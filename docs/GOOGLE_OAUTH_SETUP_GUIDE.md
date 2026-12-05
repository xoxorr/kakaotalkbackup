# 개발자용 Google Cloud 및 OAuth 2.0 최초 1회 설정 가이드

본 앱(**카카오톡 사진 백업**)은 고령층 사용자가 API 키를 발급받거나 입력할 필요가 없도록 설계되었습니다.
개발자(또는 가족 관리자)가 최초 1회만 Google Cloud Console에서 Android OAuth 클라이언트를 등록하면, 사용자는 화면에서 **Google 계정 선택 및 허용 버튼만** 누르면 됩니다.

> **참고**: Google OAuth 등록 전에도 앱의 **무료 휴대폰 갤러리 폴더 저장 모드(V1)**는 별도 설정 없이 즉시 100% 동작합니다.

---

## 1. Google Photos Library API 정책 현황 (2025년 3월 개편 반영)

- 2025년 3월 31일부로 전체 라이브러리 읽기 권한(`photoslibrary`, `photoslibrary.readonly`, `photoslibrary.sharing`)은 폐지되었습니다.
- 본 앱이 사용하는 최소 권한인 **`https://www.googleapis.com/auth/photoslibrary.appendonly`는 공식 지원 유지 대상**이며 다음 기능을 수행합니다.
  - 앱 전용 새 앨범 생성 (`POST /v1/albums`)
  - 원본 바이트 Resumable 업로드 (`POST /v1/uploads`)
  - 미디어 항목 생성 및 앱 생성 앨범 등록 (`POST /v1/mediaItems:batchCreate`)
  - 본 앱이 이전 백업에서 업로드한 중복 미디어의 새 앨범 연결 (`POST /v1/albums/{albumId}:batchAddMediaItems`)

---

## 2. Google Cloud 프로젝트 및 API 활성화

1. [Google Cloud Console](https://console.cloud.google.com/)에 접속하여 새 프로젝트를 생성합니다 (예: `KakaoMediaBackup`).
2. 좌측 메뉴 **API 및 서비스 > 라이브러리**로 이동합니다.
3. **`Google Photos Library API`**를 검색하여 **사용(Enable)**을 누릅니다.

---

## 3. OAuth 동의 화면(Google Auth Platform) 구성

1. 좌측 메뉴 **Google Auth Platform > 브랜딩(동의 화면)**으로 이동합니다.
2. **외부(External)** 사용자 유형을 선택합니다.
3. 앱 이름(`카카오톡 사진 백업`), 지원 이메일, 개인정보처리방침 URL(`docs/PRIVACY_POLICY_DRAFT.md` 게시 URL)을 입력합니다.
4. **데이터 액세스(범위 / Scopes)** 메뉴에서 아래 최소 범위만 추가합니다:
   - `https://www.googleapis.com/auth/photoslibrary.appendonly`
   - `email` (연결된 계정 이메일 카드 표시용)
5. **대상(Audience) > 테스트 사용자(Test Users)**:
   - Google의 정식 OAuth 앱 검수(Verification) 완료 전이라도, **어머니·가족의 Gmail 주소를 테스트 사용자(최대 100명)로 등록**하면 즉시 제한 없이 클라우드 앨범 자동 백업(V2)을 사용할 수 있습니다.

---

## 4. Android OAuth 2.0 클라이언트 ID 생성 (핵심)

본 앱은 Google Identity Services(`AuthorizationClient`)를 사용하므로 소스코드에 비밀 키(Client Secret)를 넣지 않으며, **패키지 이름 + APK 서명 인증서 SHA-1 지문**으로 앱을 식별합니다.

### 4.1 서명 인증서 SHA-1 확인 명령

- **Debug APK용 SHA-1 확인**:
  ```bash
  keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android -keypass android | grep SHA1
  ```
- **Release 서명 키스토어 SHA-1 확인**:
  ```bash
  keytool -list -v -keystore keystore/release-distribution.jks -alias kakaobackup | grep SHA1
  ```
- 이미 빌드된 APK에서 직접 서명 지문 확인:
  ```bash
  /opt/android-sdk/build-tools/35.0.0/apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
  ```
- **현재 빌드된 APK의 서명 인증서 SHA-1 지문 (바로 사용 가능)**:
  - `KakaoMediaBackup-debug.apk` SHA-1: `FD:F7:9F:5A:5B:91:3B:FA:68:37:2D:6C:B4:B0:39:44:6B:EB:E9:E7`
  - `KakaoMediaBackup-release.apk` SHA-1: `D1:79:22:BD:DE:9C:CA:A7:F5:D1:4D:63:35:4B:E4:22:88:C6:0B:E7`
  *(정식 상용 스토어 배포 시에는 본인의 고유 업로드 키스토어로 재서명한 뒤 해당 SHA-1을 등록하세요.)*

### 4.2 클라이언트 등록

1. **Google Auth Platform > 클라이언트 > 클라이언트 만들기** 클릭
2. 애플리케이션 유형: **`Android`** 선택
3. 패키지 이름: `com.kakaomediabackup` (또는 `gradle.properties`의 `APP_APPLICATION_ID`에 설정한 고유 패키지명)
4. 위에서 확인한 **SHA-1 인증서 지문** 입력 후 **만들기** 클릭
   - 개발 중에는 Debug용 Android 클라이언트 1개, 배포 시에는 Release(또는 Play App Signing) SHA-1용 Android 클라이언트 1개를 각각 등록해 두면 두 APK 모두 즉시 동작합니다.

---

## 5. 일반 사용자 공개 배포 시 추가 확인 사항

1. **OAuth 민감 범위 검수(Verification)**: 테스트 사용자 외 불특정 다수에게 배포하려면 Google Cloud Console에서 `photoslibrary.appendonly` 사용 목적 데모 영상과 개인정보처리방침 링크를 제출하여 OAuth 검증을 완료해야 합니다.
2. **패키지명 변경**: 스토어 정식 출시 시 `gradle.properties`의 `APP_APPLICATION_ID`를 고유 도메인으로 변경할 수 있습니다.
