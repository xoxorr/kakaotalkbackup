# UI 및 기능별 테스트 및 빌드 검증 결과 보고서

- **검증 일시**: 2026-12-05 (UTC)
- **실행 환경**: Ubuntu 24.04 Linux · OpenJDK 21.0.13 · Gradle 8.11.1 · Android SDK Platform 36 / Build-Tools 35.0.0
- **검증 명령**: `./gradlew assembleDebug testDebugUnitTest assembleRelease`

---

## 1. 자동화 테스트 실행 요약 (총 21개 테스트 / 21개 통과 / 실패 0)

| 테스트 스위트 | 테스트 수 | 실패 | 소요 시간 | 주요 검증 항목 |
| --- | :---: | :---: | :---: | --- |
| `IntegrityAndAuthUnitTest` | 5 | 0 | 0.635s | SHA-256 무변환 스트리밍 복사, KST 기준 날짜별 앨범/로컬 폴더명 생성, 0바이트 만료 파일 및 썸네일 전용 파일 제외, Keystore 암호화 토큰 저장/만료, 민감 로그 마스킹 |
| `GooglePhotosApiResilienceTest` | 3 | 0 | 0.977s | 대용량 분할 Resumable Upload, 중단 후 서버 오프셋(`query`) 이어받기, HTTP 429(`Retry-After`) 및 503 지수 백오프, HTTP 401 만료, Google 저장 용량 초과(`code=8`) 구분, 소켓 연결 끊김 복원력 |
| `BackupOrchestratorIntegrationTest` | 3 | 0 | 13.641s | Room 인메모리 DB 통합 백업, 토큰 만료 시 자동 갱신 후 재시도, SHA-256 중복 건너뛰기 + 기존 미디어의 새 앨범 등록(`batchAddMediaItems`), 실패 시 임시 파일 보존 및 재시도 성공 후 즉시 삭제, 일시정지/재개 |
| `KakaoAutomationTest` | 6 | 0 | 0.059s | 카카오톡 구버전(v9)/신버전(v10+) 어댑터 분기, 리소스 ID 변경 시 5단계 우선순위 폴백, 비밀번호/결제/외부앱 즉시 정지, 삭제·나가기 파괴적 클릭 차단, 선택 제한 팝업 최대 개수 동적 추출, 공유 시트 탐색 |
| `ShareAndComposeUiTest` | 4 | 0 | 6.797s | 다중 `ACTION_SEND_MULTIPLE` + `ClipData` 수신 및 내부 보호 경로 침투 차단, Z Flip 폭(`360dp`) + 글자 크기 `200%` 확대 렌더링 및 클릭, 가로 회전(`Landscape`) 대응, 로컬 저장 vs 클라우드 업로드 문구 분리, 접근성 권한 해제 시 자동 중단 |

---

## 2. 명세 14번 항목별 검증 매핑 및 실기기 구분

> **정직성 원칙 준수**: 본 리눅스 빌드 서버 환경에서는 JUnit4 · Robolectric · MockWebServer · Compose UI 테스트로 검증하였으며, 실제 스마트폰 및 상용 카카오톡 앱이 필요한 항목은 명확히 구분하여 표기합니다.

| 명세 요구 항목 | 자동화 테스트 결과 | 검증 방식 및 실기기 추가 확인 구분 |
| --- | :---: | --- |
| SHA-256 무결성 검사 | 통과 | 150KB 바이너리 스트림 바이트 일치 및 64자 해시 검증 완료 |
| 중복 파일 검사 | 통과 | 동일 세션 및 이전 백업 간 SHA-256 대조·제외·새 앨범 연결 검증 완료 |
| 다중 Share Intent 수신 | 통과 | `EXTRA_STREAM` 배열 + `ClipData` 병합·중복 제거·경로 보안 검증 완료 |
| 날짜별 앨범 생성 | 통과 | `카카오톡 백업_yyyy-MM-dd_HH-mm-ss` 및 `POST /v1/albums` 검증 완료 |
| 파일 저장 (로컬 / 임시 보관) | 통과 | 성공 검증 전 임시 파일 삭제 금지 및 성공 직후 삭제 검증 완료 |
| 백업 중단 및 재개 | 통과 | `PAUSED` 전환 및 Resumable 오프셋 `262,144` 바이트 재개 검증 완료 |
| 네트워크 연결 실패 | 통과 | 소켓 즉시 단절(`DISCONNECT_AFTER_REQUEST`) 지수 백오프 검증 완료 |
| 인증 토큰 만료 | 통과 | HTTP 401 수신 시 `forceRefresh=true` 토큰 갱신 후 자동 성공 검증 완료 |
| Google 저장 용량 부족 | 통과 | HTTP 200 응답 내부 `status.code = 8` 감지 및 `QUOTA_EXCEEDED` 전환 검증 완료 |
| HTTP 429 및 5xx | 통과 | `429 Retry-After` 및 `503` 발생 시 백오프 후 정상 완료 검증 완료 |
| 업로드 실패 및 재시도 | 통과 | 실패 항목 임시 파일 유지 및 `prepareFailedItemsForRetry` 재업로드 성공 확인 |
| 카카오톡 UI 변경 | 통과 (모의 트리) | 가상 `UiNode` 트리 5단계 폴백 검증 완료 · **실제 카카오톡 최신 버전은 실기기 체크리스트로 최종 확인 필요** |
| 만료된 사진 및 동영상 | 통과 | 0바이트·스트림 불가·썸네일 전용 파일을 `UNAVAILABLE`로 분리(정상 집계 제외) 검증 완료 |
| 화면 회전 | 통과 | Robolectric `w840dp-h360dp-land` 가로 모드 렌더링 및 재시도 클릭 검증 완료 |
| 글자 크기 확대 | 통과 | `fontScale = 2.0f` (200%) + Z Flip 폭(`w360dp`)에서 스크롤 및 버튼 클릭 검증 완료 |
| 접근성 권한 해제 | 통과 | 권한 해제 시 `AutomationRuntimeController` 즉시 무장 해제 검증 완료 |

---

## 3. APK 빌드 및 서명(`apksigner`) · SHA-256 검증 결과

| 산출물 | 크기 | 서명 검증 (`apksigner verify`) | 파일 SHA-256 해시 |
| --- | :---: | --- | --- |
| `app-debug.apk` | 65 MB | APK Signature Scheme v2 검증 통과 | `5c8d4054e128e25b26f7321150f0d76cb11cfe629d1cbf03d50d1c98ce18b068` |
| `app-release.apk` | 4.9 MB | APK Signature Scheme v3 검증 통과 (R8 최적화 적용) | `e6c5186ea3d8af6991e6b75f15b1c08e0b17fe8ebf9a649bcba893ee9ebac6d0` |

- **Debug 서명 인증서 SHA-1**: `FD:F7:9F:5A:5B:91:3B:FA:68:37:2D:6C:B4:B0:39:44:6B:EB:E9:E7`
- **Release 배포 테스트 서명 인증서 SHA-1**: `D1:79:22:BD:DE:9C:CA:A7:F5:D1:4D:63:35:4B:E4:22:88:C6:0B:E7`
