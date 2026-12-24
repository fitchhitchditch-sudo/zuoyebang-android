# 静态检查：Java 里 (类型) findViewById(R.id.xxx) 的强制类型，必须和布局里该 id 的元素类型一致。
# 这类不一致不会编译报错，但运行到 onCreate/onCreateView 就是 ClassCastException 闪退（v1.4.0 踩过）。
# 用法：powershell -NoProfile -ExecutionPolicy Bypass -File cxhw\tools\check-casts.ps1
param(
    [string]$ProjectDir = (Join-Path (Split-Path -Parent (Split-Path -Parent $PSScriptRoot)) "cxhw")
)

$ErrorActionPreference = "Stop"
$srcDir = Join-Path $ProjectDir "src\com\lzu\cxhw"
$resDir = Join-Path $ProjectDir "res\layout"

# 1) 收集布局里每个 id 的元素类型（同 id 出现在多个布局时，记录所有类型）
$idTypes = @{}
foreach ($f in Get-ChildItem -Path $resDir -Filter *.xml) {
    $text = [IO.File]::ReadAllText($f.FullName)
    foreach ($m in [regex]::Matches($text, '<([A-Za-z][A-Za-z0-9_.]*)\s[^>]*?@\+id/([A-Za-z0-9_]+)')) {
        $type = $m.Groups[1].Value
        $id = $m.Groups[2].Value
        if (-not $idTypes.ContainsKey($id)) { $idTypes[$id] = New-Object System.Collections.Generic.List[string] }
        if (-not $idTypes[$id].Contains($type)) { $idTypes[$id].Add($type) }
    }
}

# 2) 扫描所有 Java：强制类型与布局类型逐一比对
$problems = New-Object System.Collections.Generic.List[string]
$checked = 0
foreach ($f in Get-ChildItem -Path $srcDir -Filter *.java) {
    $text = [IO.File]::ReadAllText($f.FullName)
    foreach ($m in [regex]::Matches($text, '\(\s*([A-Za-z][A-Za-z0-9_.]*)\s*\)\s*findViewById\s*\(\s*R\.id\.([A-Za-z0-9_]+)\s*\)')) {
        $cast = $m.Groups[1].Value
        if ($cast.Contains(".")) { $cast = $cast.Substring($cast.LastIndexOf(".") + 1) }
        $id = $m.Groups[2].Value
        $checked++
        if (-not $idTypes.ContainsKey($id)) {
            $problems.Add("$($f.Name): id/$id 在 res/layout 里不存在（运行时 findViewById 返回 null）")
            continue
        }
        $types = $idTypes[$id]
        $ok = $false
        foreach ($t in $types) { if ($t -eq $cast -or $t.EndsWith("." + $cast)) { $ok = $true } }
        # View 是万能基类：用它接就不会崩
        if ($cast -eq "View" -or $cast -eq "android.view.View") { $ok = $true }
        if (-not $ok) {
            $problems.Add("$($f.Name): (${cast}) id/$id 但布局里是 $($types -join ' / ')")
        }
    }
}

if ($problems.Count -eq 0) {
    Write-Output "[OK] check-casts: $checked 处 findViewById 强转全部与布局一致"
    exit 0
}
Write-Output "[FAIL] check-casts: 发现 $($problems.Count) 处不一致（运行时会 ClassCastException）"
foreach ($p in $problems) { Write-Output "  - $p" }
exit 1
