# 테스트 구성 안내 (`tests/`)

Android Gradle 표준 구조에 따라 실행 가능한 전체 JUnit4 · Robolectric · MockWebServer · Compose UI 단위/통합 테스트 코드는 아래 경로에 위치합니다:

- [`app/src/test/java/com/kakaomediabackup/IntegrityAndAuthUnitTest.kt`](../app/src/test/java/com/kakaomediabackup/IntegrityAndAuthUnitTest.kt)
  - SHA-256 스트리밍 무변환 복사 검증, 날짜별 앨범/로컬 폴더 생성 포맷 검증, 만료 파일 및 썸네일 전용 파일 제외 검증, Android Keystore 토큰 저장소 및 민감 정보 로그 마스킹 검증
- [`app/src/test/java/com/kakaomediabackup/GooglePhotosApiResilienceTest.kt`](../app/src/test/java/com/kakaomediabackup/GooglePhotosApiResilienceTest.kt)
  - Google Photos Resumable Upload 분할 업로드, 중단 후 오프셋 재개(`query`), HTTP 429 (`Retry-After`) 및 503 지수 백오프, HTTP 401 만료, Google 저장 공간 부족(`code=8`), 네트워크 소켓 끊김 검증
- [`app/src/test/java/com/kakaomediabackup/BackupOrchestratorIntegrationTest.kt`](../app/src/test/java/com/kakaomediabackup/BackupOrchestratorIntegrationTest.kt)
  - Room DB 연동 엔드투엔드 백업, 토큰 만료 시 자동 갱신 후 재시도, SHA-256 중복 파일 건너뛰기 및 기존 백업 미디어의 새 앨범 연결(`batchAddMediaItems`), 실패 시 임시 파일 유지 및 재시도 성공 후 자동 정리, 일시정지 및 재개 검증
- [`app/src/test/java/com/kakaomediabackup/KakaoAutomationTest.kt`](../app/src/test/java/com/kakaomediabackup/KakaoAutomationTest.kt)
  - 카카오톡 버전별 어댑터 선택, UI 변경 시 5단계 우선순위 폴백, 비밀번호/결제/외부앱 감지 즉시 중단, 삭제·나가기 버튼 원천 차단, 선택 제한 개수 동적 감지 검증
- [`app/src/test/java/com/kakaomediabackup/ShareAndComposeUiTest.kt`](../app/src/test/java/com/kakaomediabackup/ShareAndComposeUiTest.kt)
  - 다중 Share Intent(`ACTION_SEND_MULTIPLE` + `ClipData`) 수신 및 내부 경로 침투 방어, 갤럭시 Z Flip 해상도 + 글자 크기 200% 확대 렌더링, 가로 화면 회전, 로컬 vs 클라우드 완료 표시 분리, 접근성 권한 해제 시 자동 중단 검증

## 전체 테스트 실행 명령

```bash
./gradlew testDebugUnitTest --no-daemon
```
