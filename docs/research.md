# 기존 프로젝트와 Android 입력 구조 조사

2026-12-28에 각 저장소의 소스 코드를 직접 읽고 정리했습니다. Android 동작은 AOSP `android16-release` 소스로 확인했습니다. **소스로 확인한 것**과 **실행해서 확인한 것**은 다릅니다. 실행 결과는 [README](../README.md#검증-상태)에 있습니다.

## 결론

- 포크하지 않고 새로 작성했습니다. 참고한 앱들은 다른 앱에 키를 보낼 때 자기 IME를 선택하게 하거나(Konkr Remap, TypeQ25, Key Mapper 기본 방식) 높은 권한을 씁니다(Key Mapper Expert Mode). 삼성 키보드·Gboard를 그대로 쓴다는 조건과 맞지 않습니다.
- 이벤트 수신과 소비는 접근성 서비스로, 전달은 Android 13에 추가된 접근성 서비스용 입력 연결로 합니다. IME를 바꿀 필요가 없습니다.
- Caps Lock만은 접근성 서비스로 완전히 막을 수 없어서, ExKeyMo·caps2ctrl과 같은 키보드 레이아웃 방식을 함께 씁니다.
- 참고 프로젝트에서 복사한 앱 코드는 없습니다. Gradle 래퍼(Apache-2.0)만 공식 배포본과 체크섬이 같은 파일을 넣었습니다.

## 프로젝트별 분석

| 프로젝트 | 확인한 커밋 | 라이선스 | 이벤트 수신 | 다른 앱으로 전달 | 장치 구분 |
|---|---|---|---|---|---|
| [TypeQ25](https://github.com/sriharshaKanukuntla/TypeQ25) | `5a9025a` (2026-01-11) | GPL-3.0 | IME `onKeyDown/Up` | `InputConnection.sendKeyEvent` | 키 이벤트는 구분하지 않음 |
| [Konkr Remap](https://github.com/pw-tf/Konkr-Remap) | `d9d408e` (2026-10-13) | **표시 없음** | 접근성 `onKeyEvent` | 자기 IME를 거쳐 `sendKeyEvent` | 가상 장치만 제외 |
| [Key Mapper](https://github.com/keymapperorg/KeyMapper) | `8ac9c5b` (2026-12-22) | GPL-3.0 | 접근성 서비스, 또는 권한 상승 후 evdev | IME 중계, 또는 `injectInputEvent` | 장치별 조건, `isExternal` 사용 |
| [ExKeyMo](https://github.com/ris58h/exkeymo) | `0cb5e14` (2026-05-05) | 정적 웹판은 표시 없음, 보관된 [서버판](https://github.com/ris58h/exkeymo-server)은 Unlicense | 없음 (레이아웃 파일) | 시스템이 처리 | 시스템 설정에서 키보드별 선택 |
| [caps2ctrl](https://github.com/jiazhoulvke/caps2ctrl) | `1efedf4` (2020-09-19) | Apache-2.0 | 없음 (레이아웃 파일) | 시스템이 처리 | 시스템 설정에서 키보드별 선택 |

GitHub에는 `caps2ctrl`이라는 저장소가 여러 개 있습니다. 표의 저장소는 그중 Android용입니다.

### TypeQ25
특정 물리 키보드 폰을 위한 완성형 IME입니다. Navigation Mode는 Ctrl 두 번 누르기로 고정된 뒤 키를 `sendKeyEvent`로 바꿔 보냅니다. 키보드 앱 자체를 대체하므로 공존 조건에 맞지 않습니다.

### Konkr Remap
수신 → 변환 → 전달 구조가 가장 단순하고 명확합니다. 접근성 서비스가 키를 소비하고, 함께 들어 있는 IME가 앱으로 보냅니다. 입력창이 없어도 키가 전달되는 장점이 있지만 그 IME가 선택되어 있어야 합니다. 라이선스 표시가 없으므로 코드를 재사용할 수 없습니다.

### Key Mapper
조합·길게 누르기·장치별 조건을 갖춘 가장 성숙한 프로젝트입니다. 규칙 모델이 독자 형식이라 Karabiner의 변수·`to_if_alone`·`simultaneous` 의미를 그대로 옮기려면 감지 알고리즘(2,000줄 이상)을 바꿔야 합니다. 변경 기록에 “Caps Lock을 바꿔도 여전히 대문자가 켜진다”는 문제가 있고, 앱은 이 경우 Expert Mode를 권합니다.

### ExKeyMo, caps2ctrl
키보드 레이아웃(`.kcm`)의 `map key`로 키 하나를 다른 키로 고정합니다. 시스템이 직접 적용하므로 어디서나 작동하지만, 단독/조합 구분이나 레이어 같은 동적 규칙은 표현할 수 없습니다.

## 입력 방식 비교

| | IME | 접근성 서비스 | 키보드 레이아웃 | Shizuku/ADB 권한 |
|---|---|---|---|---|
| 외부 키보드만 골라 처리 | 가능 | 가능 | 키보드별 선택 | 가능 |
| KeyDown/KeyUp 감지 | 가능 | 가능 | 해당 없음 | 가능 |
| 원래 이벤트 소비 | 가능 | 가능 | 고정 치환만 | 가능 |
| 변환 키 전달 | 가능, 입력창 밖도 가능 | **입력창이 활성일 때만** (Android 13+), 방향키는 예외 | 고정 치환만 | 어디서나 |
| 삼성 키보드·Gboard 공존 | 불가 | 가능 | 가능 | 가능 |
| 추가 권한 | IME 선택 | 접근성 허용 | 레이아웃 선택 | ADB 또는 Shizuku |

## AOSP에서 확인한 사실

1. **접근성 서비스의 전달 경로.** `flagInputMethodEditor`를 선언하면 `AccessibilityService.getInputMethod().getCurrentInputConnection().sendKeyEvent()`를 쓸 수 있습니다. 포커스된 뷰에 입력 연결이 없으면 `InputMethodManager`가 접근성 쪽에 `null`을 넘기므로 보낼 곳이 없습니다.
2. **외부 장치.** `EventHub`가 장치를 외부로 분류하면 `InputDevice.isExternal()`에 나타납니다.
3. **Caps Lock.** `libs/input/Keyboard.cpp`의 `toggleLockedMetaState`는 키를 뗄 때 상태를 바꿉니다. 이 처리는 접근성 필터보다 앞에 있어서, 키를 소비해도 대문자 상태는 바뀝니다. 레이아웃의 `map key`는 그보다 먼저 적용됩니다.
4. **키 반복.** `InputDispatcher::notifyKey`는 필터를 호출할 때 `repeatCount`를 항상 0으로 둡니다. 소비한 키의 반복은 앱이 직접 만들어야 합니다.
5. **키 식별.** 레이아웃이 키 코드를 바꿔도 스캔 코드는 그대로입니다. 그래서 규칙은 스캔 코드를 기준으로 맞춥니다.

## Karabiner 동작의 기준

[Karabiner-Elements](https://github.com/pqrs-org/Karabiner-Elements) `6fd913b`(2026-12-25, Unlicense)의 `src/share/manipulator`를 기준으로 작성했습니다. 주요 대응은 다음과 같습니다.

- 규칙 선택과 수정자 검사: `basic.hpp`, `from_modifiers_definition.hpp`
- 동시 입력: `basic.hpp`의 `find_input_match`
- `to` 목록에서 마지막 항목만 눌린 상태로 유지: `pipeline_output_state.hpp`
- `to_if_alone` 취소, `to_if_held_down`, `to_delayed_action`: 같은 폴더의 각 파일
