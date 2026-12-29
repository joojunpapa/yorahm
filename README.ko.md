# Yorahm (요람)

[English](README.md)

![Android 14+](https://img.shields.io/badge/Android-14%2B-3DDC84)
![License: Apache-2.0](https://img.shields.io/badge/license-Apache--2.0-blue)

**요람은 내 기기에서 돌아가는 Claude Code, Codex, Antigravity CLI 세션을 폰과 삼성 DeX에서 보고 다루는 앱입니다. 중간 서버 없이 내 기기에 바로 연결합니다.**

<p align="center">
  <img src="docs/images/large-screen.png" alt="큰 화면의 요람: 세션 목록과 탭 묶음·창 나누기로 펼친 대화 다섯 개">
</p>
<p align="center">
  <img src="docs/images/list.png" width="300" alt="세션 목록: 모든 기기의 세션을 상태별로">
  <img src="docs/images/conversation.png" width="300" alt="권한을 기다리는 Claude Code 세션의 대화 화면">
  <br><sub>스크린샷은 영어 화면입니다</sub>
</p>

## 특징

- **중간 서버 없음.** 저희가 운영하는 서버나 중계 서버가 없고, 계정도 없습니다. 알림도 앱의 SSH 연결로 받고 Firebase 같은 푸시
  서비스를 거치지 않습니다. 에이전트가 Anthropic, OpenAI, Google과 통신하는 부분은 평소와 같습니다.
- **채팅 같은 대화 화면.** 도구 실행 단계는 한 줄로 접히고, 권한 요청과 질문에는 버튼으로 답합니다. 사진과 파일도
  주고받습니다.
- **큰 화면 지원.** 태블릿과 DeX에서 탭 묶음을 6개까지 띄우고 탭마다 창을 4칸까지 나눕니다. 모든 조작에 단축키가
  있습니다.
- **쓰던 세션 그대로.** 계속 실행되는 터미널에서 `claude`, `codex`, `agy`를 감싸는 명령 없이 그대로 씁니다. 세션은
  [herdr-core](https://herdr.dev/core/)(`hc`)나, 앱에서 설치하는 요람의 작은 프로그램이 유지합니다. 여러 기기의 세션이 한
  목록에 모이고, 내 응답이 필요한 세션이 위로 올라옵니다.
- **키는 폰에만.** SSH 키는 폰에서 만들어지고 밖으로 나가지 않습니다. 짝짓기를 하면 이
  키는 내 네트워크(Tailscale, 다른 VPN, 집)에서만 쓸 수 있게 등록됩니다. 포트를 직접 연 기기처럼 그렇게 제한할 수
  없을 때는 등록하기 전에 알려 줍니다. 포트 포워딩과 SSH 터미널(PTY) 할당은 막혀 있습니다.

## 현재 제약

- 안드로이드 14 이상만 지원합니다. iOS 앱은 없습니다.
- 적어도 한 기기는 폰에서 연결되어야 합니다. [Tailscale](https://tailscale.com/)이나 다른 VPN으로 연결해도 되고, 같은
  와이파이에서 연결해도 됩니다. 이 기기는 항상 켜 두는 것이 좋습니다. 앱을 닫은 동안 알림이 이 기기를 통해 오고, 폰에서
  바로 연결되지 않는 기기도 이 기기를 거쳐 연결합니다. 다른 기기 세션의 알림까지 받으려면 이 기기와 그 기기에 `hc`가
  있어야 합니다.
- `hc` 없이도 쓸 수 있습니다. `hc`가 없는 기기에는 앱 설정에서 요람의 세션 프로그램을 설치합니다. 다만 세션 하나에 메모리를
  약 6MB씩 쓰므로, 세션을 많이 열어 두는 경우에는 `hc`가 더 가볍습니다. `hc`가 있는 기기에서는 요람이 `hc`를 씁니다.
- 에이전트는 Claude Code, Codex CLI, Antigravity CLI(`agy`)만 지원합니다. 공유 Codex 서버에 이미 있는 Codex 세션은
  대화 화면에서 읽고, 입력은 터미널 화면에서 합니다([Codex](docs/guide.ko.md#codex)). Antigravity CLI의 세션 전용
  모델과 effort는 새 세션을 열 때 지정합니다([Antigravity CLI](docs/guide.ko.md#antigravity-cli)).
- 0.3.0부터 Tailscale 없는 연결과 요람 자체 세션 프로그램을 지원합니다. 지금까지 안드로이드 에뮬레이터, 가상 컴퓨터,
  라즈베리 파이 한 대에서 시험했고, 일상에서 오래 써 보지는 않았습니다.
- 리눅스에서만 시험했습니다: hc 0.1.21–0.1.23, Claude Code 2.1.333–2.1.358, Codex CLI 0.174–0.179, Antigravity CLI
  1.5.32–1.6.4, Python 3.10–3.14, 안드로이드 16·17.
- 초기 버전이고 아직 스토어에 없습니다.
- 검토 중: 셀프호스팅 없이 쓰는 방식.

## 시작하기

**1. 앱 설치.** [Releases](../../releases/latest)에서 APK를 받아 확인합니다. `sha256sum` 결과가 릴리스 설명의
SHA-256과 같아야 하고, `apksigner verify --print-certs yorahm-<버전>.apk`가 다음 서명 인증서를 보여야 합니다.

```
certificate SHA-256 digest: e84fd48388ed46d1c780c25591838ebcf56cc94079565b9c4f2dfdbef87c23e4
```

`./gradlew :app:assembleDebug`로 [직접 빌드](docs/guide.ko.md#소스에서-빌드)해도 됩니다.

**2. 기기 설정.** 먼저 폰에서 기기들에 연결할 수 있게 합니다. 폰과 모든 기기를 같은 Tailscale 네트워크에 넣으면 집
밖에서도 되고, 같은 와이파이만 써도 됩니다([다른 방법과 장단점](docs/guide.ko.md#폰에서-기기에-연결하는-방법)). 쓰려는
기기에서 Claude Code, Codex, Antigravity CLI 중 쓸 에이전트에 로그인해 둡니다. 그다음 각 기기에 SSH 키로 접속할 수 있는
PC에서 다음을 실행합니다.

```sh
git clone https://github.com/joojunpapa/yorahm && cd yorahm
claude "docs/setup-with-agent.md를 따라 내 기기들에 Yorahm을 설정해 줘"
```

Codex도 같은 문장으로 `codex "..."`를 실행하면 됩니다. 에이전트가 기기마다 필요한 것을 확인하고, 설치가 필요하면
먼저 묻고, 마지막에 짝짓기 방법을 알려 줍니다.

**3. 폰 짝짓기.** 앱의 설정 → *PC로 짝짓기 (간편)*을 엽니다. PC에서 `python3 tools/yorahm_pair.py`를 실행해 나온 PC
주소와 6자리 코드를 앱에 넣고 *짝짓기*를 누릅니다. 폰과 PC의 두 자리 숫자가 같으면 PC에서 `y`를, 다르면 `n`을
누릅니다.

세션 프로그램이 없는 기기는 설정의 *5. 세션을 실행할 프로그램*에서 *설치*를 누릅니다. 그러면 앱 목록에 모든 기기의
세션이 나옵니다. 에이전트 없이 직접 하려면 [짝짓기](docs/guide.ko.md#짝짓기)를 봅니다.

## 더 보기

- [안내서](docs/guide.ko.md): 화면, Codex, Antigravity CLI, 단축키, 짝짓기, 동작 방식, 소스에서 빌드
- [문제 신고](docs/guide.ko.md#문제-신고) · [CONTRIBUTING](CONTRIBUTING.md)(영어)
- 보안 문제는 이슈 대신 저장소의 *Security* 탭(*Report a vulnerability*)으로 비공개로 신고합니다.

## 라이선스

Copyright (C) 2026 the Yorahm authors. [Apache License 2.0 (Apache-2.0)](LICENSE)을 따릅니다.
앱에 든 라이브러리와 그 라이선스는 앱의 설정 → *오픈소스 라이선스*에서 확인할 수 있습니다.

Yorahm은 독립 프로젝트이며 Herdr·Anthropic·OpenAI·Google과 관계가 없습니다.
