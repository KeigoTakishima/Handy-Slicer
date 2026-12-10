# 開発用の環境変数をこの PowerShell セッションだけに設定する。
# 使い方: . .\tools\env.ps1   （先頭のドットとスペースが必要）
# C ドライブの空きが少ないため、Gradle のキャッシュと一時ファイルを D ドライブに置く。

if (-not $env:HS_DEV_ROOT) { $env:HS_DEV_ROOT = "D:\dev" }

$env:JAVA_HOME        = if ($env:HS_JAVA_HOME) { $env:HS_JAVA_HOME } else { "C:\Program Files\Android\Android Studio\jbr" }
$env:ANDROID_HOME     = if ($env:HS_ANDROID_HOME) { $env:HS_ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$env:GRADLE_USER_HOME = Join-Path $env:HS_DEV_ROOT ".gradle"
$tmp = Join-Path $env:HS_DEV_ROOT "tmp"
New-Item -ItemType Directory -Force $tmp, $env:GRADLE_USER_HOME | Out-Null
$env:TEMP = $tmp
$env:TMP  = $tmp
$env:Path = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:Path"

Write-Host "JAVA_HOME        = $env:JAVA_HOME"
Write-Host "ANDROID_HOME     = $env:ANDROID_HOME"
Write-Host "GRADLE_USER_HOME = $env:GRADLE_USER_HOME"
Write-Host "TEMP             = $env:TEMP"
