<#
.SYNOPSIS
    Charles Native MCP Windows zero-invasion launcher (Charles 5.x & 4.x).
.DESCRIPTION
    Injects dist\charles-mcp-agent.jar into Charles via JAVA_TOOL_OPTIONS without
    modifying any files in the Charles installation directory and without enabling
    the Windows system proxy.
.EXAMPLE
    .\scripts\launch_charles_mcp.ps1
    .\scripts\launch_charles_mcp.ps1 -Background
    .\scripts\launch_charles_mcp.ps1 -McpPort 18888 -CharlesDir "C:\Program Files\Charles"
#>
[CmdletBinding()]
param(
    [string]$CharlesDir = $env:CHARLES_HOME,
    [string]$McpHost = $(if ($env:CHARLES_MCP_HOST) { $env:CHARLES_MCP_HOST } else { "127.0.0.1" }),
    [int]$McpPort = $(if ($env:CHARLES_MCP_PORT) { [int]$env:CHARLES_MCP_PORT } else { 18888 }),
    [Alias("Bg")]
    [switch]$Background,
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$ExtraArgs
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectDir = Split-Path -Parent $ScriptDir
$AgentJar = Join-Path $ProjectDir "dist\charles-mcp-agent.jar"

if (-not (Test-Path -LiteralPath $AgentJar)) {
    throw "[ERROR] Agent jar not found at: $AgentJar. Please build dist\charles-mcp-agent.jar first."
}

function Find-CharlesDir {
    param([string]$Hint)
    $candidates = @()
    if ($Hint) { $candidates += $Hint }
    $candidates += @(
        "C:\Program Files\Charles",
        "C:\Program Files (x86)\Charles",
        (Join-Path $env:LOCALAPPDATA "Programs\Charles")
    )
    foreach ($dir in $candidates) {
        if ($dir -and (Test-Path -LiteralPath (Join-Path $dir "Charles.exe"))) {
            return $dir
        }
    }
    return $null
}

$ResolvedCharlesDir = Find-CharlesDir -Hint $CharlesDir
if (-not $ResolvedCharlesDir) {
    throw "[ERROR] Could not locate Charles.exe. Pass -CharlesDir or set CHARLES_HOME."
}

$CharlesExe = Join-Path $ResolvedCharlesDir "Charles.exe"

# Locate charles.jar (Charles 5.x/4.x typically places jars under lib\)
$CharlesJar = Join-Path $ResolvedCharlesDir "lib\charles.jar"
if (-not (Test-Path -LiteralPath $CharlesJar)) {
    $CharlesJar = Join-Path $ResolvedCharlesDir "charles.jar"
}
if (-not (Test-Path -LiteralPath $CharlesJar)) {
    throw "[ERROR] Could not locate charles.jar under $ResolvedCharlesDir"
}

# Inspect charles.jar using native .NET ZipFile (no external tools required)
Add-Type -AssemblyName System.IO.Compression.FileSystem
$IsModular5x = $false
$Packages = New-Object System.Collections.Generic.HashSet[string]

$Zip = [System.IO.Compression.ZipFile]::OpenRead($CharlesJar)
try {
    foreach ($entry in $Zip.Entries) {
        $name = $entry.FullName
        if ($name -eq "module-info.class") {
            $IsModular5x = $true
            continue
        }
        if ($name.EndsWith(".class") -and $name.Contains("/")) {
            $lastSlash = $name.LastIndexOf("/")
            $pkg = $name.Substring(0, $lastSlash).Replace("/", ".")
            [void]$Packages.Add($pkg)
        }
    }
} finally {
    $Zip.Dispose()
}

function Format-JvmOpt {
    param([string]$Opt)
    if ($Opt -match '\s') {
        return '"' + $Opt + '"'
    }
    return $Opt
}

$JvmOpts = New-Object System.Collections.Generic.List[string]

if ($IsModular5x) {
    Write-Host "[launch] Detected Charles 5.x modular runtime ($CharlesJar)"
    $JvmOpts.Add((Format-JvmOpt "-Djava.class.path=$AgentJar"))
    $JvmOpts.Add("--add-modules=com.google.gson")
    $JvmOpts.Add("-Djava.util.logging.config.class=io.charlesmcp.agent.AgentMain")
    $JvmOpts.Add("-Dcharles.mcp.host=$McpHost")
    $JvmOpts.Add("-Dcharles.mcp.port=$McpPort")
    $SortedPkgs = $Packages | Sort-Object
    foreach ($pkg in $SortedPkgs) {
        $JvmOpts.Add("--add-opens=com.charlesproxy/$pkg=ALL-UNNAMED")
    }
} else {
    Write-Host "[launch] Detected Charles 4.x non-modular runtime ($CharlesJar)"
    $LibDir = Split-Path -Parent $CharlesJar
    $GsonJar = Get-ChildItem -Path $LibDir -Filter "gson*.jar" -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($GsonJar) {
        $ClassPath = "$AgentJar;$($GsonJar.FullName)"
    } else {
        $ClassPath = $AgentJar
    }
    $JvmOpts.Add((Format-JvmOpt "-Djava.class.path=$ClassPath"))
    $JvmOpts.Add("-Djava.util.logging.config.class=io.charlesmcp.agent.AgentMain")
    $JvmOpts.Add("-Dcharles.mcp.host=$McpHost")
    $JvmOpts.Add("-Dcharles.mcp.port=$McpPort")
}

if ($env:CHARLES_EXTRA_JVM_OPTS) {
    $JvmOpts.Add($env:CHARLES_EXTRA_JVM_OPTS)
}

$env:JAVA_TOOL_OPTIONS = ($JvmOpts -join " ")

Write-Host "[launch] Starting Charles from: $CharlesExe"
Write-Host "[launch] Native MCP endpoint: http://${McpHost}:${McpPort}/mcp"
Write-Host "[launch] Note: Windows system proxy will NOT be enabled by this script."

$StartParams = @{
    FilePath = $CharlesExe
}
if ($ExtraArgs -and $ExtraArgs.Count -gt 0) {
    $StartParams.ArgumentList = $ExtraArgs
}

function Test-McpHealthNoProxy {
    param([string]$Url)
    # Compatible with both Windows PowerShell 5.1 and PowerShell 7+ (avoids -NoProxy flag)
    $req = [System.Net.HttpWebRequest]::Create($Url)
    $req.Method = "GET"
    $req.Proxy = $null
    $req.Timeout = 2000
    $req.ReadWriteTimeout = 2000
    $resp = $req.GetResponse()
    try {
        $reader = New-Object System.IO.StreamReader($resp.GetResponseStream(), [System.Text.Encoding]::UTF8)
        try {
            return $reader.ReadToEnd()
        } finally {
            $reader.Dispose()
        }
    } finally {
        $resp.Close()
    }
}

if ($Background) {
    $Proc = Start-Process @StartParams -PassThru
    Write-Host "[launch] Charles started in background (PID=$($Proc.Id))"
    $HealthUrl = "http://${McpHost}:${McpPort}/health"
    for ($i = 0; $i -lt 40; $i++) {
        try {
            $body = Test-McpHealthNoProxy -Url $HealthUrl
            Write-Host "[launch] MCP Server ready:"
            Write-Host $body
            exit 0
        } catch {
            Start-Sleep -Milliseconds 500
        }
    }
    Write-Error "[launch] Warning: MCP Server did not respond within 20s at $HealthUrl"
    exit 1
} else {
    Start-Process @StartParams -Wait
}
