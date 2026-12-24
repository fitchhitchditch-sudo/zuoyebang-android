param([string]$ProjectDir = "..")
$ErrorActionPreference = "Stop"
$root = Resolve-Path (Join-Path $PSScriptRoot $ProjectDir) -ErrorAction SilentlyContinue
if (-not $root) { $root = Resolve-Path $ProjectDir }
$res = Join-Path $root "res"
$layoutDir = Join-Path $res "layout"

$A = "http://schemas.android.com/apk/res/android"

# 读取 styles.xml，建立 style -> 属性表
$styleWidth = @{}
$styleHeight = @{}
$stylesPath = Join-Path (Join-Path $res "values") "styles.xml"
$doc = New-Object System.Xml.XmlDocument
$doc.Load($stylesPath)
foreach ($st in $doc.resources.style) {
    $n = $st.GetAttribute("name")
    foreach ($it in $st.item) {
        $an = $it.GetAttribute("name")
        if ($an -eq "android:layout_width") { $styleWidth[$n] = $it.InnerText }
        if ($an -eq "android:layout_height") { $styleHeight[$n] = $it.InnerText }
    }
}

function Has-Attr($node, $name) {
    return $node.HasAttribute($name, $A)
}

$bad = @()
Get-ChildItem $layoutDir -Filter *.xml | ForEach-Object {
    $file = $_.Name
    $x = New-Object System.Xml.XmlDocument
    $x.Load($_.FullName)
    # 所有非根、非 <requestFocus>、非 <include> 的元素都必须有 layout_width/height（可由 style 提供）
    foreach ($el in $x.SelectNodes("//*")) {
        if ($el -eq $x.DocumentElement) { continue }
        if ($el.LocalName -in @("requestFocus", "include", "merge", "item", "shape", "corners", "solid", "gradient", "stroke", "padding", "size")) { continue }
        $pad = $el.ParentNode
        if ($pad.LocalName -in @("shape", "corners", "solid", "gradient", "stroke", "padding", "size", "item", "selector", "layer-list", "ripple")) { continue }
        $style = $el.GetAttribute("style").Replace("@style/", "")
        $hasW = (Has-Attr $el "layout_width") -or ($style -and $styleWidth.ContainsKey($style))
        $hasH = (Has-Attr $el "layout_height") -or ($style -and $styleHeight.ContainsKey($style))
        if (-not $hasW -or -not $hasH) {
            $id = $el.GetAttribute("id", $A)
            $bad += ("{0}: <{1} id={2}> 缺 {3}" -f $file, $el.LocalName, ($(if ($id) { $id } else { "-" })), (@(if (-not $hasW) { "layout_width" }; if (-not $hasH) { "layout_height" }) -join "+"))
        }
    }
}

if ($bad.Count -gt 0) {
    Write-Output ("[FAIL] check-layouts: 发现 {0} 处缺 layout_width/height（inflate 时会崩）" -f $bad.Count)
    $bad | ForEach-Object { Write-Output ("  - " + $_) }
    exit 1
}
Write-Output "[OK] check-layouts: 所有布局子元素都有 layout_width/layout_height（含 style 继承）"
exit 0
