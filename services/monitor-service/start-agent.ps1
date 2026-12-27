# Local TEST only. Keep media, models and the cache outside the repository.
param(
  [Parameter(Mandatory=$true)][string]$Assets,
  [Parameter(Mandatory=$true)][string]$Mapping,
  [Parameter(Mandatory=$true)][string]$Layouts,
  [Parameter(Mandatory=$true)][string]$Cache,
  [string]$Python = (Join-Path $PSScriptRoot '.venv/Scripts/python.exe'),
  [ValidateRange(1024,65535)][int]$Port = 5408,
  [switch]$Build,
  [switch]$Refresh
)
$ErrorActionPreference = 'Stop'
$repo = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '../..')).Path
$frontend = Join-Path $repo 'frontend'
$dist = Join-Path $frontend 'dist'
$Python = (Resolve-Path -LiteralPath $Python).Path
$Assets = (Resolve-Path -LiteralPath $Assets).Path
$Mapping = (Resolve-Path -LiteralPath $Mapping).Path
$Layouts = (Resolve-Path -LiteralPath $Layouts).Path
$Cache = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Cache)
if ($Cache.StartsWith($repo + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase) -or
    [IO.Path]::GetExtension($Cache) -ne '.json') {
  throw 'Choose a cache .json file outside this repository.'
}
if ($Cache -in @($Mapping, $Layouts, (Join-Path $Assets 'bindings.json'))) {
  throw 'Use a separate cache file, not an input manifest.'
}
$folder = Split-Path -Parent $Cache
[IO.Directory]::CreateDirectory($folder) | Out-Null
if (-not (Test-Path -LiteralPath (Join-Path $folder 'seat-map.csv'))) {
  Write-Warning 'No seat-map.csv beside the cache. Missing anchors will stay unmapped.'
}
if ($Build -or -not (Test-Path -LiteralPath (Join-Path $dist 'index.html'))) {
  Push-Location -LiteralPath $frontend
  try {
    if (-not (Test-Path -LiteralPath 'node_modules')) {
      npm.cmd ci --no-audit --no-fund
      if ($LASTEXITCODE) { throw 'npm ci failed' }
    }
    npm.cmd run build
    if ($LASTEXITCODE) { throw 'Frontend build failed' }
  } finally { Pop-Location }
}
$options = @('-B', '-X', 'utf8', '-u', '-m', 'monitor.agent', '--port', $Port,
  '--assets', $Assets, '--mapping', $Mapping, '--layouts', $Layouts, '--cache', $Cache, '--dist', $dist)
if ($Refresh) { $options += '--refresh' }
Push-Location -LiteralPath $PSScriptRoot
try {
  & $Python @options
  if ($LASTEXITCODE) { throw 'B monitor assistant exited with an error' }
} finally { Pop-Location }
