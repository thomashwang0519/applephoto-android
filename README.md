# Mac Photos Library (`.photoslibrary`) 연동 안드로이드 사진 관리 앱

맥의 기본 **시스템 사진 보관함(`.photoslibrary`)**을 손상 없이 안전하게 연동(`PhotoKit` + 읽기 전용 `Photos.sqlite` AI 장면/장소 검색)하고, 안드로이드 로컬 갤러리(`MediaStore`) 사진까지 하나의 타임라인에서 통합 관리할 수 있는 프로젝트입니다.

## 디렉터리 구성

- `server/` — **macOS 상단 메뉴바 사진 서버 (`MacPhotosServer.app`, Swift 네이티브)**
  - 외부 패키지 의존성 0개 (`Photos`, `Network`, `SQLite3`, `CoreImage`, `ServiceManagement`)
  - 로컬 Wi-Fi 자동 탐색(`Bonjour _applephotos._tcp`) + `Tailscale` IP 자동 감지
  - 자체 서명 TLS(`HTTPS`, ECDSA P-256) 암호화 전송 + SHA-256 인증서 지문 고정(Certificate Pinning, 안드로이드 평문 HTTP 비활성화)
  - QR 코드 & 6자리 일회용 PIN 페어링 → Bearer 토큰 인증
  - `PHPersistentChangeToken` 기반 고속 증분 동기화, JPEG 썸네일 디스크 캐시, 원본 EXIF 다운로드, Live Photo 비디오 스트림, HTTP `206 Partial Content` 동영상 스트리밍
  - 공식 `PhotoKit` 기반 즐겨찾기, 앨범 생성·편집, 사진 삭제('최근 삭제된 항목' 이동), 대용량 스트리밍 업로드
- `android/` — **안드로이드 사진 앱 (`Kotlin` + `Jetpack Compose`, `minSdk 29`)**
  - Apple 사진 앱 감성(반투명 글래스 플로팅 알약 탭 바, OLED 순수 블랙 다크/라이트 모드, `#007AFF` 포인트 컬러) + 안드로이드 제스처 호환
  - **로컬 + 맥 서버 통합 타임라인**: 서버 전용 / 양쪽 보관됨(자동 중복 병합) / 미업로드 기기 전용 3단계 상태 관리
  - **핀치 줌 그리드 밀도 전환**, `연/월/일/모든 사진` 세그먼트 알약, 정사각형 ↔ 원본 비율 토글, 우측 고속 날짜 스크러버, 길게 눌러 드래그 다중 선택, 최신 사진 위/아래(Apple 방식) 전환
  - **전체 화면 상세 뷰어**: 탭 시 순수 블랙 몰입 모드, Live Photo 길게 눌러 영상·소리 재생, 하단 미니 필름스트립 + 5버튼 액션바, 아래로 당겨 닫기, 위로 올려 EXIF·보관 위치 바텀시트 열기
  - **데이터 유실 방지형 이중 삭제**:
    1. `안드로이드 기기에서만 삭제`: 이미 맥 서버에 보관된(`양쪽 보관됨`) 사진만 폰에서 지워 용량 확보 (서버에는 그대로 남아 조회·재다운로드 가능, 미업로드 로컬 사진은 자동 보호)
    2. `서버와 안드로이드 모두 삭제 (완전 삭제)`: 맥 사진 보관함과 안드로이드 로컬 저장소 양쪽에서 삭제

---

## 1. 맥 메뉴바 서버 빌드 및 실행 (`server/`)

Xcode가 설치된 맥에서 바로 빌드·실행할 수 있습니다.

```zsh
cd server
./bundle-app.sh
open build/MacPhotosServer.app
```

1. 실행 후 맥 상단 메뉴바 우측에 **사진 아이콘**이 나타납니다.
2. 아이콘을 클릭하고 **`[권한 허용]`**을 눌러 macOS 사진 보관함 접근을 승인합니다.
3. 팝오버에 표시되는 **QR 코드** 또는 **로컬 IP / Tailscale IP + 6자리 PIN**으로 안드로이드 앱과 페어링합니다.

---

## 2. 안드로이드 앱 빌드 및 설치 (`android/`)

### Android Studio 사용 시
1. **Android Studio (Ladybug 이상, JDK 17 내장)**에서 `android/` 폴더를 엽니다.
2. Gradle Sync 완료 후 안드로이드 기기를 연결하고 **Run (`▶`)**을 누르면 설치됩니다.

### 터미널(CLI) 빌드 시
JDK 17과 Android SDK가 설치된 환경에서:

```zsh
brew install openjdk@17 gradle
brew install --cask android-commandlinetools

cd android
gradle wrapper
./gradlew testDebugUnitTest assembleDebug
# 생성된 APK: android/app/build/outputs/apk/debug/app-debug.apk
```

## 서드파티 라이선스

- [Pretendard](https://github.com/orioncactus/pretendard) 폰트 — SIL Open Font License 1.1 ([licenses/Pretendard-OFL.txt](licenses/Pretendard-OFL.txt))
