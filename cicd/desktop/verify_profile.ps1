# The installer check passes a verified JavaFX window. Never search the desktop or send global keys.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes
$root = [Windows.Automation.AutomationElement]::FromHandle([IntPtr][long]$env:DATACRAFT_TEST_HWND)
if ($root.Current.ProcessId -ne [int]$env:DATACRAFT_TEST_PID) { exit 10 }
$toggle = [Windows.Automation.TogglePattern]::Pattern
$invoke = [Windows.Automation.InvokePattern]::Pattern
$on = [Windows.Automation.ToggleState]::On

function Wait-ProfileControl($label, $pattern, $failure, [switch]$Selected, [switch]$Disabled) {
    $match = [Windows.Automation.PropertyCondition]::new(
        [Windows.Automation.AutomationElement]::NameProperty, $label)
    $timer = [Diagnostics.Stopwatch]::StartNew()
    do {
        foreach ($element in $root.FindAll([Windows.Automation.TreeScope]::Descendants, $match)) {
            if ($element.Current.IsEnabled -eq $Disabled.IsPresent) { continue }
            if ($null -eq $pattern) { return }
            $action = $null
            if ($element.TryGetCurrentPattern($pattern, [ref]$action) -and
                (-not $Selected -or $action.Current.ToggleState -eq $on)) {
                return $action
            }
        }
        Start-Sleep -Milliseconds 150
    } while ($timer.Elapsed.TotalSeconds -lt 15)
    exit $failure
}

if ($env:DATACRAFT_TEST_MODE -eq 'create') {
    (Wait-ProfileControl '设置' $toggle 11).Toggle()
    Wait-ProfileControl '本机部署' $null 12
    (Wait-ProfileControl '深色' $toggle 13).Toggle()
    $null = Wait-ProfileControl '深色' $toggle 14 -Selected
    (Wait-ProfileControl '保存' $invoke 15).Invoke()
    # The top bar shows the connection too, but only an existing, active connection has
    # these two button states together in the editor, even in a narrow window.
    $null = Wait-ProfileControl '删除' $invoke 16
    $null = Wait-ProfileControl '使用此连接' $invoke 25 -Disabled
} elseif ($env:DATACRAFT_TEST_MODE -eq 'restore') {
    # Before touching anything, the restored page, theme and active connection must be visible.
    $null = Wait-ProfileControl '设置' $toggle 17 -Selected
    $null = Wait-ProfileControl '深色' $toggle 18 -Selected
    Wait-ProfileControl '本机部署' $null 19
    $null = Wait-ProfileControl '删除' $invoke 26
    $null = Wait-ProfileControl '使用此连接' $invoke 27 -Disabled
    (Wait-ProfileControl '活动' $toggle 20).Toggle()
    Wait-ProfileControl '已保存连接 本机部署' $null 21
    (Wait-ProfileControl '设置' $toggle 22).Toggle()
    $null = Wait-ProfileControl '深色' $toggle 23 -Selected
} else {
    exit 24
}
[Console]::WriteLine($env:DATACRAFT_TEST_MODE)
