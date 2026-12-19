# 요람 안내서

[English](guide.md) · [README로 돌아가기](../README.ko.md)

## 화면

<table>
  <tr>
    <td align="center" width="50%"><img src="images/photo-sent.png" width="280" alt="폰에서 Claude Code로 보낸 참고 사진"><br><sub>에이전트에게 사진이나 파일 보내기. 해당 기기의 <code>~/yorahm-files</code>에 올라갑니다</sub></td>
    <td align="center" width="50%"><img src="images/photo-received.png" width="280" alt="Claude Code가 만든 그림을 폰에서 미리보기"><br><sub>에이전트가 만든 그림도 대화 화면에서 바로 보입니다</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="images/model-effort.png" width="280" alt="이 세션의 모델과 effort"><br><sub>이 세션에만 적용되는 모델·effort 변경</sub></td>
    <td align="center"><img src="images/subagent.png" width="280" alt="서브에이전트가 받은 작업과 결과"><br><sub>서브에이전트의 작업과 결과 확인</sub></td>
  </tr>
  <tr>
    <td align="center"><img src="images/notifications.png" width="280" alt="응답을 기다리는 세션과 끝난 세션의 알림"><br><sub>세션이 응답을 기다리거나 끝나면 알림. 앱을 닫아도 옵니다</sub></td>
    <td align="center"><img src="images/new-session.png" width="280" alt="새 에이전트 세션: 명령·기기·폴더"><br><sub>원하는 기기와 폴더에서 새 에이전트 세션 시작</sub></td>
  </tr>
</table>

<p align="center">
  <img src="images/place-picker.png" alt="큰 화면에서 새 세션을 열 위치 고르기">
  <br><sub>큰 화면에서는 새 세션을 열 위치를 고를 수 있습니다</sub>
</p>

설정의 *5. Claude 스킬*을 설치해 두면, Claude Code에게 "오른쪽으로 창 나눠서 자식 세션 열어"처럼 말해 옆 창에 세션을
열게 하거나 파일을 보여 달라고 할 수 있습니다.

사용량 막대는 Claude 주간 한도, Codex 한도, Antigravity CLI의 공식 한도 그룹을 보여 줍니다. Claude 5시간 한도와 Fable 사용량은 아직 표시하지 않습니다.

## Codex

요람에서 **새 세션 → Codex**를 고르면 앱이 `--no-daemon` 옵션을 붙여 실행하므로, 같은 대화 화면에서 메시지를 읽고
보낼 수 있습니다. 직접 시작하려면 `hc` 터미널의 작업 폴더에서 다음을 실행합니다.

```sh
codex --no-daemon
```

공유 서버를 쓰는 기존 Codex 세션은 **Codex 대화 연결**로 앱에서 읽을 수 있습니다. 그 세션에 메시지를 보낼 때는
**터미널 화면**을 씁니다.

## Antigravity CLI

요람에서 **새 세션 → Antigravity**를 고르거나 `hc` 터미널에서 `agy`를 실행합니다. 실행 중인 각 `agy` 프로세스가 열어 둔
파일 디스크립터로 자기 대화 기록만 정확히 연결하므로, 같은 폴더에 여러 세션을 띄워도 기록이 섞이지 않습니다.

- **모델과 effort:** 한 세션에만 적용하려면 새 세션을 열 때 `--model`, `--effort`, 실행 모드(`--mode auto`,
  `--mode accept-edits`, `--mode plan`, `--sandbox`, `--dangerously-skip-permissions`)를 지정합니다. 열린 세션에서는
  대화 머리말의 모델 칩을 눌러 버튼으로 모델과 effort를 바꿉니다. `agy`는 열린 세션에서 바꾼 값을 호스트 전역
  `settings.json`에 저장하므로 새 세션도 그 값으로 시작합니다. 고르는 창에도 이 내용이 나옵니다.
- **사용량:** 앱이 앞 화면에 있는 동안 `agy usage --json`을 조회해 호스트가 돌려준 한도 그룹과 구간만 공용
  사용률·잔여율 기준으로 표시합니다.
- **승인과 시작:** 명령 권한 요청은 전역 저장 없이 1회 허용(`1`)하거나 취소(`Esc`)합니다. 로그인 대기와 폴더 신뢰
  확인 화면은 **터미널 화면**에서 처리합니다.

## 단축키

태블릿, 삼성 DeX, 블루투스 키보드에서 쓸 수 있습니다. 앱에서 `Ctrl+/`를 누르면 전체 목록이 나옵니다.

| 키 | 동작 |
|---|---|
| `Enter` · `Shift+Enter` | 보내기 · 줄바꿈 |
| `Ctrl+Shift+T` | 새 탭 |
| `Ctrl+Shift+E` · `Ctrl+Shift+O` | 창을 오른쪽 · 아래로 나누기 |
| `Ctrl+Alt+E` · `Ctrl+Alt+O` | 오른쪽 · 아래에 새 탭 묶음 |
| `Alt+H` `Alt+J` `Alt+K` `Alt+L` | 왼쪽 · 아래 · 위 · 오른쪽 창으로 이동 |
| `Ctrl+Shift+W` | 창 닫기 |
| `Ctrl+Shift+Enter` | 창 최대화 · 되돌리기 |
| `Ctrl+Shift+=` | 창 크기 균등하게 |
| `Ctrl+Tab` · `Ctrl+Shift+Tab` | 다음 · 이전 탭 (DeX가 `Ctrl+Tab`을 가로채면 `Ctrl+Shift+]` · `[`) |
| `Alt+1`…`Alt+9` | 1–9번 탭 |
| `Ctrl+1`…`Ctrl+9` | 1–9번 작업 공간 |

새 세션 위치 고르기: `1`–`9` 또는 방향키와 `Enter`, 취소는 `Esc`.

## 기기

각 기기에는 Tailscale, Tailscale 네트워크에서 접속 가능한 SSH 서버, `~/.local/bin/hc` 위치의 `hc`, `python3`가
필요합니다. Claude Code, [Codex CLI](https://developers.openai.com/codex/cli/), Antigravity CLI(`agy`) 중 쓰려는 에이전트를 해당 기기에 설치하고 로그인해 둡니다. 항상 켜 두는 기기 하나는 *배경 기기*로 쓰는데, 앱을 닫아도 이 기기를 통해 알림이 옵니다. 배경 기기에는
`jq`도 필요합니다. 같은 목록을 에이전트용으로 쓴 문서가 [setup-with-agent.md](setup-with-agent.md)(영어)입니다.

## 짝짓기

간편한 방법은 모든 기기에 SSH로 접속할 수 있고, `hc`가 그 기기들을 원격 기기로 알고 있는 PC에서 진행합니다. 폰이
모든 기기와 한 번에 짝지어집니다.

1. PC에서 `python3 tools/sct_pair.py --init`을 실행합니다. `hc machine ls`, SSH 설정, Tailscale 기기 목록을 바탕으로
   `~/.config/sct/pair.json` 초안을 만들고, 확인할 점을 알려 줍니다. 이미 파일이 있으면 덮어쓰지 않습니다. 파일
   형식은 다음과 같습니다.

   ```json
   {
     "hosts": [
       {"name": "desk", "address": "100.x.y.z", "user": "you"},
       {"name": "server", "address": "100.x.y.z", "user": "you", "ssh": "server"}
     ],
     "backgroundHost": "server"
   }
   ```

   `ssh`는 PC에서 그 기기에 접속할 때 쓰는 SSH 별칭입니다(PC 자신은 생략). 각 주소는 PC의 `known_hosts`에
   `ssh-ed25519` 항목이 있어야 합니다. 폰이 이 호스트 키를 함께 받기 때문에 지문을 눈으로 대조할 필요가 없습니다.
   `backgroundHost`에는 항상 켜 두는 기기를 지정합니다.
2. `python3 tools/sct_pair.py --check`를 실행합니다. 앱이 접속하는 방식 그대로 각 기기를 점검하고(SSH, 호스트 키,
   `hc`, `python3`, 배경 기기의 `jq`와 그 `hc`에 등록된 다른 기기, Claude Code는 경고만), 빠진 항목마다 해결 방법을
   알려 줍니다. 아무것도 바꾸지 않습니다. *All set*이 나올 때까지 반복합니다.
3. PC에서 `python3 tools/sct_pair.py`를 실행합니다. 6자리 코드가 2분 동안 표시됩니다.
4. 앱의 설정 → *PC로 짝짓기 (간편)*에서 PC의 Tailscale 주소와 코드를 입력하고 *짝짓기*를 누릅니다. 폰과 PC의 두
   자리 숫자가 같으면 PC에서 `y`를, 다르면 `n`을 누릅니다.

직접 설정하려면 설정 화면에서 기기를 추가하고, 폰의 키 줄(`restrict`로 시작)을 각 기기의 `authorized_keys`에 넣은 뒤,
기기마다 지문을 확인합니다.

<p align="center">
  <img src="images/settings.png" width="280" alt="설정: PC로 짝짓기">
  <img src="images/settings-by-hand.png" width="280" alt="직접 설정: 폰의 키 줄과 기기별 지문">
  <br><sub>PC로 짝짓기 · 직접 설정(복사할 키 줄과 기기별 지문 확인)</sub>
</p>

## 동작 방식

```
폰 ── SSH (Tailscale) ──► 기기: hc, 그리고 앱이 SSH로 보내는 작은 Python 도우미
```

- 앱을 위해 기기에 따로 설치하는 것은 없습니다. 필요할 때 작은 도우미 스크립트를 SSH로 보내 실행합니다.
- SSH 키는 폰에서 만들어지고 밖으로 나가지 않습니다. 짝짓기를 하면 폰의 공개 키가 각 기기의 `authorized_keys`에
  `restrict,from="100.64.0.0/10"` 옵션과 함께 추가됩니다. Tailscale 주소에서만 접속을 받고 포트 포워딩과
  터미널(pty)이 막혀 있어, 폰을 잃어버려도 이 키로 다른 곳에 터널을 뚫을 수 없습니다. 명령 실행과 파일 전송은
  가능하므로, 폰을 잃어버렸다면 각 기기의 `authorized_keys`에서 해당 줄(`sct-<폰 이름>`으로 끝나는 줄)을 지웁니다.
- 앱이 열려 있으면 모든 기기에 접속합니다. 앱을 닫으면 배경 기기와의 연결 하나만 유지합니다. 다른 기기의 세션 소식도
  받으려면 배경 기기의 `hc`에 다른 기기들이 원격 기기로 등록되어 있어야 합니다.
- 앱에 Google Play 서비스가 들어 있지 않고, 사용 통계나 오류 보고를 수집하지 않습니다.
- 네트워크 권한은 SSH 연결과, 짝짓기 때 Tailscale 네트워크 안의 PC와 한 번 연결하는 데만 씁니다. 네트워크 상태
  권한은 Tailscale이 켜져 있는지 확인하는 데만 씁니다.

## 문제 신고

Claude Code는 기록 형식을 가끔 바꿉니다. 앱에서 "형식 바뀜" 표시가 붙은 메시지나 읽지 못한 줄이 보이면, 그 표시를
눌러 나오는 창에서 *모양 복사*를 누릅니다. 글 내용은 빠지고 칸 이름·종류·id·시각·판·도구 이름이 복사됩니다.
내용을 한 번 확인하고 이슈에 붙여 넣으면 됩니다.

보안 문제는 이슈 대신 저장소의 *Security* 탭(*Report a vulnerability*)으로 비공개로 신고합니다.

PR을 받는 방식은 [CONTRIBUTING](../CONTRIBUTING.md)(영어)에 있습니다.

## 소스에서 빌드

JDK 17 이상과 Android SDK Platform 37(`ANDROID_HOME` 또는 `local.properties`)이 있으면 저장소 맨 위 폴더에서 다음으로
빌드합니다.

```sh
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :core:test :ssh:test :watch:test
```

디버그 빌드는 내 디버그 키로 서명되고 앱 ID가 릴리스 APK와 같아서, 서로 위에 덮어 설치되지 않습니다. 폰에 있는
쪽을 먼저 지워야 하고, 그 앱의 설정과 짝짓기도 함께 지워집니다.

릴리스 빌드에는 직접 만든 서명 키가 필요합니다. 키 비밀번호와 저장소 비밀번호가 같은 PKCS#12 파일을 쓰며,
`~/.gradle/gradle.properties`에 `SCT_RELEASE_STORE_FILE`, `SCT_RELEASE_KEY_ALIAS`, `SCT_RELEASE_STORE_PASSWORD`를
적습니다.

소스 주석에 나오는 `D90` 같은 번호는 개발자의 비공개 결정 기록 번호입니다.
