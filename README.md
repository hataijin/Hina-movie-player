# Hina player

안드로이드용 로컬 동영상 플레이어 앱입니다. PC에서 기기 내장 공유 저장소로 복사한 동영상과 자막을 깔끔하게 탐색하고, 가로 전체화면·제스처 탐색·백그라운드 오디오 재생을 지원합니다.

## 주요 기능

### 파일 브라우저 & 즐겨찾기
- **사용자 공유 저장소 접근**: 시스템 폴더를 제외한 내장 공유 저장소(`/storage/emulated/0`)에 접근 권한을 요청하고 폴더·파일을 탐색합니다.
- **상/하단 분할 화면**: 상단에 즐겨찾기한 폴더를 최대 3개까지 표시하고, 하단에서 폴더와 동영상 파일을 탐색합니다.
- **동영상 필터링 & 자연 정렬**: 목록에는 폴더와 동영상 파일(`.mp4`, `.mkv`, `.avi`, `.mov`, `.webm`, `.ts` 등)만 표시되며 숫자 순서(`ep2` -> `ep10`)로 정렬됩니다.
- **파일 삭제**: 파일 목록에서 동영상을 롱클릭하면 삭제 확인 대화상자 후 파일을 삭제할 수 있습니다.
- **마지막 재생 바로 재생**: 파일 목록 최하단 고정 버튼으로 마지막에 시청했던 동영상을 저장된 위치부터 즉시 이어볼 수 있습니다.

### 동영상 플레이어 & 제스처
- **가로 전체화면 재생**: 동영상 클릭 시 가로모드(`landscape`, 한 방향 고정) 전체화면으로 재생되며, 메뉴는 기본 숨김 상태로 시작합니다.
- **재생 위치 기억**: 파일별로 마지막 재생 위치를 SQLite에 자동 저장하고 다음 재생 시 해당 위치부터 이어봅니다.
- **자막 지원**: 영상 내장 자막 및 같은 폴더의 외부 자막(`.srt`, `.vtt`, `.ass`, `.ssa`, `.ttml`, `.smi`, `.sami`)을 자동 로드합니다. 한글 인코딩(`UTF-8`, `MS949`/`EUC-KR`) 자동 판별, `.smi` -> `.vtt` 변환, 자막 선택 다이얼로그를 지원합니다.
- **터치 메뉴 & 종료**:
  - 화면 한 번 터치 시 하단 메뉴(이전 파일, 10초 뒤, 재생/일시정지, 10초 앞, 다음 파일, 탐색바)와 좌상단 대형 `X` 종료 버튼이 표시/숨김됩니다.
  - 좌상단 `X` 버튼 또는 시스템 백버튼(스와이프 백 포함) 입력 시 재생을 완전히 종료하고 파일 목록으로 복귀합니다.
- **더블탭 재생/일시정지**: 재생 중 화면을 더블탭하면 재생/일시정지를 전환합니다.
- **좌우 슬라이드 탐색**: 재생 중 화면을 좌우로 드래그해 영상을 앞/뒤로 이동합니다.
  - 일반 터치와 구분하기 위해 초반 미세 이동은 무시(데드존 `36dp`)합니다.
  - 시스템 스와이프 백과의 충돌을 막기 위해 양쪽 가장자리(`48dp` 및 시스템 제스처 영역)에서 시작하는 슬라이드는 무시합니다.
  - 화면 중앙에서 끝까지(화면 폭의 절반) 이동 시 약 2분(120초) 이동합니다.
- **백그라운드 오디오 재생**: 홈 이동이나 앱 전환 시에도 `Media3 MediaSessionService`를 통해 소리가 계속 재생되며, 알림창을 통해 복귀할 수 있습니다.

## 기술 스택

- **Language**: Kotlin (AGP 9.1.0 Built-in Kotlin)
- **Build**: Gradle 9.3.1, Android Gradle Plugin 9.1.0, Compile SDK 36, Min SDK 26, Target SDK 35
- **Media**: AndroidX Media3 (`media3-exoplayer`, `media3-ui`, `media3-session`) `1.11.1`
- **UI**: AndroidX AppCompat, Material 3, RecyclerView, ViewBinding
- **Storage**: `SQLiteOpenHelper` (파일별 재생 위치) + `SharedPreferences` (즐겨찾기·최근 폴더·마지막 재생 파일)

## 프로젝트 구조

```text
app/src/main/java/com/hina/player/
├── HinaApplication.kt               # 앱 초기화 및 저장소 인스턴스
├── MainActivity.kt                  # 권한 요청, 즐겨찾기, 파일 브라우저, 마지막 재생 바
├── data/
│   └── HinaStorage.kt               # 즐겨찾기(최대 3개), 재생 위치 SQLite, 마지막 재생 기록
├── files/
│   └── VideoFileScanner.kt          # 공유 저장소 스캔, 동영상 필터링, 자연 정렬
├── subtitle/
│   └── SubtitleUtils.kt             # 외부 자막 탐색, 한글 인코딩 판별, SMI -> WebVTT 변환
├── playback/
│   ├── MediaItemFactory.kt          # MediaItem 및 자막 트랙 구성
│   └── PlaybackService.kt           # 백그라운드 오디오 재생용 MediaSessionService
├── player/
│   ├── PlayerActivity.kt            # 가로 전체화면 플레이어, 컨트롤 UI, 자막 선택
│   └── PlayerGestureController.kt   # 단일/더블탭 및 좌우 슬라이드 탐색 제스처
└── ui/
    └── FileBrowserAdapter.kt        # 파일 브라우저 RecyclerView 어댑터
```

## 빌드 및 테스트

```powershell
# 단위 테스트 실행
.\gradlew.bat testDebugUnitTest

# 디버그 APK 빌드
.\gradlew.bat assembleDebug

# 릴리즈 APK 빌드 (keystore.properties가 없으면 로컬 테스트용 debug 서명 키로 자동 서명)
.\gradlew.bat assembleRelease
```

정식 릴리즈 서명 키를 사용하려면 프로젝트 루트에 `keystore.properties` 파일을 생성합니다(`.gitignore`에 포함됨):

```properties
storeFile=path/to/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```
