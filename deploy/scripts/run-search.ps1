# 启动模块 C（search-service），自动把仓库根目录 .env 注入为进程环境变量。
# 用法：
#   pwsh deploy/scripts/run-search.ps1
#   pwsh deploy/scripts/run-search.ps1 -AdditionalConfig C:\path\to\search-local.yml
# 说明：Spring Boot 不会自动读取 .env；本脚本读取 KEY=VALUE 后设置到当前进程环境，
# 子进程 java 启动时 application.yml 中的 ${ENV_VAR:} 占位符即可取到值。
param(
    [string]$EnvFile = "",
    [string]$Jar = "",
    [string]$AdditionalConfig = "",
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$ExtraArgs
)

$ErrorActionPreference = "Stop"
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$repoRoot = (Resolve-Path (Join-Path $scriptDir "..\..")).Path

if ([string]::IsNullOrWhiteSpace($EnvFile)) {
    $EnvFile = Join-Path $repoRoot ".env"
}
if ([string]::IsNullOrWhiteSpace($Jar)) {
    $Jar = Join-Path $repoRoot "services\search-service\target\search-service-0.1.0-SNAPSHOT.jar"
}

if (-not (Test-Path -LiteralPath $EnvFile)) {
    throw "未找到 .env 文件：$EnvFile（请从 .env.example 复制并填写）"
}
if (-not (Test-Path -LiteralPath $Jar)) {
    throw "未找到 search-service jar：$Jar（请先执行 mvn -DskipTests package）"
}

$loaded = 0
foreach ($rawLine in (Get-Content -LiteralPath $EnvFile -Encoding UTF8)) {
    $line = $rawLine.Trim()
    if ([string]::IsNullOrWhiteSpace($line) -or $line.StartsWith("#")) {
        continue
    }
    if ($line.StartsWith("export ")) {
        $line = $line.Substring(7).Trim()
    }
    $idx = $line.IndexOf("=")
    if ($idx -le 0) {
        continue
    }
    $key = $line.Substring(0, $idx).Trim()
    $value = $line.Substring($idx + 1).Trim()
    if ($value.Length -ge 2) {
        $first = $value[0]
        $last = $value[$value.Length - 1]
        if (($first -eq '"' -and $last -eq '"') -or ($first -eq "'" -and $last -eq "'")) {
            $value = $value.Substring(1, $value.Length - 2)
        }
    }
    if ($key -match '^[A-Za-z_][A-Za-z0-9_]*$') {
        [Environment]::SetEnvironmentVariable($key, $value, "Process")
        $loaded++
    }
}
Write-Host "[run-search] 已从 $EnvFile 加载 $loaded 个环境变量"

$javaExe = "java"
if (-not [string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
    $candidate = Join-Path $env:JAVA_HOME "bin\java.exe"
    if (Test-Path -LiteralPath $candidate) {
        $javaExe = $candidate
    }
}

$javaArgs = @("-jar", $Jar)
if (-not [string]::IsNullOrWhiteSpace($AdditionalConfig)) {
    $cfgPath = (Resolve-Path -LiteralPath $AdditionalConfig).Path -replace '\\', '/'
    $javaArgs += "--spring.config.additional-location=file:$cfgPath"
}
if ($ExtraArgs) {
    $javaArgs += $ExtraArgs
}

Write-Host "[run-search] 启动：$javaExe $($javaArgs -join ' ')"
& $javaExe @javaArgs
exit $LASTEXITCODE