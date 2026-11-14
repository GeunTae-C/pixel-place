# pixel-place

**취업 제출용 · 3~5분 요약:** [서비스·핵심 문제 해결·실제 시연 보기](docs/portfolio-summary.md)

HTML/CSS/JavaScript와 Canvas로 구성한 데스크톱 픽셀 보드입니다.
현재 프런트는 서버의 보드·256색 팔레트·현재 보이는 원본 타일을 조회하고,
이동·확대/축소·좌표 및 배치 색상 선택을 지원합니다.
카카오 로그인·같은 탭의 로그인 유지·로컬 로그아웃을 연결했습니다.
실제 픽셀 배치·예상 쿨다운·결과 안내와 공개 WebSocket 수신·제한된 재연결을 연결했습니다.
선택만으로 타일을 바꾸지 않으며, 검증한 서버 수락과 수신 변경을 snapshot에 병합합니다.

**19단계 로컬 최소 데모의 핵심 흐름을 확인했습니다.** 로그인한 사용자의 배치와 비로그인 관전자의
실시간 반영, 새로고침 후 상태 유지, 서버 쿨다운 거절을 시연할 수 있습니다.
메모리를 실시간 기준으로 사용하고 WAL로 쓰기 내구성을 확보한 뒤 DB에 비동기 반영하는 과정을
실제 사용자 화면으로 확인하는 것이 이 데모의 목적입니다. 공개 배포나 프로젝트 전체 완료를 뜻하지 않습니다.

프로젝트 소개와 대표 문제 해결 사례는 [포트폴리오](docs/portfolio.md), 주장별 확인 수준과 조건·한계는
[포트폴리오 근거](docs/portfolio-evidence.md)에서 볼 수 있습니다. 기존 데모·실험 자료를 바탕으로 작성했으며 새 성능 측정 결과는 아닙니다.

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
| 다시 불러오기 | 메타데이터 실패 시 초기 조회 재시도. 연결 중인 시도는 유지하며, 연결 상태에 따라 현재 타일 재조회 또는 새 연결 시도 |

배율은 **0.5 → 1 → 2 → 4 → 8 → 16 → 32배**입니다.
0.5배는 1배보다 가로·세로 각각 두 배 범위를 보여줍니다.
선택한 실제 좌표는 이동·확대/축소·창 크기 변경 뒤에도 유지됩니다.
화면 밖으로 나간 선택 테두리는 해당 위치가 다시 보이면 표시됩니다.
보드 경계에서 이동을 제한하며 표시 영역보다 작은 축은 가운데 배치합니다.

조회 상태와 다시 불러오기는 상단 로고·연결 영역 사이에 있습니다.
아직 받지 못한 영역과 실패한 영역은 정상 흰색 픽셀과 구분합니다.
재조회 중 이전 화면을 유지할 때도 갱신 중·실패 상태를 표시합니다.
상단에서 **실시간 연결 상태**와 **현재 영역 조회 상태**를 따로 확인할 수 있습니다.

## 실시간 반영과 재연결

로그인하지 않아도 `ws://localhost:8080/ws`의 공개 변경을 받습니다. 브라우저의 표준 WebSocket을 사용하며
JWT query·Authorization·subprotocol을 추가하지 않습니다. 접속 Origin은 기존 `http://localhost:3000` 허용 정책을 따릅니다.
보드 메타데이터를 확인하고 수신 처리를 등록한 뒤, WS가 열린 다음 현재 타일을 조회합니다.
조회 중 받은 변경은 해당 타일에 보관했다가 snapshot과 병합하며 정상 이벤트마다 GET을 추가하지 않습니다.

연결 시도는 최대 **15초** 기다립니다. 실패하면 현재 보드를 공개 GET으로 조회하고 **최신 상태 확인 필요**를 표시합니다.
자동 재시도는 **1초 → 2초 → 4초 → 8초 → 15초**, 최대 **5회**입니다. 실패할 때마다 같은 fallback GET을 반복하지 않습니다.
연결이 잠깐 열렸다는 이유로 횟수를 초기화하지 않고, 같은 연결이 **30초 이상 유지되고 현재 영역 조회·병합까지 완료**되면 예산을 초기화합니다.
소진되면 자동 시도를 멈추고 다시 불러오기를 안내합니다. 잘못된 수신 메시지도 적용하지 않고 연결을 닫아 같은 제한 안에서 복구합니다.

새 연결은 이전 연결의 조회·변경 기록·화면 밖 cache를 버리고 현재 보이는 타일을 다시 받습니다.
연결이 유효하고 현재 보이는 모든 타일의 새 snapshot과 변경 병합이 끝난 경우에만 **실시간 연결됨 · 현재 영역 조회 완료**를 표시합니다.
이동·확대·창 크기 변경으로 새 영역을 읽는 동안은 동기화 중이며, 일부 타일 실패나 단절 중 GET 성공은 완료로 표시하지 않습니다.
이는 현재 영역의 조회 완료이며 전체 보드의 영구 최신 상태를 보장한다는 뜻은 아닙니다.

다시 불러오기는 연결이 정상이면 현재 타일만 재조회합니다. 미연결·재시도 소진 상태에서는 예약을 정리하고 새 연결을 시도하며,
이미 연결 중이면 그 시도를 사용합니다. WS 실패를 확인한 상태에서는 현재 타일의 공개 GET도 수행합니다.
연속 클릭은 진행 중 조회와 연결을 합치며, 타일 GET만 실패했다면 정상 WS를 끊지 않습니다.
페이지를 떠나면 소켓·재시도·연결 기한을 정리하고, 보존 페이지로 돌아오면 새 연결과 현재 영역 조회를 한 번 시작합니다.
단순 탭 focus·표시 상태 변경은 정상 연결을 다시 만들지 않습니다.

## 로그인과 로그아웃

상단 **카카오 로그인**을 누르면 같은 탭에서 카카오 인증으로 이동합니다. 인증 뒤 보드로 돌아오면
임시 handoff 쿠키를 기존 API에서 Access로 교환하고, 유효한 응답을 이 탭의 sessionStorage에 저장한 뒤 **로그인됨**을 표시합니다.
공개 보드·타일 조회에는 인증 정보를 보내지 않습니다. 카카오 계정 입력·추가 인증·동의는 사용자가 브라우저에서 진행합니다.

새로고침은 저장된 절대 만료 시각을 유지하며 수명을 늘리지 않습니다. Access 수명은 최대 15분이고 자동 갱신은 없습니다.
만료되거나 후속 보호 요청에서 인증이 거부되면 다시 로그인해야 합니다. **로그아웃**은 이 탭에 보관한 서비스 로그인 정보를 지웁니다.
서버 토큰 폐기나 카카오 계정 전체 로그아웃은 수행하지 않습니다.

로그인 안내는 타일 조회 안내와 별도로 표시됩니다. 저장소 차단·교환 실패·시간 초과 때는 성공으로 표시하지 않으며 새 로그인을 시작할 수 있습니다.
저장소 삭제가 실패하면 로그아웃이 영구 반영됐다고 표시하지 않고 해당 실패를 안내합니다.
읽을 수 있는 403은 접속 주소·Origin 설정을 확인하고, 상태를 읽지 못하는 통신 실패는 네트워크·주소·Origin을 함께 확인합니다.
브라우저 주소는 `http://localhost:3000/`, API는 `http://localhost:8080`, 카카오 앱의 등록 Redirect URI는
`http://localhost:8080/login/oauth2/code/kakao`여야 합니다. 임의의 CORS 확대나 인증 우회 설정은 사용하지 않습니다.

## 픽셀 배치와 결과 확인

로그인 후 보드 좌표와 팔레트 색상을 고르면 **픽셀 배치**를 누를 수 있습니다.
전송 중에는 한 요청만 허용하며, 이동·확대·선택 변경은 계속 가능합니다. 응답은 클릭 당시의 좌표와 색상에 적용하고 현재 선택은 유지합니다.
같은 색으로 다시 배치해도 서버 이벤트와 쿨다운을 소비합니다.

서버의 200 수락을 검증하면 수락 안내와 **180초 예상 대기 시간**을 표시합니다. 수락은 WAL·메모리 반영과 dirty mark가 완료된 상태이며 DB flush 완료를 뜻하지 않습니다.
요청 당시와 같은 화면 세대이면 수락 색을 바로 병합합니다. 요청 중 재연결 등으로 세대가 바뀌었다면 수락 안내·쿨다운은 유지하고,
현재 보이는 해당 타일은 수락 이후 GET으로 확인합니다. 화면 밖 보유 타일은 재방문할 때 새로 조회합니다.
예상 대기 중에는 버튼을 막고, 0초가 되면 다시 직접 요청할 수 있습니다. 최종 허용 여부는 서버가 결정합니다.
새로고침·새 로그인 뒤에는 쿨다운이 미확인 상태입니다. 대기 중 새 페이지에서 요청하면 서버의 429와 유효한 잔여시간으로 타이머를 보정합니다.
잘못된 잔여시간을 받으면 쿨다운 거절과 시간 확인 불가를 안내합니다. 별도 쿨다운 저장이나 자동 배치는 없습니다.

400은 입력 확인, 401은 재로그인, 읽을 수 있는 403은 권한·주소·Origin 확인으로 안내합니다.
서버 5xx·통신 실패·15초 기한 초과·잘못된 성공 응답은 **결과 미확정**입니다. 로그아웃·페이지 이탈·브라우저 취소가 서버 쓰기를 취소했다는 뜻은 아닙니다.
GET 재조회와 WS 수신은 현재 픽셀 상태를 갱신하며, 같은 색이 보여도 특정 미확정 요청의 성공을 증명하지 않습니다. 재전송은 결과를 확인한 뒤 새로 버튼을 누른 경우에만 수행합니다.
WS 단절만으로 정상 HTTP 배치를 막거나 진행 중 POST를 취소하지 않습니다. 수락 색이 보여도 실시간 미연결 안내는 유지하며,
수신 이벤트는 미확정·429·쿨다운·인증 안내를 바꾸지 않습니다.

큰 정수 버전은 `JSON.parse` reviver의 `context.source`와 BigInt로 원문 정밀도를 보존합니다.
해당 표준 기능을 지원하는 최신 브라우저를 사용하세요. 지원하지 않으면 성공 응답을 정상 수락으로 설치하지 않고 미확정으로 안내하며,
WS 메시지도 적용하지 않고 최신 상태 확인 필요를 표시합니다.

## 재사용할 데모 환경

2026-10-19에 준비한 전용 MySQL 인스턴스를 사용하며, 현재 기본 보드는 2026-11-12에 적재·검증한 완성 그림 스냅샷입니다.
정확한 비밀 없는 값은 `scripts/demo-environment.json`, MySQL 경로는 `scripts/demo-mysql.ini`에 있습니다.
기존 운영 3306·시험 3307·CAP 데이터 및 Redis DB0/1은 보존합니다.

| 항목 | 확정 구성 |
| --- | --- |
| 브라우저 Origin | `http://localhost:3000/` |
| API | `http://localhost:8080`, listener `127.0.0.1:8080`, production 기본 profile·group write 정책 |
| 공개 WS | `ws://localhost:8080/ws`, 로그인과 독립된 raw WebSocket 수신 |
| 데모 DB | `127.0.0.1:3308/pixel_place_demo_final_20261112`, 데이터 `F:/MySQL/demo/data` |
| DB UUID | `07782aa5-cb43-11f1-9e5a-000000000002` |
| 데모 WAL | `F:/pixel-place-wal/demo/final-board-20261112/pixel-place.wal` |
| 데모 Redis | 기존 `127.0.0.1:6379` 서비스의 DB15를 데모 용도로 예약 |
| 생성물 | F의 기존 work/session/evidence 영역. 소스·문서·최신 Graphify는 C 유지 |

DB와 WAL은 위 쌍을 함께 재사용합니다. 재실행 때 초기화·DDL 재적용·새 WAL 경로 생성을 하지 않습니다.
현재 보드는 완성 그림의 z=0 타일 1,024개를 version 0, main checkpoint 0, 빈 이벤트 이력·WAL로 시작하는 초기 스냅샷입니다.
이후 정상 배치가 발생하면 기존 write·flush·recovery 경로로 이어집니다. 기존 `pixel_place_demo`와
`F:/pixel-place-wal/demo/phase19-2-20261019/pixel-place.wal`은 이전 데모 복귀용으로 보존합니다.
전환 전 실행 설정은 `F:/pixel-place-work/evidence/demo-board-final-20261112/rollback/demo-environment.json`에 있습니다.
복귀 시 API를 정상 종료한 뒤 이 파일을 `scripts/demo-environment.json`으로 복원하고 DB/WAL 쌍을 함께 확인합니다.
Redis DB15는 실제 프로세스의 쿨다운 저장소입니다.
DB15를 다른 작업에 배정하거나 CAP와 데모를 동시에 실행하지 않습니다.

## 실행

별도 프런트 패키지 설치·번들러·빌드는 필요하지 않습니다.
필요한 프로그램은 JDK 21, 기존 MySQL 8.4·Redis 서비스, Python 3, 데스크톱 브라우저입니다.
프런트 테스트를 실행할 때는 Node가 추가로 필요합니다. 현재 실제 시연 환경은 Windows의 Microsoft Edge 155입니다.
카카오 앱에는 위 Redirect URI와 허용 주소를 등록하고, 기존 `local-secrets` helper가 읽는 DB 비밀번호·OAuth 설정·
JWT 및 OAuth 쿠키 비밀값을 준비해야 합니다. 비밀값을 프런트나 실행 명령 인자에 넣지 않습니다.
아래는 이 Windows 작업본의 경로입니다. 각 서버는 별도 PowerShell 창에서 실행합니다.
시작 전 3000·8080·3308 listener와 소유 PID를 확인하고, 포트가 사용 중이면 그 프로세스를 임의 종료하지 않습니다.
공유 Redis 서비스는 기존 실행 상태를 사용하며 재시작하지 않습니다.

**시작 전 확인:** 지정 DB 데이터·UUID·WAL 쌍을 보존하고 C/F 여유 공간과 기존 JAR의 입력 대응을 확인합니다.
기존 helper의 최소 여유 10GiB guard를 유지하며 이번 실행의 로그·캡처는 F의 새 evidence 폴더에 둡니다.
MySQL을 올린 뒤 API 기동 전에 전용 DB identity와 users/events/checkpoint 및 WAL 크기를 읽어 시작값으로 기록합니다.
과거 문서의 집계를 현재값으로 가정하지 않습니다. API helper가 검사하는 Redis DB15는 자연 만료 뒤 빈 상태여야 합니다.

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
기동 guard는 Redis DB15가 비어 있어야 통과합니다. 이전 정상 배치의 키가 남으면 소유와 유효 TTL을 읽기 전용으로 확인하고 자연 만료를 기다립니다.
키 삭제·TTL 단축·Redis flush로 우회하지 않으며 소유 불명·만료 없는 키는 별도로 확인해야 합니다.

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

먼저 보드를 연 브라우저 탭을 닫거나 `about:blank`로 이동해 WS와 자동 재시도를 종료합니다.
API를 종료하기 전에 별도의 확인용 PowerShell에서 이번 소유 프로세스의 PID를 먼저 기록합니다.

```powershell
$demoApiPid = @(Get-NetTCPConnection -LocalPort 8080 -State Listen).OwningProcess | Select-Object -Unique
$demoDbPid = @(Get-NetTCPConnection -LocalPort 3308 -State Listen).OwningProcess | Select-Object -Unique
Get-CimInstance Win32_Process | Where-Object { $_.ProcessId -in @($demoApiPid, $demoDbPid) } | Select-Object ProcessId, Name, CommandLine
```

이제 API를 실행한 창에서 **Ctrl+C**로 정상 종료합니다. API가 종료되기 전에 데모 DB를 내리지 않습니다.
API의 Spring 정상 종료 메시지와 API PID·8080 listener 소멸을 확인한 뒤,
같은 확인용 PowerShell에서 DB identity·다른 client 부재를 재검증하고,
MySQL이 아직 실행 중일 때 최종 users/events/checkpoint 집계를 읽은 뒤 종료합니다.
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
    $identity = @(& $mysql --no-defaults --protocol=TCP --host=127.0.0.1 --port=3308 --user=root --batch --raw --skip-column-names --database=pixel_place_demo_final_20261112 -e 'SELECT @@port,@@datadir,@@server_uuid,DATABASE(); SELECT COUNT(*) FROM information_schema.processlist WHERE ID <> CONNECTION_ID() AND COMMAND <> ''Daemon'';' 2>$null)
    if ($LASTEXITCODE -ne 0) { throw 'Demo DB identity query failed' }
    $expected = "3308`tF:\MySQL\demo\data\`t07782aa5-cb43-11f1-9e5a-000000000002`tpixel_place_demo_final_20261112"
    if ($identity.Count -ne 2 -or $identity[0] -cne $expected -or $identity[1] -ne '0') {
        throw 'Demo DB identity or other client check failed; preserve the instance'
    }
    & $mysql --no-defaults --protocol=TCP --host=127.0.0.1 --port=3308 --user=root --batch --raw --database=pixel_place_demo_final_20261112 -e 'SELECT COUNT(*) AS users_count FROM users; SELECT COUNT(*) AS events_count,MIN(event_seq),MAX(event_seq) FROM pixel_events; SELECT checkpoint_name,last_flushed_event_seq FROM wal_checkpoint;' 2>$null
    if ($LASTEXITCODE -ne 0) { throw 'Demo DB final counts failed; keep the instance running' }
    & 'C:/Program Files/MySQL/MySQL Server 8.4/bin/mysqladmin.exe' --no-defaults --protocol=TCP --host=127.0.0.1 --port=3308 --user=root shutdown
    if ($LASTEXITCODE -ne 0) { throw 'Demo DB normal shutdown failed' }
} finally {
    Remove-Item Env:MYSQL_PWD -ErrorAction SilentlyContinue
}
Get-Process -Id $demoApiPid, $demoDbPid -ErrorAction SilentlyContinue
Get-NetTCPConnection -LocalPort 3000, 8080, 3308 -State Listen -ErrorAction SilentlyContinue
```

MySQL 창의 정상 종료 메시지를 확인한 뒤 프런트 창에서도 **Ctrl+C**를 누릅니다.
위 마지막 PID/listener 조회를 다시 실행하여 이번 소유 PID와 3000·8080·3308이 남지 않는지 확인합니다.
종료 후 WAL 크기와 종료 전에 읽은 DB 집계를 시작값과 대조합니다. 쿨다운 키는 자연 만료시키며 실제 배치 데이터는 보존합니다.
실패하거나 잔여 프로세스가 있으면 상태를 보존하고 원인을 확인하며 강제 종료·데이터 삭제로 우회하지 않습니다.
기존 3306·3307 및 공유 Redis는 종료 대상이 아닙니다.
19-4에서는 같은 DB/WAL 쌍의 재기동·실제 조회 후 Spring graceful shutdown과 DB 정상 종료를 확인했습니다.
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

2026-10-20에는 실제 카카오 로그인 후 보드 복귀와 handoff 교환 200, `로그인됨` 표시를 확인했습니다.
같은 탭의 새로고침은 원래 만료 시각을 유지했고, 로컬 로그아웃 후 새로고침은 비로그인을 유지했습니다.
다시 로그인하여 두 번째 실제 교환 200도 확인했습니다. 이는 3구간의 인증 검증 이력입니다.

19-4에서는 실제 로그인 후 `(4180, 4142)`에 검정(0번)을 배치해 200 수락과 `eventSeq=1`, `tileVersion=1`을 확인했습니다.
새로고침 뒤 같은 위치의 GET 값과 Canvas 검정 표시, 로그인 유지, 새 페이지 쿨다운 미확인을 확인했습니다.
180초 안의 두 번째 명시적 요청은 429와 `remainingMillis=179781`을 반환했고 예상 타이머가 보정됐습니다.
합성 브라우저에서는 GET 추가 없이 수락 색이 Canvas에 바로 반영되는 것과 오류·페이지 수명·세 해상도를 별도로 검증했습니다.

19-5 실제 재개 검증에서는 정상 카카오 로그인 A의 배치와 독립된 비로그인 B의 대응 WS 프레임·Canvas 변경을 확인했습니다.
정상 이벤트의 추가 타일 GET은 0건이었으며, B가 단절된 동안의 두 번째 배치는 첫 자동 재연결 이후 현재 타일 GET으로 복구됐습니다.
실제 요청·프레임·조회 수와 데이터 보존·종료 근거는 진행 기록의 최신 19-5 재개 항목에 있습니다.

Node 기본 테스트 32개는 좌표·드래그·배율·응답 검증과 늦은 응답의 소유권, 동시 요청 제한,
유한 cache, 브라우저 fetch receiver, 대기 중 재조회 취소를 검증합니다.
새 인증 테스트는 복귀 표식·교환·저장·만료·로그아웃·늦은 응답을 검증하며, 아래 명령으로 기존 테스트와 함께 실행합니다.
배치·병합 테스트는 고정 요청·정밀한 long·역순/중복 변경·재조회 교차·예상 타이머·거절/미확정·세션과 페이지 수명을 검증합니다.

```powershell
& 'C:/Users/cgt/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/bin/node.exe' --test frontend/tests/*.test.mjs
```

현재 프런트는 `frontend/`의 HTML/CSS/JS·ES module로 구성합니다.
전체 1,024개 타일이나 보드 크기 Canvas를 선할당하지 않으며 overview·미니맵은 연결하지 않습니다.
동시 GET은 4개, 화면 밖 snapshot은 24개까지 유지하며, 타일 GET 실패 자체의 자동 재시도는 하지 않습니다.
요청 세대와 소유권을 확인하여 늦은 이전 응답이 최신 snapshot을 덮지 못하게 합니다.

구간별 판정·정확한 검증 명령·실패와 수정·증거는 `작업기록/phase-19-progress.md`에 모읍니다.
19단계 1구간의 정적 화면·환경 후보 조사 결과는 당시 이력으로 보존합니다.
18단계의 기존 결과·실패·미완료와 CAP 보류, D-2 전체 회귀 책임은 그대로 유지합니다.
실시간 수신·재연결을 포함한 구간별 구현·실제 검증의 판정과 정상 종료 상태는 `작업기록/phase-19-progress.md`의 최신 기록을 따릅니다.
19-6의 실제 시연과 근거 대응·검토·정상 종료 결과는 같은 진행 기록의 마지막 항목에 있습니다.

## 짧은 시연

A와 B는 저장소가 분리된 브라우저 프로필 또는 컨텍스트로 준비하고 B는 비로그인으로 둡니다.
같은 영역의 초기 조회와 WS 연결이 끝난 뒤 다음 순서로 진행합니다.

1. A에서 정상 카카오 로그인 후 이동·확대/축소를 보여주고, 보이는 좌표와 기존 색과 다른 팔레트 색을 선택합니다.
2. A의 **픽셀 배치**를 한 번 누릅니다. 수락 좌표·색상과 예상 180초 대기를 확인합니다.
3. B를 이동하거나 새로고침하지 않고 해당 픽셀의 실시간 색 변경을 확인합니다. 선택 테두리 없이 충분히 확대합니다.
4. A를 **브라우저 새로고침**합니다. 로그인 복원, 현재 영역 조회 완료와 픽셀 유지, 쿨다운 미확인을 확인합니다.
5. 첫 수락 후 180초 안이면 좌표·색상을 다시 선택해 버튼으로 한 번 요청하고 서버의 429·예상 타이머 보정을 확인합니다.
   준비 중 180초를 넘겼다면 429를 기대하지 않습니다. 결과 미확정 요청을 자동 재전송하지 않습니다.

2026-10-21 최종 시연의 순서 있는 캡처와 설명은
`F:/pixel-place-work/evidence/phase19-6-final-20261021-160000/demo.html`을 브라우저로 열어 볼 수 있습니다.
같은 폴더의 `browser-real.json`에는 실제 POST 2건(200 1건·429 1건), 대응 WS·GET·Canvas 관측이 있습니다.
정상 수락은 `(4100, 4096)`, 4번 남색, eventSeq/tileVersion 4이며 B의 정상 이벤트 관측 중 추가 타일 GET은 0건입니다.
첫 새로고침 캡처가 조회 중 순간을 잡아, 429 뒤 추가 쓰기 없는 새로고침으로 조회 완료 화면을 보완했습니다.
이 순서 차이는 시연 설명에도 표시했습니다. 자료는 로컬 파일이며 공개 URL은 없습니다.

재연결 장면은 같은 코드의 기존 검증 자료
`F:/pixel-place-work/evidence/phase19-5-real-resume-20261021-144131/`를 재사용합니다.
B가 놓친 변경을 첫 자동 재연결 이후 새 GET으로 복구한 세 캡처와 실제 관측을 별도 실행으로 표시했습니다.
연결 실패 시 최신성 안내를 확인하고, 자동 재시도 소진 뒤에는 **다시 불러오기**, 인증 만료·401에는 **카카오 로그인**을 사용합니다.
일부 타일 조회 실패는 해당 실패 표시를 확인하고 재조회합니다. 공개 GET 성공만으로 실시간 연결 복구를 판단하지 않습니다.

현재 지원·확인 범위는 localhost의 데스크톱 데모입니다. 기본 픽셀은 흰색(index 15)이며 EMPTY/투명 상태는 없습니다.
Access 최대 15분·자동 갱신 없음·탭 단위 로컬 로그아웃·재시도 소진 후 수동 복구 제약을 유지합니다.
실제 BFCache 수용, 모바일·다른 브라우저 확대, Java 전체 회귀·CAP·D-2·공개 배포는 이번 완료 범위에 포함하지 않습니다.
다음 후보는 별도 요청에 따른 대표 문제 해결 사례 정리 또는 대표 부하 조건의 제한된 비교이며 자동으로 시작하지 않습니다.
