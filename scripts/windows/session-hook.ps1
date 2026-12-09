param(
    [Parameter(Mandatory)][ValidateSet('codex', 'claude-code')][string]$Agent,
    [Parameter(Mandatory)][string]$EventsDirectory
)

$ErrorActionPreference = 'Stop'
[Console]::InputEncoding = [Text.UTF8Encoding]::new($false)
$event = [Console]::In.ReadToEnd() | ConvertFrom-Json
$at = [DateTimeOffset]::UtcNow
if ($event.session_id -notmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$') { return }

$kind = switch ($event.hook_event_name) {
    'SessionStart' { 'start' }
    'UserPromptSubmit' { 'prompt' }
}
if (!$kind) { return }
$marker = $null
if ($kind -eq 'prompt' -and $event.prompt -match '\A\[Metricfolio run ([a-f0-9-]{36})\](?:\r?\n|\z)') {
    $marker = $Matches[1].ToLowerInvariant()
}

# Pair each PID with its birth time. Stop on missing processes or apparent PID reuse.
# Only executable names and birth times are read. Command lines and prompts are not recorded.
$ancestors = [Collections.Generic.List[object]]::new()
try {
    $child = Get-CimInstance Win32_Process -Filter "ProcessId=$PID" -Property ProcessId, ParentProcessId, CreationDate, Name
    for ($depth = 0; $child -and $child.ParentProcessId -gt 0 -and $depth -lt 32; $depth++) {
        $parent = Get-CimInstance Win32_Process -Filter "ProcessId=$($child.ParentProcessId)" -Property ProcessId, ParentProcessId, CreationDate, Name
        if (!$parent -or !$parent.CreationDate -or $parent.CreationDate -gt $child.CreationDate) { break }
        if ($parent.Name -in @('codex.exe', 'claude.exe')) {
            $ancestors.Add(@{
                name = $parent.Name.ToLowerInvariant()
                key = "$($parent.ProcessId):$($parent.CreationDate.ToUniversalTime().Ticks)"
            })
            if ($ancestors.Count -eq 2) { break }
        }
        $child = $parent
    }
} catch {
    $ancestors.Clear()
}

$expectedName = if ($Agent -eq 'codex') { 'codex.exe' } else { 'claude.exe' }
$process = $null
$parentProcess = $null
if ($ancestors.Count -gt 0 -and $ancestors[0].name -eq $expectedName) {
    $process = $ancestors[0].key
    if ($ancestors.Count -gt 1) { $parentProcess = $ancestors[1].key }
}

$row = [ordered]@{
    agent = $Agent
    sessionId = $event.session_id.ToLowerInvariant()
    cwd = $event.cwd
    kind = $kind
    marker = $marker
    at = $at.ToString('o')
    process = $process
    parent = $parentProcess
    parentCodexThread = if ($env:CODEX_THREAD_ID -match '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$') {
        $env:CODEX_THREAD_ID.ToLowerInvariant()
    } else { $null }
}
# Publish each event atomically so Docker readers never see a partly written JSON object.
$eventName = [guid]::NewGuid().ToString('N')
$tempPath = Join-Path $EventsDirectory "$eventName.tmp"
[IO.File]::WriteAllText($tempPath, ($row | ConvertTo-Json -Compress))
[IO.File]::Move($tempPath, (Join-Path $EventsDirectory "$eventName.json"))
