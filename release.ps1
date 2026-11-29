# 새 버전 배포: 버전 올리기 -> 공개용 빌드(비밀값 없음) -> GitHub Releases 업로드 -> 개인용 빌드(비밀값 포함)를 바탕화면에
# 사용법:  .\release.ps1 1.2 "변경 내용"   (출력은 *> log 로 받기)
param(
    [Parameter(Mandatory = $true)][string]$VersionName,
    [string]$Notes = "업데이트"
)
$ErrorActionPreference = "Continue"
Set-Location $PSScriptRoot
$env:JAVA_HOME = "C:\Program Files\Microsoft\jdk-21.0.12.8-hotspot"

$gradleFile = "app\build.gradle"
$g = Get-Content $gradleFile -Raw -Encoding UTF8
$code = [int]([regex]::Match($g, 'versionCode (\d+)').Groups[1].Value)
$tag = "v$VersionName"
# 배포할 때마다 versionCode 를 1 올린다 (앱은 이 숫자로 새 버전을 판단 - 이미 깔린 개인용보다 커야 함)
$code++
$g = $g -replace 'versionCode \d+', "versionCode $code"
$g = $g -replace "versionName '[^']*'", "versionName '$VersionName'"
[IO.File]::WriteAllText((Resolve-Path $gradleFile), $g, (New-Object Text.UTF8Encoding $false))

# 1) 공개용: 토픽/서명 키를 넣지 않고 빌드
.\gradlew.bat assembleRelease -PpublicBuild=true --console=plain
if ($LASTEXITCODE -ne 0) { throw "공개용 빌드 실패" }
$out = "build\release-upload"
New-Item -ItemType Directory -Force $out | Out-Null
$pubApk = "$out\claude-alarm.apk"
Copy-Item "app\build\outputs\apk\release\app-release.apk" $pubApk -Force

# 공개용 APK 에 비밀값이 정말 없는지 확인 (dex 안의 문자열 검사)
$secrets = Get-Content "secrets.json" -Raw -Encoding UTF8 | ConvertFrom-Json
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::OpenRead((Resolve-Path $pubApk))
try {
    foreach ($entry in $zip.Entries) {
        if ($entry.FullName -notlike "*.dex") { continue }
        $ms = New-Object IO.MemoryStream
        $s = $entry.Open(); $s.CopyTo($ms); $s.Close()
        $text = [Text.Encoding]::ASCII.GetString($ms.ToArray())
        foreach ($v in @($secrets.topic, $secrets.cmd_topic, $secrets.secret)) {
            if ($v -and $text.Contains($v)) { throw "공개용 APK 에 비밀값이 들어 있음 - 배포 중단" }
        }
    }
} finally { $zip.Dispose() }
Write-Host "비밀값 검사 통과"

[IO.File]::WriteAllText("$PWD\$out\version.json", "{`"versionCode`":$code,`"versionName`":`"$VersionName`"}", (New-Object Text.UTF8Encoding $false))
gh release create $tag "$pubApk" "$out\version.json" --title "$VersionName" --notes "$Notes" --latest
if ($LASTEXITCODE -ne 0) { throw "업로드 실패" }

# 2) 개인용: 비밀값 포함 (처음 설치할 때만 필요, 이후엔 자동 업데이트가 설정을 유지)
.\gradlew.bat assembleRelease --console=plain
if ($LASTEXITCODE -ne 0) { throw "개인용 빌드 실패" }
Copy-Item "app\build\outputs\apk\release\app-release.apk" "$env:USERPROFILE\Desktop\클로드알람.apk" -Force

# 폰 앱(v1.2+)에 '지금 업데이트 확인' 신호 보내기 (서명됨, 알림으로 보이지 않음)
python "$env:USERPROFILE\.claude\tools\claude-alarm\claude_alarm.py" update
Write-Host "배포 완료: $tag (versionCode $code)"
