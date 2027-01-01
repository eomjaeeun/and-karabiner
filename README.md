# &karabiner

외부 블루투스·USB 키보드의 키를 [Karabiner-Elements](https://karabiner-elements.pqrs.org/)의 `complex_modifications` JSON으로 바꾸는 Android 앱입니다. 루팅이 필요 없고, 쓰던 키보드 앱(삼성 키보드, Gboard 등)을 바꾸지 않습니다.

> Karabiner-Elements 프로젝트와 관련이 없는 독립 구현입니다. An independent project, not affiliated with or endorsed by Karabiner-Elements.

**Android 13 이상**이 필요합니다.

## 설치

1. [Actions](../../actions/workflows/build.yml)의 최신 성공 실행에서 `andkarabiner-apk`를 받아 압축을 풉니다. GitHub 로그인이 필요합니다.
2. `andkarabiner.apk`를 기기에 설치합니다.
3. 앱을 열고 첫 설정을 따라갑니다. 키보드 연결, 접근성 켜기, 규칙 추가, Caps Lock 설정(선택), 눌러 보기의 5단계입니다.

### 설치가 막힐 때

- **“기기 보호를 위해 앱이 차단됨”:** 차단 창의 세부정보에 **무시하고 설치**가 있으면 누릅니다. 없으면 Play 스토어 → 프로필 → **Play 프로텍트** → 톱니바퀴에서 앱 검사를 끄고 설치한 뒤 **바로 다시 켭니다**. 꺼 둔 동안에는 악성 앱 검사가 되지 않습니다.
- **접근성을 켤 때 “액세스가 거부됨”:** 거부 창을 닫고, 앱 정보 화면 오른쪽 위 ⋮ → **제한된 설정 허용**을 누른 뒤 다시 켭니다. 이 메뉴는 한 번 거부된 뒤에 나타납니다.

### Caps Lock 설정

레이아웃 설정을 건너뛰면 Caps Lock을 누를 때마다 Android가 대문자 상태를 바꿉니다. 앱이 이를 보정하지만, 보정된 글자는 키보드 앱을 거치지 않아 한글이 조합되지 않습니다.

### DeX에서 쓰기 (직접 모드)

삼성 DeX에서는 접근성 서비스에 키가 오지 않습니다(One UI의 DeX 창에서 확인. 삼성이 의도한 동작인지는 모릅니다). **키보드 탭 → DeX에서도 쓰기**를 켜면 접근성을 거치지 않고 키보드를 직접 읽습니다. 루팅과 PC, Shizuku는 필요 없습니다.

1. **설정하기**를 누르고 알림을 허용합니다.
2. 개발자 옵션에서 **무선 디버깅**과 **USB 디버깅**을 켭니다. Wi-Fi에 연결되어 있어야 합니다.
3. 무선 디버깅 → **페어링 코드로 기기 페어링**의 6자리 코드를 이 앱의 알림에 입력합니다.

페어링은 한 번만 합니다. 재부팅하면 꺼지므로 무선 디버깅을 켜고 **시작**을 누르거나, **재부팅 후 자동으로 켜기**를 켜 둡니다.

작동 방식: 앱이 이 폰의 무선 디버깅에 접속해 adb 셸 권한의 프로세스를 띄웁니다. 이 프로세스가 외부 키보드를 독점해 읽고(evdev), 바꾼 키를 가상 키보드(uinput)로 입력합니다. 프로세스가 멈추면 키보드는 원래대로 돌아가고, 앱을 지우면 30초 안에 끝납니다.

무선 디버깅과 USB 디버깅을 켜 두면 이 폰에 연결할 수 있는 통로가 늘어납니다. 일부 금융 앱은 디버깅이 켜져 있으면 실행되지 않습니다.

## 예제 규칙

앱에는 들어 있지 않습니다. [examples/tab-caps.json](examples/tab-caps.json)을 받아 가져오면 쓸 수 있습니다.

| 입력 | 결과 |
|---|---|
| Tab 단독 | Tab |
| Tab + I / J / K / L | ↑ / ← / ↓ / → |
| Tab + N / M | Backspace / Forward Delete |
| Caps Lock 단독 | Escape |
| Caps Lock + 다른 키 | Ctrl + 그 키 |

Tab을 1초 이상 눌렀다 떼면 아무것도 입력되지 않습니다(Karabiner의 `to_if_alone` 기본값). Alt·Ctrl·Meta와 함께 누른 Tab은 바꾸지 않으므로 Alt+Tab이 그대로 작동합니다.

## 지원하는 JSON

`karabiner.json` 전체(선택된 프로파일), `{"title", "rules"}` 파일, 규칙 배열, 규칙 하나를 가져올 수 있습니다.

| | 지원 | 지원하지 않음 |
|---|---|---|
| manipulator | `basic` | `mouse_*` |
| `from` | `key_code`, `consumer_key_code`, `any`, `modifiers`, `simultaneous`, `simultaneous_options` | `pointing_button`, Apple 전용 키 |
| 출력 시점 | `to`, `to_if_alone`, `to_if_held_down`, `to_after_key_up`, `to_delayed_action` | `to_if_other_key_pressed` |
| 출력 내용 | `key_code`, `consumer_key_code`, `from_event`, `set_variable`, `modifiers`, `lazy`, `repeat`, `halt`, `conditions` | `shell_command`, `select_input_source`, `mouse_key`, `sticky_modifier`, `software_function`, 수식(`expression`), `caps_lock` 켜기 |
| 조건 | `variable_*`, `device_*`, `device_exists_*`, `frontmost_application_*` | `input_source_*`, `keyboard_type_*`, `event_changed_*`, `expression_*` |

- 지원하지 않거나 잘못된 항목이 있는 manipulator는 통째로 제외하고, JSON 위치와 이유를 화면에 표시합니다.
- `command`는 Android의 Meta 키, `option`은 Alt 키입니다.
- `frontmost_application_*`은 Android 패키지 이름(예: `com.termux`)과 비교합니다.
- `hold_down_milliseconds`는 경고를 표시하고 무시합니다.
- 변수와 수정자 상태는 키보드마다 따로 관리합니다. Karabiner는 모든 키보드가 공유합니다.

## 알아둘 제약

처음 세 가지는 접근성 방식에만 해당합니다. 직접 모드에서는 모든 키가 실제 키보드처럼 입력됩니다.

- **입력창이 활성일 때만 바꾼 키를 보낼 수 있습니다.** 웹페이지 본문처럼 입력창이 없는 곳에서는 방향키만 전달되고 Tab, Escape, Backspace 등은 전달되지 않습니다. 전달하지 못한 횟수는 로그 탭에 표시됩니다. 레이아웃을 설정했다면 Caps Lock + 키 조합은 원래 이벤트 그대로 지나가므로 이 제약을 받지 않습니다.
- **바꾼 키는 키보드 앱을 거치지 않습니다.** 한글 조합 중에 Tab + N을 누르면 자모가 아니라 글자 단위로 지워질 수 있습니다. 바꾸지 않은 키는 평소처럼 키보드 앱을 거칩니다.
- **글자 키에 `simultaneous`를 쓰면** 그 키는 잠시 대기한 뒤 키보드 앱을 거치지 않고 입력되어 한글이 조합되지 않습니다.
- 스마트폰 화면 키보드, 볼륨·전원 버튼, 헤드셋 버튼, 게임패드, 숫자패드만 있는 키보드는 바꾸지 않습니다.
- 직접 모드에서 `frontmost_application_*` 조건은 접근성도 켜져 있어야 작동합니다. 글자 키와 별도 장치로 잡히는 미디어 키는 바꾸지 않습니다. Caps Lock 표시등은 켜지지 않습니다.
- 스캔 코드가 [키 표](engine/src/main/kotlin/dev/andkarabiner/engine/Keys.kt)에 없는 특수 키는 그대로 둡니다.

## 검증 상태

푸시할 때마다 [Actions](../../actions/workflows/build.yml)에서 자동으로 검사합니다.

**에뮬레이터에서 실행해 확인합니다** (Android 13과 16, 가상 USB 키보드, Gboard, 일반 입력창):

- 첫 설정 5단계를 끝까지 넘길 수 있는지
- 규칙이 없을 때 키가 바뀌지 않는지
- 예제 규칙의 Tab 단독·레이어, Caps Lock 단독·Ctrl 조합(전체 선택, 복사, 붙여넣기, Ctrl+Shift+Z)
- 원래 Tab·글자 이벤트가 앱에 전달되지 않는지, 방향키 반복, 빠른 연속 입력, 키보드 재연결
- 직접 모드: 접근성을 끈 상태의 입력·Tab 레이어·Caps Lock·Cmd를 Ctrl로 바꾸는 규칙, 규칙 변경과 재연결, 프로세스가 죽은 뒤 키보드가 돌아오는지, 무선 디버깅 페어링부터 시작까지(Android 16만, 알림 입력은 제외)
- 내장 키보드가 바뀌지 않는지(Android 16만), 선택된 키보드 앱이 그대로인지

**단위 테스트로만 확인합니다:** JSON 해석, `simultaneous`, `to_if_held_down`, `to_delayed_action`, 장치·앱 조건, 레이아웃을 적용한 상태의 Caps Lock

**실제 폰과 외부 키보드 한 조합에서 사용자가 작동한다고 알려 왔습니다.** 기종과 항목별 결과는 기록하지 않았습니다.

**아직 확인하지 못했습니다:**

- 그 밖의 기기와 키보드, Samsung DeX에서의 직접 모드
- 페어링 알림에 코드 입력하기, 재부팅 후 자동으로 켜기, 앱을 지웠을 때의 정리
- Chrome, Termux
- 한글 조합 중의 동작
- 시스템 설정에서 Caps Lock 레이아웃을 선택했을 때의 동작
- 입력창이 없는 화면에서의 방향키 전달
- 앱 화면의 모양, 첫 설정에서 시스템 설정으로 이동하는 버튼

## 개인정보

키 입력은 기기 안에서만 처리하고 저장하지 않습니다. 직접 모드가 이 폰의 무선 디버깅과 통신하는 데 인터넷 권한이 필요하며, 앱은 이 폰 자신(`127.0.0.1`)에만 접속합니다. 로그 탭의 기록은 직접 켤 때만 메모리에 남습니다.

## 빌드

GitHub에 푸시하면 [Actions](.github/workflows/build.yml)가 단위 테스트, APK 빌드, 에뮬레이터 테스트를 실행합니다. 로컬에서는 JDK 17과 Android SDK 36이 필요합니다.

```bash
./gradlew :engine:test :adb:test :app:assembleRelease
```

서명 키를 등록하지 않으면 빌드마다 다른 디버그 키로 서명되어, 새 버전을 설치하기 전에 기존 앱을 지워야 합니다. 계속 업데이트하려면 저장소 Secrets에 `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`를 등록하세요. `v`로 시작하는 태그를 푸시하면 테스트를 통과한 APK가 Releases에 올라갑니다.

## 구조

| 위치 | 역할 |
|---|---|
| `engine/…/ConfigParser.kt` | Karabiner JSON 읽기와 검사 |
| `engine/…/Engine.kt` | 규칙 평가 (Android에 의존하지 않음) |
| `app/…/Keyboards.kt` | 외부 키보드 식별 |
| `app/…/RemapService.kt` | 키 이벤트 수신과 소비 |
| `app/…/KeySender.kt` | 바꾼 키 전달 |
| `engine/…/DirectKeyboard.kt` | 직접 모드의 키 입력 순서 |
| `app/…/direct/` | 직접 모드: 무선 디버깅 접속, 권한을 가진 프로세스, 설정 |
| `app/src/main/cpp/evdev.c` | evdev와 uinput 호출 |
| `adb/` | 페어링 암호(SPAKE2)와 adb 키 |
| `e2e/test.py` | 가상 USB 키보드로 하는 종단 테스트 |

기존 프로젝트 조사와 설계 근거는 [docs/research.md](docs/research.md)에 있습니다.

## 라이선스

아직 정하지 않았습니다. 다른 프로젝트에서 가져온 코드는 Gradle 래퍼(Apache-2.0)뿐입니다. 페어링 프로토콜은 Android와 BoringSSL 소스(Apache-2.0)를 참고해 새로 작성했습니다. TLS에는 [Conscrypt](https://github.com/google/conscrypt)(Apache-2.0)를 씁니다.
