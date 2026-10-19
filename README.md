# pixel-place

HTML/CSS/JavaScript와 Canvas로 구성한 데스크톱 픽셀 보드입니다.
현재 프런트는 서버의 보드·256색 팔레트·현재 보이는 원본 타일을 조회하고,
이동·확대/축소·좌표 및 배치 색상 선택을 지원합니다.
로그인·실제 픽셀 배치·쿨다운·WebSocket은 아직 연결하지 않았습니다.
선택만으로 서버 데이터나 화면의 원본 타일을 바꾸지 않으며 로그인·배치 버튼은 비활성 상태입니다.

## 조작 방법

첫 조회가 성공하면 보드 중앙을 **8배**로 표시합니다. 1배는 보드 픽셀 한 칸이 1 CSS px인 크기입니다.

| 조작 | 동작 |
| --- | --- |
| 왼쪽 버튼 드래그 | 그림이 마우스를 따라 이동. 시작점에서 4 CSS px 이상 이동하면 드래그이며 종료 시 선택하지 않음 |
| 화면 방향 버튼 | 해당 방향의 보드 영역으로 화면 기준 64 CSS px 이동 |
| 키보드 방향키 | 보드를 클릭하거나 Tab으로 포커스한 상태에서 방향 버튼과 같은 이동 |
| 보드 클릭 | 실제 보드의 정수 좌표 선택. 보드 밖 여백은 무시 |
| 팔레트 클릭 | 서버 순서의 배치 색상 선택. 좌표·색상은 오른쪽 패널에 표시 |
| 마우스 휠 | 마우스 아래 위치를 기준으로 확대/축소 |
| ＋·－ 버튼 | 표시 영역 중앙을 기준으로 확대/축소 |
| 다시 불러오기 | 메타데이터 실패 시 초기 조회 재시도, 준비된 상태에서는 현재 보이는 타일 재조회 |

배율은 **0.5 → 1 → 2 → 4 → 8 → 16 → 32배**입니다.
0.5배는 1배보다 가로·세로 각각 두 배 범위를 보여줍니다.
선택한 실제 좌표는 이동·확대/축소·창 크기 변경 뒤에도 유지됩니다.
화면 밖으로 나간 선택 테두리는 해당 위치가 다시 보이면 표시됩니다.
보드 경계에서 이동을 제한하며 표시 영역보다 작은 축은 가운데 배치합니다.

조회 상태와 다시 불러오기는 상단 로고·연결 영역 사이에 있습니다.
아직 받지 못한 영역과 실패한 영역은 정상 흰색 픽셀과 구분합니다.
재조회 중 이전 화면을 유지할 때도 갱신 중·실패 상태를 표시합니다.
조회 성공은 해당 snapshot을 받은 상태이며 **실시간 연결은 미연결**입니다.

## 재사용할 데모 환경

2026-10-19에 별도로 준비하고 실제 공개 GET을 확인한 구성입니다.
정확한 비밀 없는 값은 `scripts/demo-environment.json`, MySQL 경로는 `scripts/demo-mysql.ini`에 있습니다.
기존 운영 3306·시험 3307·CAP 데이터 및 Redis DB0/1은 보존합니다.

| 항목 | 확정 구성 |
| --- | --- |
| 브라우저 Origin | `http://localhost:3000/` |
| API | `http://localhost:8080`, listener `127.0.0.1:8080`, production 기본 profile·group write 정책 |
| 데모 DB | `127.0.0.1:3308/pixel_place_demo`, 데이터 `F:/MySQL/demo/data` |
| DB UUID | `07782aa5-cb43-11f1-9e5a-000000000002` |
| 데모 WAL | `F:/pixel-place-wal/demo/phase19-2-20261019/pixel-place.wal` |
| 데모 Redis | 기존 `127.0.0.1:6379` 서비스의 DB15를 데모 용도로 예약 |
| 생성물 | F의 기존 work/session/evidence 영역. 소스·문서·최신 Graphify는 C 유지 |

DB와 WAL은 위 쌍을 함께 재사용합니다. 재실행 때 초기화·DDL 재적용·새 WAL 경로 생성을 하지 않습니다.
이번 공개 GET은 쓰기를 발생시키지 않았습니다. WAL 디렉터리가 비어 있고 active 파일이 없는 것은
현재 writer가 첫 append 때 파일을 생성하는 동작에 따른 결과입니다.
Redis DB15는 실제 프로세스 설정에 주입했으며 이번 공개 GET에서 cooldown Redis 명령은 발생하지 않았습니다.
DB15를 다른 작업에 배정하거나 CAP와 데모를 동시에 실행하지 않습니다.

## 실행

별도 프런트 패키지 설치·번들러·빌드는 필요하지 않습니다.
아래는 이 Windows 작업본의 경로입니다. 각 서버는 별도 PowerShell 창에서 실행합니다.
시작 전 3000·8080·3308 listener와 소유 PID를 확인하고, 포트가 사용 중이면 그 프로세스를 임의 종료하지 않습니다.
공유 Redis 서비스는 기존 실행 상태를 사용하며 재시작하지 않습니다.

**1. 기존 데모 MySQL 기동**

```powershell
Set-Location 'C:/Users/cgt/Desktop/Java/pixel-place'
& 'C:/Program Files/MySQL/MySQL Server 8.4/bin/mysqld.exe' --defaults-file='C:/Users/cgt/Desktop/Java/pixel-place/scripts/demo-mysql.ini' --console
```

이미 준비한 전용 인스턴스의 시작 명령입니다. `--initialize`나 원본 `pixel_place.sql`을 실행하지 않습니다.
MySQL 정상 종료는 아래 순서의 `mysqladmin shutdown`을 사용합니다.

**2. API 기동**

```powershell
Set-Location 'C:/Users/cgt/Desktop/Java/pixel-place'
.\scripts\demo-api.ps1
```

`demo-api.ps1`은 실행마다 새 F session을 정하고 기존 비밀 주입 helper를 사용합니다.
DB port·datadir·UUID·schema, 다른 앱 JVM·API 포트, Redis DB15의 다른 client와 현재 상태를 확인한 뒤
해당 JVM에만 DB·WAL·Redis·loopback·JVM temp/JNA 설정을 적용합니다.
충돌 설정이나 소유권 확인 실패는 기동을 중단합니다. 보안 profile을 우회하지 않습니다.

현재 기본 JAR은 `F:/pixel-place-work/sessions/phase19-2-20261019/build/libs/pixel-place-0.0.1-SNAPSHOT.jar`입니다.
백엔드 입력이 같은 경우 이 build를 재사용할 수 있습니다. 소스 변경으로 재빌드가 필요하면
기존 F 빌드 절차로 만든 JAR의 실제 절대 경로를 `-Jar` 인자로 지정합니다.
DB 비밀번호·OAuth 설정·인증 키는 기존 승인된 비밀 설정에서 해당 프로세스 환경으로만 읽으며
명령 인자·README·웹 루트에 복사하지 않습니다.

**3. 프런트 기동**

```powershell
Set-Location 'C:/Users/cgt/Desktop/Java/pixel-place'
& 'C:/Users/cgt/AppData/Roaming/uv/tools/graphifyy/Scripts/python.exe' -u -B -m http.server 3000 --bind 127.0.0.1 --directory 'C:/Users/cgt/Desktop/Java/pixel-place/frontend'
```

확인한 Python은 3.14.3입니다. PATH의 `python`은 WindowsApps 별칭이므로 위 절대 경로를 사용합니다.
브라우저에서 **http://localhost:3000/** 으로 접속합니다.
listener의 `127.0.0.1`과 브라우저 Origin의 `localhost`는 역할이 다릅니다.
웹 루트는 `frontend/` 하나이며 저장소 루트·설정·증거 폴더를 제공하지 않습니다.

## 정상 종료

프런트와 API를 각각 실행한 창에서 **Ctrl+C**로 정상 종료합니다.
API가 종료되기 전에 데모 DB를 내리지 않습니다.
종료 전 별도의 확인용 PowerShell에서 이번 소유 프로세스의 PID를 기록합니다.

```powershell
$demoApiPid = @(Get-NetTCPConnection -LocalPort 8080 -State Listen).OwningProcess | Select-Object -Unique
$demoDbPid = @(Get-NetTCPConnection -LocalPort 3308 -State Listen).OwningProcess | Select-Object -Unique
Get-CimInstance Win32_Process | Where-Object { $_.ProcessId -in @($demoApiPid, $demoDbPid) } | Select-Object ProcessId, Name, CommandLine
```

API의 Spring 정상 종료 메시지와 API PID·8080 listener 소멸을 확인한 뒤,
같은 확인용 PowerShell에서 DB identity·다른 client 부재를 재검증하고 종료합니다.
확인한 PID가 이번 데모 소유 프로세스라는 전제가 충족되지 않으면 여기서 멈춥니다.

```powershell
Set-Location 'C:/Users/cgt/Desktop/Java/pixel-place'
if (-not $demoApiPid -or -not $demoDbPid) { throw 'Record the owned demo PIDs before shutdown' }
if ((Get-Process -Id $demoApiPid -ErrorAction SilentlyContinue) -or
    (Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue)) {
    throw 'API shutdown is not confirmed; keep the demo DB running'
}
. .\scripts\harness-local-secrets.ps1
Import-HarnessLocalSecrets -Root (Get-Location).Path
if (-not $env:DB_PASSWORD) { throw 'Required local credential absent' }
$env:MYSQL_PWD = $env:DB_PASSWORD
try {
    $mysql = 'C:/Program Files/MySQL/MySQL Server 8.4/bin/mysql.exe'
    $identity = @(& $mysql --no-defaults --protocol=TCP --host=127.0.0.1 --port=3308 --user=root --batch --raw --skip-column-names --database=pixel_place_demo -e 'SELECT @@port,@@datadir,@@server_uuid,DATABASE(); SELECT COUNT(*) FROM information_schema.processlist WHERE ID <> CONNECTION_ID() AND COMMAND <> ''Daemon'';' 2>$null)
    if ($LASTEXITCODE -ne 0) { throw 'Demo DB identity query failed' }
    $expected = "3308`tF:\MySQL\demo\data\`t07782aa5-cb43-11f1-9e5a-000000000002`tpixel_place_demo"
    if ($identity.Count -ne 2 -or $identity[0] -cne $expected -or $identity[1] -ne '0') {
        throw 'Demo DB identity or other client check failed; preserve the instance'
    }
    & 'C:/Program Files/MySQL/MySQL Server 8.4/bin/mysqladmin.exe' --no-defaults --protocol=TCP --host=127.0.0.1 --port=3308 --user=root shutdown
    if ($LASTEXITCODE -ne 0) { throw 'Demo DB normal shutdown failed' }
} finally {
    Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
}
Get-Process -Id $demoApiPid, $demoDbPid -ErrorAction SilentlyContinue
Get-NetTCPConnection -LocalPort 3000, 8080, 3308 -State Listen -ErrorAction SilentlyContinue
```

마지막 조회에서 해당 PID와 listener가 남지 않아야 합니다. MySQL 창의 정상 종료 메시지도 확인합니다.
실패하거나 잔여 프로세스가 있으면 상태를 보존하고 원인을 확인하며 강제 종료·데이터 삭제로 우회하지 않습니다.
기존 3306·3307 및 공유 Redis는 종료 대상이 아닙니다.
이번 작업에서는 같은 DB/WAL 쌍의 재기동·실제 조회 후 Spring graceful shutdown과 DB 정상 종료를 확인했습니다.
소유 프런트·API·DB PID 및 3000·8080·3308 listener는 남지 않았고 공유 3306·Redis PID는 유지됐습니다.
Ctrl+C를 처리한 PowerShell은 exit 1이므로 이를 앱 exit 0으로 표현하지 않습니다. 상세 증거는 `작업기록/phase-19-progress.md`에 있습니다.

## 확인한 동작과 검증 범위

2026-10-19 실제 Chromium에서 데모 API의 `GET /api/board`와 원본 타일 `GET`의 200 응답을 확인했습니다.
서버 팔레트는 256개이며 기본 흰색은 index 15입니다.
브라우저에서 타일의 `X-Tile-Version: 0`을 읽었고 Fetch 압축 처리 뒤 본문 길이는 65,536 bytes였습니다.
화면 이동·배율·선택·DPR 2 좌표 변환과 1024×768·1280×720·1920×1080 배치를 확인했습니다.
OAuth·handoff·픽셀 POST·WS 요청과 JavaScript 오류가 발생하지 않았습니다.

별도 합성 브라우저 검증으로 다색 타일의 행 우선 색상 해석, 부분 실패·헤더 누락·잘못된 길이 거부,
메타데이터/타일 재조회 복구, 오류 안내 줄바꿈과 입력별 스크롤 제어를 확인했습니다.
합성 응답 결과는 실제 API 성공 근거와 구분합니다.

Node 기본 테스트 32개는 좌표·드래그·배율·응답 검증과 늦은 응답의 소유권, 동시 요청 제한,
유한 cache, 브라우저 fetch receiver, 대기 중 재조회 취소를 검증합니다.

```powershell
& 'C:/Users/cgt/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/bin/node.exe' --test frontend/tests/*.test.mjs
```

현재 프런트는 `frontend/`의 HTML/CSS/JS·ES module로 구성합니다.
전체 1,024개 타일이나 보드 크기 Canvas를 선할당하지 않으며 overview·미니맵은 연결하지 않습니다.
동시 GET은 4개, 화면 밖 snapshot은 24개까지 유지하고 실패 자동 재시도는 하지 않습니다.
요청 세대와 소유권을 확인하여 늦은 이전 응답이 최신 snapshot을 덮지 못하게 합니다.

구간별 판정·정확한 검증 명령·실패와 수정·증거는 `작업기록/phase-19-progress.md`에 모읍니다.
19단계 1구간의 정적 화면·환경 후보 조사 결과는 당시 이력으로 보존합니다.
18단계의 기존 결과·실패·미완료와 CAP 보류, D-2 전체 회귀 책임은 그대로 유지합니다.
2구간 최종 확인 후 다음 시작점은 **3구간 실제 로그인 연결**입니다.
