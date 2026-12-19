# carrot-droiddeck

안드로이드 폰(갤럭시 S24 등)의 **DroidDeck** 앱 안에서 Windows용
[당근망가번역기](https://github.com/ucx0204/CarrotMangaTranslator)를 설치하고 실행하는 스크립트입니다.

> ⚠️ **비공식**입니다. 당근망가번역기는 공식적으로 Windows 10/11과 Apple Silicon macOS만 지원합니다.
> 이 스크립트는 DroidDeck에 들어 있는 **Proton Experimental (ARM64)** 으로 Windows판을 돌리는 방식이라
> PC보다 많이 느리고, 일부 기능은 동작하지 않을 수 있습니다. 문제가 생겨도 원 개발자에게 문의하지 마세요.

## 📌 먼저 읽어 주세요: 폰에서는 실사용이 어렵습니다 (개발 중단)

직접 갤럭시 S24로 끝까지 시험해 본 결론은 **"폰에서 돌릴 수는 있지만, 쓸 만한 속도로는 안 돌아간다"** 입니다.
그래서 이 프로젝트는 여기서 멈춥니다. 같은 걸 시도하려는 분께 시간을 아껴 드리려고 측정 결과를 남깁니다.

**실제로 된 것**
- 터미널 없이 폰 앱으로 당근 설치, DroidDeck 게임으로 실행
- 폰 갤러리에서 원고(사진·ZIP) 보내기 → 당근이 가져와서 번역 시작 → 완성본은 갤러리로
- 튕기면 끝난 쪽은 건너뛰고 이어서 하기, 진행·멈춤·완성 알림, 메모리 기록
- 실제로 폰에서 **4쪽 번역 완성**까지 확인 (말풍선 찾기 → 글자 읽기 → Claude 번역 → 글자 넣기)
  - ⚠ 알려진 문제: 갤러리 `완성` 폴더로는 **번역이 입혀진 그림이 아니라 원본**이 복사됩니다. 번역 결과는 당근 안에만 저장되고, 번역된 그림은 당근 화면의 **내보내기**(폴더 고르는 창이 뜸)로만 나옵니다. 도우미는 이 내보내기를 하지 않습니다. 원문 지우기 단계도 꺼져 있었습니다.

**실제로 잰 숫자 (갤럭시 S24, 메모리 약 11GB로 보임, 번역은 Claude)**
| 항목 | 결과 |
|---|---|
| 말풍선 찾기(블록 검출) 한 쪽 | **약 2분 40초** (PC 그래픽카드면 몇 초) |
| 실제 완성 속도 | **4쪽에 약 30분 → 한 쪽에 약 7~8분** (4쪽 묶음이라 30분 동안 0쪽으로 보이다가 한꺼번에 나옴) |
| 당근 메모리 | 최대 **약 4.8GB** (말풍선 찾는 모델 하나가 약 3.5GB) |
| 폰 남은 메모리 | 가장 낮을 때 약 1.1~1.4GB → DroidDeck이 뒤에 있으면 안드로이드가 꺼 버림 |
| 43쪽 한 화 예상 | 약 **5시간 반** (실측 쪽당 속도로 계산, PC 그래픽카드는 약 15~30분으로 추정) |

**왜 느린가**
1. 당근은 그래픽카드 PC를 기준으로 만들어졌습니다. DroidDeck에서는 그래픽카드를 못 쓰고 CPU만 씁니다.
2. Windows 프로그램(x86)을 폰 CPU(ARM)가 흉내 내며(Box64 + Wine) 실행해서, 같은 계산도 몇 배 느립니다.
3. 말풍선 찾기 모델(KoharuLayout)은 그림을 1920×1920으로 계산합니다. 당근 설정으로는 다른 모델로 바꿀 수 없습니다.

**이렇게 하면 빨라질 수는 있습니다 (시도하지 않음)**
- 당근의 **Codex 전체 페이지 위임**: ChatGPT 구독이 필요합니다. 폰에서 가장 무거운 단계를 건너뛰어 2~4배 빨라질 것으로 예상합니다(추정).
- 무거운 모델만 DroidDeck 리눅스에서 ARM 프로그램으로 직접 실행: 1.5~2배 예상(추정), 당근 내부를 크게 고쳐야 합니다.
- **PC에서 당근을 돌리고 폰은 리모컨처럼** 쓰기: 이 저장소의 "폰에서 보내고 받기" 구조를 PC에 연결하면 됩니다.

**추천**: 폰에서 빨리 읽는 게 목적이면 상용 만화 번역 앱이 훨씬 현실적입니다.
당근번역기는 그래픽카드 있는 PC에서 쓰세요.

**정리하는 법**: 내 파일 → 다운로드 → `CarrotMangaTranslator` 폴더 삭제(몇 GB), 당근만화번역기 앱 삭제,
DroidDeck에 추가한 당근 게임 삭제. DroidDeck을 안 쓰면 앱째로 지우면 리눅스 쪽 파일도 함께 지워집니다.

> 폰 빠른 모드를 켜고 당근을 쓴 적이 있다면, 도우미가 당근 설정 일부(글자 지우기 모델 → LaMa, Hunyuan → q4)와
> `resources/app.asar` 안의 말풍선 찾기 메모리 옵션 두 곳을 바꿨을 수 있습니다. 원래 내용은 같은 폴더의
> `.carrot-asar-patch.json` 에 남아 있습니다. 폴더째 지우면 상관없습니다.

---

## 가장 쉬운 방법: 폰 앱으로 설치 (터미널 필요 없음, 앱 4.2부터)

준비물: 폰에 **DroidDeck** 앱 (첫 설정 끝난 상태), 와이파이

1. 폰 브라우저에서 앱을 받아 설치합니다: `https://raw.githubusercontent.com/wlee41044-ux/carrot-droiddeck/main/apk/CarrotSend.apk`
2. **당근만화번역기** 앱을 열고, 앱이 켜 달라는 스위치 2개를 켭니다. (**모든 파일 접근**, **다른 앱 위에 표시**)
3. 앱의 **같이 하기 (게임 추가)** 를 누르면 안내 카드가 DroidDeck에서 누를 곳을 하나씩 알려 줍니다.
   (게임 추가 → Download → CarrotMangaTranslator → **CarrotMangaTranslator.exe**)
4. 추가한 당근을 켜면 **당근 설치가 자동으로 시작**됩니다. 이어서 뜨는 안내 카드대로 **백그라운드 동작: 안 함** 을 해 두세요. (DroidDeck이 쉬면 설치도 멈춰요)
5. 앱에서 설치 진행 상황(%)을 볼 수 있습니다. 처음 한 번 10~30분. 끝나면 당근이 바로 켜집니다.

> 설치가 멈추면 앱의 **다시 시도** 를 누르면 받던 데서 이어서 합니다.
> "설치 프로그램을 시작하지 못했습니다" 창이 뜨면: DroidDeck 설정 → 저장소 → **Linux에서 휴대폰 저장소** 를 켜 주세요.

아래 "터미널로 설치"는 예전 방법입니다. 위 방법이 안 될 때만 쓰세요.

---

## 터미널로 설치 (예전 방법, 3단계)

### 1. 터미널 열기
DroidDeck에서 **Konsole(터미널)** 을 엽니다. `root@DroidDeck` 같은 글자가 보이면 됩니다.

### 2. 아래 한 줄을 복사해서 붙여넣고 Enter

```
curl -fsSLo ~/carrot.sh https://raw.githubusercontent.com/wlee41044-ux/carrot-droiddeck/main/carrot.sh && bash ~/carrot.sh
```

### 3. 기다리기
화면에 `[1단계]`, `[2단계]` … 가 차례로 나옵니다. 아래 표를 보며 기다리세요.

| 화면에 보이는 글자 | 무슨 뜻 | 걸리는 시간 |
| --- | --- | --- |
| `[1단계] 기본 환경 확인` | 폰 환경 점검 | 몇 초 (python3 설치가 필요하면 1~2분) |
| `[2단계] Proton (ARM64) 찾기` | Steam에 있는 Proton 찾기 | 몇 초 |
| `[3단계] Proton 동작 시험` | 가상 Windows 만들기 | **처음만 2~5분** |
| `[4단계] 최신 설치 파일 주소 찾기` | GitHub에서 최신 버전 확인 | 몇 초 |
| `[5단계] 설치 파일 내려받기` | 설치 파일 다운로드(%가 올라감) | 와이파이에 따라 1~10분 |
| `[6단계] 앱 파일 풀어 놓기` | 설치 파일 안의 앱을 꺼내 설치 (처음엔 7-Zip 자동 설치) | 1~5분 (멈춘 것처럼 보여도 기다리세요) |
| `[7단계] 당근망가번역기 실행` | **앱 창이 뜹니다** | 1~3분 |

✅ **당근망가번역기 창이 뜨면 성공**입니다. 앱을 쓰는 동안 **터미널은 닫지 마세요.**

### 다음부터 실행할 때
터미널에 이것만 입력하세요. (설치는 건너뛰고 바로 실행됩니다)

```
bash ~/carrot.sh
```

### 바탕화면 아이콘으로 실행하기
처음 실행에 성공하면 바탕화면과 앱 메뉴에 **당근망가번역기** 아이콘이 자동으로 생깁니다.
(안 보이면 터미널에 `bash ~/carrot.sh shortcut` 입력)

- 아이콘을 누르면 **터미널 창이 같이 열리고** 앱이 뜹니다. 터미널은 Claude 로그인 주소·오류를 보여 주는 창이니 닫지 마세요.
- 처음 누를 때 "실행할까요?" / "신뢰하지 않는 실행 파일" 같은 질문이 나오면 **실행**(또는 **신뢰**)을 고르세요.

> 처음 한 줄을 다시 붙여넣어도 괜찮습니다. 스크립트가 최신판으로 바뀌고 바로 실행됩니다.

---

## 처음 한 번만 하는 앱 설정

앱 창이 뜨면 `Ctrl + ,` (또는 **설정 열기**)를 누릅니다.

### ① 번역 엔진: Claude Code 로그인
1. 왼쪽 목록에서 **번역** → 엔진에서 **Claude Code** 선택
2. **로그인** 버튼을 누릅니다. 처음에는 Claude 실행 파일을 자동으로 내려받아서 1~3분 걸립니다.
3. **터미널 쪽을 보세요.** 아래처럼 `****` 로 둘러싼 주소가 나타납니다.
   ```
   ************************************************************
    브라우저 열기 요청이 왔습니다. 아래 주소를 폰 브라우저(크롬 등)에
    붙여넣어 로그인하세요.
    https://claude.ai/oauth/authorize?......
   ************************************************************
   ```
   - 브라우저가 저절로 열리면 그대로 로그인하면 됩니다.
   - 안 열리면 주소를 길게 눌러 복사 → 폰의 크롬/삼성 인터넷에 붙여넣기 → Claude 계정으로 로그인 → **승인**
   - 주소를 놓쳤으면 **새 터미널 창**에서 `bash ~/carrot.sh url` 을 입력하면 다시 보여 줍니다.
4. 로그인이 끝나면 앱으로 돌아와 모델·추론 강도를 고릅니다.

> **"브라우저 로그인을 기다리는 중"에서 아무 창도 안 뜨고 터미널에도 주소가 안 나올 때**
> 1. 앱에서 **현재 작업 취소**를 누릅니다. (앱은 켜 둔 채로)
> 2. DroidDeck에서 **터미널을 하나 더** 엽니다.
> 3. `bash ~/carrot.sh login` 을 입력하고 Enter
> 4. `****` 상자 안에 나온 주소를 복사 → 폰 브라우저에 붙여넣기 → 로그인 → **승인**
> 5. 터미널에 `로그인 과정이 끝났습니다`가 나오면, 앱의 **새로고침**을 누릅니다.

### ② OCR (글자 읽기): HayaiOCR
1. 왼쪽 목록 **OCR** → 엔진 **HayaiOCR**
2. 실행 장치는 **CPU** (폰에는 Windows용 GPU 가속이 없습니다)

### ③ 원문 제거: AOT
1. 왼쪽 목록 **이미지 · 원문 제거** → **AOT** 선택 (CPU)
2. Qwen Image / FLUX Klein 은 폰에서는 너무 무거우니 고르지 마세요.

### ④ 모델 받기
1. 왼쪽 목록 **확인 · 업데이트** → **OCR/모델 확인** 실행
2. 모델을 내려받습니다. 수 GB가 될 수 있으니 **와이파이에서** 하세요. 끝날 때까지 기다립니다.

이제 앱 README의 [시작하기](https://github.com/ucx0204/CarrotMangaTranslator#시작하기)대로
**새 원본 추가 → 번역 설정(T) → 한 페이지만 먼저 시험** 순서로 쓰면 됩니다.
폰에서는 한 페이지 처리에 몇 분씩 걸릴 수 있습니다.

> 💡 원고 이미지 넣기: 다른 앱이 받은 `/sdcard/Download` 파일은 DroidDeck에서 읽기가 막혀 있을 수 있습니다.
> 앱의 원본 추가 창에서 안 보이면, DroidDeck 안의 브라우저로 직접 내려받거나 DroidDeck 쪽 폴더로 옮겨 주세요.

---

## 폰 앱: 당근만화번역기

폰에 설치하는 앱 하나로 **당근 켜기 → 원고 넣기 → 설정**을 합니다. 화면은 당근망가번역기와 같은 색·같은 메뉴를 폰 크기로 옮긴 것입니다.

### 앱 설치 (한 번만)
1. 폰의 크롬(또는 삼성 인터넷)에서 이 주소를 엽니다:
   `https://github.com/wlee41044-ux/carrot-droiddeck/raw/main/apk/CarrotSend.apk`
2. 다운로드 알림을 눌러 설치합니다.
   - "출처를 알 수 없는 앱" 경고 → **설정 → 이 출처 허용** 켜고 다시 **설치**
   - Play 프로텍트 경고 → **세부정보 → 무시하고 설치** (Play 스토어 앱이 아니라서 나오는 경고)
3. 앱 목록에 **당근만화번역기**(주황 당근 아이콘)가 생깁니다. (예전 '당근 for DroidDeck'·'당근 보내기'는 이 앱으로 업데이트됩니다)

### 앱 업데이트
설치한 뒤로는 링크를 다시 받을 필요가 없습니다. 앱을 켤 때 새 버전이 있으면 **"새 버전이 있어요 → 업데이트"** 가 뜨고, 누르면 지금 앱 위에 덮어 설치됩니다(설정·원고 유지).
처음 한 번은 "이 출처 허용"을 켜 달라는 화면이 나옵니다. 직접 확인: **설정 → 앱 업데이트 → 지금 업데이트 확인**.

### DroidDeck 계속 켜 두기
**DroidDeck이 쉬는 중이어도 되는 것 (앱 3.8~)**: 앱이 폰 저장소 `Download/CarrotMangaTranslator` 에 우편함 파일(`carrot-app-settings.json`, `carrot-app-login.txt`)을 만들어 두고, DroidDeck 안의 도우미가 깨어나면 바로 가져갑니다.
설정 저장·"다시 켜서 적용"·Claude/Codex 로그인 창 열기가 연결이 끊겨 있어도 동작합니다.

**연결이 자꾸 끊기면(앱에 "연결 안 됨"·"저장 실패: timeout")**: DroidDeck은 다른 앱으로 넘어가면 세션을 일시 중지해서 도우미도 멈춥니다.
DroidDeck 첫 화면의 **Steam 탭**('Steam 실행' 아래 **옵션 ^**)과 **데스크톱 탭**('데스크톱 열기' 아래 **옵션 ^**)에서 각각 **세션 → 백그라운드 동작 → 안 함**으로 바꾸세요. 게임 방식으로 켠 당근은 Steam 쪽 설정을 씁니다.

안드로이드는 다른 앱을 대신 켜 둘 수 없게 막아 두었기 때문에, DroidDeck이 꺼지지 않게 설정합니다.
**설정 → DroidDeck 계속 켜 두기 → DroidDeck 배터리 설정 열기** → 배터리 **제한 없음**. DroidDeck은 데스크톱을 연 채로 **홈 버튼**으로 나가 두세요.
같은 화면의 **데스크톱 바로 열기(실험)** 로 DroidDeck의 '데스크톱 열기' 단계를 건너뛰는 화면을 찾을 수 있으면, 앞으로 그 화면으로 바로 갑니다.

### 데스크톱 열기 없이 바로 실행 (DroidDeck 게임으로 등록, 추천)
DroidDeck은 **'게임 추가'로 넣은 exe를 데스크톱·Steam 없이 바로 실행**하고, 그 게임을 여는 링크(`droiddeck://game/숫자`)를 줍니다.
당근을 이 방식으로 한 번 등록해 두면, 앱에서 **▶ 당근 열기**만 눌러도 DroidDeck이 당근을 곧장 켭니다.

한 번만 하는 설정 (앱의 **설정 → DroidDeck 게임으로 바로 실행** 화면에 같은 순서로 버튼이 있습니다):

1. **준비** — 자동입니다. DroidDeck 데스크톱이 한 번 켜지면 도우미가 당근을 폰 저장소 `Download/CarrotMangaTranslator` 로 알아서 복사합니다 (작업 데이터는 원래 자리 그대로 씀).
   폴더가 안 생기면 앱의 **준비하기** 버튼, 또는 터미널에 `bash ~/carrot.sh deck`.
2. DroidDeck → **게임 추가** → 내부 저장소 → `Download` → `CarrotMangaTranslator` → **CarrotMangaTranslator.exe**
3. (안 해도 됨) 실행 옵션: 폰 저장소의 `CarrotMangaTranslator.exe` 는 작은 **실행기**라서, 필요한 옵션을 알아서 넣고 진짜 당근(`CarrotMangaTranslator-app.exe`)을 켭니다.
   DroidDeck은 세션을 하나만 돌려서 데스크톱 ↔ 게임 방식을 오가면 당근이 강제로 꺼지며 데이터 락이 남는데, 실행기와 carrot.sh 가 당근이 꺼져 있을 때 이 락을 정리해 **"데이터 락 오류 (owner-data-root-mismatch)"** 가 뜨지 않게 합니다.
4. **폴더 허용 (한 번, 스위치 하나)** — 앱이 처음 당근을 열 때 "한 번만 허용해 주세요" 창이 뜹니다. **허용하러 가기** → **모든 파일 접근 허용** 스위치 켜기 → 뒤로 가기.
   그러면 당근을 열 때마다 앱이 폴더 안의 실행기를 최신으로 맞추고, **"CarrotMangaTranslator-app.exe 가 없습니다"** 같은 오류도 알아서 고칩니다. 터미널이 필요 없어요.
   (나중에 하려면: 설정 → DroidDeck 게임으로 바로 실행 → **폴더 허용하기**)
5. **다른 앱 위에 표시 (한 번, 스위치 하나)** — 이어서 뜨는 화면에서 켜고 뒤로 가기. 그러면 당근이 켜진 게 확인되는 순간 **이 앱으로 자동으로 돌아오고**, Claude·Codex 로그인 창도 폰 브라우저로 알아서 열립니다.
6. (선택) 앱이 DroidDeck 첫 화면만 열면: 게임 메뉴의 **실행 링크 복사** → 이 앱으로 돌아와 **링크 붙여넣기**

그 뒤로는 앱을 켜면 DroidDeck이 당근을 바로 엽니다. 홈 버튼으로 나와 앱으로 돌아오면 됩니다. 앱에서 보낸 사진은 `Download/CarrotMangaTranslator/Inbox` 에 저장되고, 당근에서는 `Z:\root\Storage\Download\CarrotMangaTranslator\Inbox` 로 보입니다.

- 게임 방식으로 켜도 실행기가 **앱 도우미를 같이 켜서** 앱이 "연결됨"으로 뜹니다 (설정 바꾸기·원고 보내기·다시 켜기 가능).
- **Claude·Codex 로그인**: 당근에서 로그인을 누르면 DroidDeck이 폰 브라우저로 로그인 창을 엽니다. 안 열리면 앱 홈의 **🔑 로그인 창 열기**.
- DroidDeck 설정의 **Linux에서 휴대폰 저장소** 는 켜 두세요.
- 이 방식은 DroidDeck의 Proton(별도 Wine 환경)을 쓰므로 **Claude 로그인은 처음 한 번 다시** 해야 할 수 있습니다.
- 실기기에서 아직 확인되지 않은 방법입니다. 안 되면 **게임 방식 끄기** 를 누르면 원래 방식(데스크톱 + 도우미)으로 돌아갑니다.

### 앱을 켜면: 당근부터 실행 → 실행 확인 → 화면 표시
앱을 열면 먼저 **시작 화면**이 나오고 아래 3개를 차례로 확인합니다.

| 표시 | 하는 일 |
| --- | --- |
| ✔ DroidDeck 앱 | DroidDeck이 설치돼 있는지 |
| ✔ 당근 도우미 연결 | DroidDeck 안의 도우미가 응답하는지. 응답이 없으면 **DroidDeck을 자동으로 열어 줍니다** → 바탕화면이 뜨면 이 앱으로 돌아오세요 |
| ✔ 당근망가번역기 실행 | 도우미에게 당근을 켜 달라고 하고, **당근 창이 실제로 뜰 때까지** 기다립니다 (준비 중 → 창 여는 중 → 켜짐) |

3개가 모두 ✔ 가 되면 본 화면(홈)이 열립니다. 기다리기 싫으면 아래의 **기다리지 않고 들어가기**.

- **처음 한 번**(아직 설치 전)은 시작 화면의 **처음 설치: 명령 복사 + DroidDeck 열기** → DroidDeck 터미널(Konsole)에 붙여넣고 Enter.
  안드로이드는 다른 앱(DroidDeck) 안에서 명령을 대신 실행하지 못하게 막기 때문에, 이 붙여넣기 한 번은 직접 해야 합니다.
  그 뒤로는 DroidDeck이 켜질 때 **도우미**가 자동으로 켜져서, 앱만 열면 당근이 켜집니다.
- 예전 버전 carrot.sh 를 쓰고 있었다면 **업데이트가 필요해요** 화면이 나옵니다. 버튼을 눌러 같은 방법으로 한 번 붙여넣으면 됩니다.

### 홈 (당근 첫 화면과 같은 구성)
- **망가 번역을 시작해요** 아래에 **＋ 새 원본 추가 / 여러 화 추가 / 작업 가져오기 / 설정 열기**
- **새 원본 추가** → 화 이름 확인 → **갤러리** 또는 **내 파일**이 열림 → 사진을 고르면 **바로 당근으로 들어갑니다**
  (DroidDeck의 `C:\CarrotInbox\<화 이름>\001.jpg, 002.jpg …`). 원고 탭에서 한 장씩 ✓ 가 붙는 것을 볼 수 있습니다.
- 당근 화면에서 **새 원본 추가**를 누르면 파일 창이 처음부터 `C:\CarrotInbox` 에서 열립니다 → 방금 보낸 화 이름 폴더를 고르면 끝.
- 상단의 **● 당근 켜짐/꺼짐** 을 누르면: 켜져 있으면 당근 화면(DroidDeck)으로, 꺼져 있으면 다시 켜기.

### 원고 탭
- 갤러리 앱에서 여러 장 고른 뒤 **공유 → DroidDeck 당근으로 보내기**도 됩니다.
- 미리보기 왼쪽 위 숫자가 페이지 순서입니다. 기본은 **파일 이름순**(page2 < page10), 버튼으로 **고른 순서**로 바꿀 수 있고, 길게 누르면 뺍니다.
- 이 앱은 사진을 **폰 밖으로 보내지 않습니다.** 같은 폰 안의 127.0.0.1(DroidDeck)로만 보냅니다.

### 설정 탭 (당근 설정 화면과 같은 메뉴)
| 메뉴 | 앱에서 바꿀 수 있는 것 |
| --- | --- |
| 일반 | 앱 언어, 시작할 때 업데이트 확인 |
| 번역 | 번역 엔진(Gemma 로컬 / Codex / Claude Code / API), 원문 언어(자동 …), 번역 언어 |
| OCR | 텍스트 영역 검출 방식(HayaiOCR / HunyuanOCR 1.5 / PaddleOCR(레거시)), OCR 장치(CPU/GPU) |
| 이미지 · 원문 제거 | 인페인팅 모델(AOT 최소 / LaMa 절약 / Qwen Image 2.1 / Flux 풀로드) |
| 하드웨어 | 감지된 GPU 정보, 그래픽 GPU |
| DroidDeck 화면 | 당근 창 배율(기본 **보통 1배**), 창 모양(꽉 차게/전체 화면/보통 창), DroidDeck 켤 때 자동 실행 |
| 기본 서식 · 단축키 · 인터넷 조사 | 안내만 (미리보기가 필요하거나 키를 암호화해 저장하는 항목이라 당근 화면에서 바꿉니다) |

- 고르면 **바로 당근 설정 파일에 저장**됩니다. 당근이 켜져 있으면 당근이 덮어쓰지 않도록 **적용 대기**로 두고,
  **지금 당근 다시 켜서 적용** 버튼(또는 다음 실행 때) 적용됩니다. 작업 중이면 당근에서 먼저 저장하세요.
- **로그인(Claude Code·Codex)과 API 키·Tavily 키 입력은 당근 화면에서** 해야 합니다. (키는 Windows 암호화로 저장돼서 앱이 대신 넣을 수 없습니다)
- 폰 추천값: 번역 **Claude Code**, OCR **HayaiOCR + CPU**, 원문 제거 **AOT 최소**.
- 터미널에서도: `bash ~/carrot.sh mobile 1 maximized`, `bash ~/carrot.sh mobile off`, `bash ~/carrot.sh autostart off`

## 추가 명령어

| 명령 | 하는 일 |
| --- | --- |
| `bash ~/carrot.sh` | 설치(필요할 때만) + 실행 |
| `bash ~/carrot.sh doctor` | 설치/실행 없이 환경만 점검 |
| `bash ~/carrot.sh reinstall` | 최신 버전으로 다시 설치 (작업 데이터는 유지) |
| `bash ~/carrot.sh debug` | 아주 자세한 로그를 남기며 실행 (문제 신고용) |
| `bash ~/carrot.sh login` | 앱에서 로그인 창이 안 뜰 때: 터미널에서 Claude 로그인 주소 받기 |
| `bash ~/carrot.sh shortcut` | 바탕화면·앱 메뉴에 '당근망가번역기' 아이콘 만들기 |
| `bash ~/carrot.sh helper` | 폰 앱 도우미만 켜기 (보통은 DroidDeck이 켜질 때 자동) |
| `bash ~/carrot.sh deck` | DroidDeck '게임 추가'용으로 당근을 폰 저장소 Download/CarrotMangaTranslator 에 복사 |
| `bash ~/carrot.sh inbox` | 폰 앱 도우미를 이 터미널에서 켜기 (로그 보기용, Ctrl+C로 끔) |
| `bash ~/carrot.sh stop` | 남아 있거나 멈춘 당근·Wine 프로그램 모두 끄기 (실행이 안 넘어갈 때) |
| `bash ~/carrot.sh mobile 1 maximized` | 화면 배율(1~3)·창 모양(maximized/fullscreen/normal). `mobile off` 로 끄기 |
| `bash ~/carrot.sh autostart on\|off` | DroidDeck을 켜면 당근 자동 실행 켜기/끄기 (꺼도 폰 앱으로 켤 수 있음) |
| `bash ~/carrot.sh url` | Claude 로그인 주소 다시 보기 |
| `bash ~/carrot.sh log` | 마지막 실행 로그 끝부분 보기 |
| `bash ~/carrot.sh download` | 설치 파일만 받기 (아래 방법 B용) |

---

### 폰에서 번역까지 (앱 4.0)
1. 앱의 **원고** 탭에서 갤러리로 사진을 고르고 **당근으로 보내기** (아래 **보내면 바로 번역** 체크가 켜져 있으면)
2. 당근이 그 사진을 **"폰에서 보낸 원고"** 작품의 새 화로 가져와 **바로 번역**합니다. 진행 상황은 앱 홈에 보입니다.
   - 번역 단계는 당근 설정의 기본 번역 흐름을 그대로 씁니다 (엔진·원문 제거 방식 등).
   - 당근이 꺼져 있거나 DroidDeck이 쉬는 중이면 폰에 적어 두었다가, 당근이 켜지면 시작합니다.
3. 완성되면 **갤러리의 "화 이름 (폰에서 보낸 원고)" 앨범**에 들어옵니다. (폰 `Download/CarrotMangaTranslator/완성`)
   - 당근의 **결과물 자동 저장**을 켜 둔 다른 화도 완성본이 같이 갤러리로 옵니다.

어떻게 동작하나: 실행기가 당근을 켤 때 무작위 번호의 조종 통로(크롬 개발자 도구 포트, 127.0.0.1)를 열고, 그 번호는 리눅스 안(`~/carrot/cdp-port.txt`)에만 적습니다. 도우미가 이 통로로 당근 화면 안의 기능(가져오기·번역 흐름)을 부릅니다.
⚠ 이 통로는 폰 안의 다른 앱도 번호를 알아내면 쓸 수 있습니다. 믿을 수 없는 앱을 함께 쓰는 폰이라면 주의하세요.

## 안 될 때

화면에 이런 상자가 나오면 **어느 단계에서 멈췄는지**와 **해결 방법**이 적혀 있습니다.

```
##########################################
 ✘ [3단계]에서 멈췄습니다
   이유: ...
   해결: ...
   로그 파일: /root/carrot/logs/carrot-20261219-120000.log
##########################################
```

- 로그는 모두 `~/carrot/logs/` 에 남습니다. `bash ~/carrot.sh log` 로 끝부분을 볼 수 있습니다.
- 질문할 때는 **몇 단계에서 멈췄는지 + 로그 끝부분**을 같이 보내 주세요.

> ⚠️ 당근을 쓰는 중에 그 터미널에서 **Ctrl+Z 를 누르지 마세요.** 끄지 않고 '일시정지'만 되어, 다음 실행이 3단계에서 계속 멈춥니다.
> 다른 명령을 입력하고 싶으면 **새 터미널 창**을 여세요. 이미 그렇게 됐다면 `bash ~/carrot.sh stop` 후 다시 실행하세요.
> (새 버전 스크립트는 일시정지된 이전 실행을 발견하면 자동으로 정리합니다.)

| 멈춘 단계 | 흔한 원인 | 해볼 것 |
| --- | --- | --- |
| 1단계 | python3 없음 | `apt-get update && apt-get install -y python3` |
| 2단계 | Proton 미설치 | Steam → 라이브러리 → 도구 → **Proton Experimental (ARM64)** 설치 |
| 3단계에서 계속 멈춤 | 이전 실행이 일시정지된 채 남음 | `bash ~/carrot.sh stop` → `bash ~/carrot.sh` |
| 3단계 | 가상 Windows를 못 만듦 | `bash ~/carrot.sh debug` 후 그래도 안 되면 아래 **방법 B** |
| 4~5단계 | 인터넷 / GitHub 요청 한도 | 잠시 후 다시 실행 (다운로드는 이어받기됨) |
| 6단계 | 7-Zip 설치 실패 / 압축 해제 실패 | `apt-get install -y p7zip-full` 후 다시 실행, 그래도 안 되면 **방법 B** |
| 7단계 | 앱이 바로 꺼짐 | `bash ~/carrot.sh debug` → `~/carrot/logs/steam-0.log` 확인 |
| 창은 떴는데 화면이 하얗거나 깨짐 | 그래픽 문제 | 앱을 닫고 다시 실행. 그래도 같으면 로그 공유 |

### 방법 B: Steam의 "비 Steam 게임"으로 실행 (3단계·6단계가 계속 실패할 때)

Steam이 직접 Proton을 띄우게 하는 방법입니다.

1. 터미널에서 설치 파일만 받습니다: `bash ~/carrot.sh download`
   → `~/carrot/CarrotSetup.exe` 가 생깁니다. (`~` 는 `/root` 입니다)
2. DroidDeck에서 **Steam** 실행 → 왼쪽 아래 **게임 추가 → 비 Steam 게임 추가 → 찾아보기**
   → `/root/carrot/CarrotSetup.exe` 선택 → **선택한 프로그램 추가**
3. 라이브러리에서 추가된 항목 → **속성 → 호환성** → "특정 Steam Play 호환성 도구 강제 사용" 체크
   → **Proton Experimental (ARM64)** 선택
4. **플레이**를 누르면 설치 화면이 뜹니다.
   - 설치 폴더를 `C:\CarrotMangaTranslator` 로 바꾸면 이후가 편합니다.
   - 데이터 폴더 선택 화면은 기본값 그대로 **다음**.
   - 마지막 "실행" 체크는 해제하고 **마침**.
5. 다시 **속성 → 바로가기**에서
   - **대상**: `"C:\CarrotMangaTranslator\CarrotMangaTranslator.exe"`
     (설치 폴더를 안 바꿨다면 `"C:\users\steamuser\AppData\Local\Programs\carrot-manga-translator\CarrotMangaTranslator.exe"`)
   - **실행 옵션**: `--no-sandbox --disable-gpu --disable-gpu-compositing --carrot-renderer-recovery`
   - 이름도 `당근망가번역기` 로 바꿔 두세요.

   > 대상 칸에 `C:\…` 경로가 안 먹으면, 실제 리눅스 경로를 넣으세요:
   > `~/.steam/steam/steamapps/compatdata/<숫자>/pfx/drive_c/CarrotMangaTranslator/CarrotMangaTranslator.exe`
   > (`<숫자>` 폴더는 `ls -t ~/.steam/steam/steamapps/compatdata | head -3` 으로 가장 최근 것을 찾으세요)
6. **플레이**를 누르면 앱이 뜹니다. 방법 B에서는 Claude 로그인 주소가 터미널에 표시되지 않으므로
   브라우저가 안 열리면 로그인 대신 앱의 **API** 엔진(Claude Console API 키)을 쓰는 것을 고려하세요.

### 전부 지우고 처음부터

```
rm -rf ~/carrot ~/carrot.sh
```

(번역 작업 데이터도 `~/carrot/compat/pfx/drive_c/CarrotMangaTranslator/data` 안에 있으니 필요하면 먼저 옮겨 두세요.)

---

## 스크립트가 하는 일 (기술 메모)

1. **환경 점검**: `aarch64`, `curl`, `python3`(Proton 실행기는 파이썬 스크립트라서 필요, 없으면 apt로 설치), 남은 공간, 화면(`DISPLAY`/`WAYLAND_DISPLAY`)
2. **Proton 찾기**: `~/.steam/steam/steamapps/common/Proton Experimental (ARM64)/proton` 우선.
   Proton 안의 FEX(x86 → ARM 번역기) DLL(`libwow64fex.dll`, `libarm64ecfex.dll`)이 있으면 `HODLL`/`HODLL64`로 명시.
   설치 파일(NSIS)은 32비트 x86, 앱(Electron)은 64비트 x64라서 둘 다 FEX를 거칩니다.
3. **Steam 밖에서 Proton 실행**: `STEAM_COMPAT_CLIENT_INSTALL_PATH`(Steam 폴더), `STEAM_COMPAT_DATA_PATH=~/carrot/compat`
   를 설정하고 `python3 proton run …` 으로 실행합니다. DroidDeck은 실행을 `droiddeck-spawn`으로 감싸서
   Windows 프로그램의 화면 출력이 터미널로 안 넘어올 수 있으므로, `cmd.exe`가 **시험 파일을 만들게 해서** 동작을 확인합니다.
   이때 나오는 `Failed to connect to Steam`, `droiddeck-spawn: … Bad file descriptor` 는 무시해도 됩니다.
   (Steam Runtime/pressure-vessel 경유 실행은 proot에서 `/proc/self/root` 권한 문제로 동작하지 않아 쓰지 않습니다.)
4. **설치 파일 고르기**: 당근망가번역기의 electron-builder 설정(`artifactName`)에 따라 Windows 설치 파일 이름은
   `CarrotMangaTranslator-Setup-v<버전>.exe` 입니다. Releases API의 `browser_download_url` 중
   정확히 이 패턴으로 **끝나는** 것만 고릅니다(`.exe.blockmap`, `latest.yml`, macOS DMG/ZIP, 폰트 모델 릴리스 제외).
   API가 막히면 `/releases/latest` 리다이렉트로 태그를 알아내 주소를 만듭니다.
   받은 뒤 `MZ` 헤더와, 가능하면 릴리스의 `latest.yml` sha512로 검증합니다.
5. **설치 = 압축 풀기**: Windows 설치 프로그램(NSIS)을 Proton으로 `/S` 조용히 돌리면, 설치 스크립트(`build/installer.nsh`)의
   데이터 폴더·권한 검사에서 **종료 코드 2(스크립트가 취소)** 로 끝나는 경우가 실제로 있었습니다(로그가 남지 않아 원인 특정 불가).
   그래서 electron-builder 설치 파일 안의 `$PLUGINSDIR/app-64.zip` 을 **7-Zip으로 꺼내** `C:\CarrotMangaTranslator` 에 직접 풉니다.
   - 데이터 폴더는 설치기와 같은 방식으로 `data-root.txt`(UTF-8, `C:\CarrotMangaTranslator\data`)와 `data\.manga-gemma-translator-data` 를 만들어 지정합니다.
     앱은 이 파일이 없어도 실행 파일 옆 `data` 를 쓰도록 되어 있습니다(`src/main/dataRoot.ts`).
   - 다시 설치할 때 프로그램 파일만 바꾸고 `data` 는 지우지 않습니다.
   - 7-Zip을 못 구하면 대안으로 `CarrotSetup.exe /S /D=C:\CarrotMangaTranslator` 를 시도합니다.
   - 레지스트리 등록·바로가기·제거 프로그램은 만들지 않습니다(이 환경에선 필요 없음).
6. **실행 옵션**: `--no-sandbox`(Wine엔 크롬 샌드박스 없음), `--disable-gpu --disable-gpu-compositing --disable-gpu-sandbox`
   (소프트웨어 그리기), `--carrot-renderer-recovery`(앱 자체의 하드웨어 가속 끄기 스위치, `src/main/bootstrapGraphicsGpu.ts`).
   20초 안에 꺼지면 실패로 판단해 알려 줍니다.
7. **Claude 로그인**: 앱은 `claude.exe auth login` 을 출력 없이 실행하고, Claude CLI는 브라우저를 열어 로그인합니다.
   Wine은 브라우저를 열 때 리눅스의 `xdg-open` 을 부르므로, 스크립트가 `~/carrot/bin/xdg-open` 대리 프로그램을 PATH 앞에 둬서
   주소를 터미널과 `~/carrot/login-url.txt` 에 보여 주고, 가능하면 진짜 브라우저도 엽니다.
   로그인 완료 신호는 `localhost` 로 돌아오는데, DroidDeck의 proot 리눅스는 안드로이드와 네트워크를 공유하므로
   폰 브라우저에서 로그인해도 돌아올 수 있습니다.
   앱은 `claude.exe auth login` 의 출력을 버리므로(stdio ignore) 주소를 못 볼 수 있어서, `login` 모드는 같은 가상 Windows에서
   이 명령을 직접 실행해 출력을 파일로 받아 주소를 보여 줍니다. 로그인 정보는 같은 사용자 폴더(`.claude`)에 저장되어 앱이 그대로 씁니다.
8. **로그**: 모든 출력은 `~/carrot/logs/carrot-<시간>.log` 에도 저장되고 `latest.log` 가 마지막 로그를 가리킵니다.
   `debug` 모드는 `PROTON_LOG=1` 로 `~/carrot/logs/steam-0.log` 를 추가로 남깁니다.

### 알려진 한계 (실기기 미검증)

- 이 스크립트는 실제 갤럭시 S24 + DroidDeck에서 아직 끝까지 검증되지 않았습니다. 단계별 메시지로 어디서 막히는지 확인하세요.
- x64 Electron + x64 Python OCR을 FEX로 번역해 돌리므로 **느립니다**. 첫 실행·모델 준비에 시간이 오래 걸립니다.
- 앱이 첫 연결 때 받는 Claude 실행 파일(Windows x64)이 FEX 위에서 동작하지 않으면 Claude 로그인이 실패할 수 있습니다.
  그때는 번역 엔진을 **API**(Anthropic Console API 키)로 쓰는 방법이 있습니다.
- 메모리를 많이 씁니다. 다른 앱을 닫고 사용하세요.

### '당근만화번역기' 앱 구조
- `android/`: 의존성 없는 Java 앱(AndroidX·Gradle 없음). `android/build-apk.sh` 로 Android SDK 기본 도구(aapt2·javac·d8·apksigner)만으로 빌드합니다.
- 사진 선택: Android 13+ 사진 선택기(권한 불필요), 그 이하는 `GET_CONTENT`, 파일은 `OPEN_DOCUMENT`(이미지·zip·cbz·pdf). 공유 메뉴(`SEND`/`SEND_MULTIPLE`) 지원.
- 전송: `http://127.0.0.1:38517/upload` 로 한 장씩. 평문 HTTP는 네트워크 보안 설정으로 127.0.0.1/localhost 에만 허용.
- 화면 설정: 같은 수신기의 `GET/POST /config` 로 `~/carrot/config`(SCALE·WINDOW·AUTOSTART)를 읽고 씁니다.
  carrot.sh 는 실행 시 `--force-device-scale-factor` 를 붙이고, `wmctrl` 로 당근 창을 최대화/전체 화면으로 맞춥니다.
  자동 실행은 `~/.config/autostart/` 항목(`carrot.sh autorun`)입니다. 항상 도우미를 켜고, AUTOSTART=on 일 때만 당근도 켭니다.
- 시작 화면: 도우미 `GET /ping` 의 `carrot` 값(`off`/`preparing`/`starting`/`running`)으로 판단합니다.
  도우미는 `/proc` 에서 `CarrotMangaTranslator.exe`·`carrot.sh` 프로세스를 찾고, `wmctrl -lx` 로 당근 창이 떴는지 봅니다(없으면 40초 생존으로 판단).
  꺼져 있으면 `POST /launch` → 도우미가 `konsole -e bash ~/carrot.sh` 로 실행(설치 전이면 설치부터).
- 당근 설정: `GET/POST /settings`. 당근은 설정을 `settings.json`(공개) + `settings.secrets.json`(암호화) 짝으로
  `.settings-pairs/<generation>/` 에 두고 `settings.commit.json` 에 SHA-256을 적어 검증합니다.
  도우미는 공개 설정의 허용된 항목만 바꾸고(비밀 보관함·`secretGeneration` 은 그대로) 해시를 다시 계산해 포인터와 사본을 고칩니다. 처음 바꿀 때 원본을 `settings.json.droiddeck-backup` 으로 남깁니다.
  당근 실행 중에는 `~/carrot/pending-settings.json` 에 모아 두었다가, `POST /restart`(당근 끄기 → 적용 → 켜기) 또는 다음 실행 직전에 적용합니다.
- 파일 창 시작 폴더: 실행 직전에 당근 데이터 폴더의 `recent-dialog-paths.json` 에서 가져오기 항목들을 `C:\\CarrotInbox` 로 맞춥니다.
- 도우미: `inbox/inbox_server.py`(파이썬 표준 라이브러리만). `carrot.sh` 가 내려받아 127.0.0.1 에만 열고, 당근을 닫아도 계속 켜 둡니다(그래야 앱에서 다시 켤 수 있음).
  화 이름의 위험 문자·경로 탈출(`../`)을 막고, 허용 확장자만 받으며 한 장당 80MB까지 받습니다.
- 서명 키(`android/carrot-send.keystore`, 비밀번호 `carrotsend`)는 **공개된 키**입니다. 개인 사이드로딩용이며, 같은 키라 업데이트 시 덮어쓰기 설치가 됩니다.

## 라이선스
스크립트: MIT. 당근망가번역기 자체는 GPL-3.0이며 이 저장소에 포함되어 있지 않습니다(실행 시 공식 Releases에서 내려받음).
