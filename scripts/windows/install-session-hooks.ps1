#Requires -Version 7.0
param(
    [Parameter(Mandatory)][string]$MetricfolioHome,
    [string]$CodexHome = $(if ($env:CODEX_HOME) { $env:CODEX_HOME } else { Join-Path $env:USERPROFILE '.codex' }),
    [string]$ClaudeConfigDir = $(if ($env:CLAUDE_CONFIG_DIR) { $env:CLAUDE_CONFIG_DIR } else { Join-Path $env:USERPROFILE '.claude' })
)

$ErrorActionPreference = 'Stop'
$homePath = (Resolve-Path -LiteralPath $MetricfolioHome).ProviderPath
$eventsDirectory = Join-Path $homePath '.session-events'
[IO.Directory]::CreateDirectory($eventsDirectory) | Out-Null
$scriptPath = Join-Path $PSScriptRoot 'session-hook.ps1'

function Register-MetricfolioHook([string]$ConfigPath, [string]$Agent) {
    $config = if (Test-Path -LiteralPath $ConfigPath) {
        Get-Content -LiteralPath $ConfigPath -Raw | ConvertFrom-Json -AsHashtable
    } else { @{} }
    if ($config -isnot [Collections.IDictionary]) { throw "Expected a JSON object in $ConfigPath" }
    if (!$config.Contains('hooks')) { $config.hooks = @{} }
    if ($config.hooks -isnot [Collections.IDictionary]) { throw "Expected a hooks object in $ConfigPath" }

    # Use Windows PowerShell's argv contract across cmd.exe, PowerShell, and Bash.
    # The encoded command invokes the checked-in script and passes two literal arguments.
    $scriptArg = $scriptPath.Replace("'", "''")
    $eventsArg = $eventsDirectory.Replace("'", "''")
    $invocation = "& '$scriptArg' -Agent '$Agent' -EventsDirectory '$eventsArg'"
    $encoded = [Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($invocation))
    $command = "powershell.exe -NoLogo -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -EncodedCommand $encoded"
    $handler = @{ type = 'command'; command = $command; timeout = 10 }
    if ($Agent -eq 'claude-code') { $handler.shell = 'powershell' }

    foreach ($hookEvent in @('SessionStart', 'UserPromptSubmit')) {
        $groups = @($config.hooks[$hookEvent] | Where-Object { $null -ne $_ })
        if (@($groups | ForEach-Object { $_.hooks } | Where-Object { $_.command -eq $command }).Count) { continue }
        $group = @{ hooks = @($handler) }
        if ($hookEvent -eq 'SessionStart') { $group.matcher = '^startup$' }
        $config.hooks[$hookEvent] = $groups + @($group)
    }

    [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($ConfigPath)) | Out-Null
    $temporary = "$ConfigPath.$([guid]::NewGuid().ToString('N')).tmp"
    [IO.File]::WriteAllText($temporary, ($config | ConvertTo-Json -Depth 100))
    [IO.File]::Move($temporary, $ConfigPath, $true)
}

Register-MetricfolioHook (Join-Path $CodexHome 'hooks.json') 'codex'
Register-MetricfolioHook (Join-Path $ClaudeConfigDir 'settings.json') 'claude-code'
Write-Output "Metricfolio session hooks added. Restart the agent apps and trust the Metricfolio hooks in Codex /hooks."
