# Compare the Android reference tile data against native Windows GDI+.
# This is a hatch-source conformance check, not a PowerPoint export oracle.
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$source = Join-Path $PSScriptRoot '../app/src/main/java/com/veilframe/app/pdf/operations/DrawingMlHatchSamples.kt'
$raw = Get-Content -LiteralPath $source -Raw
$rows = @{}
foreach ($m in [regex]::Matches($raw, '"(\w+)" to intArrayOf\(([^)]+)\)')) {
    $rows[$m.Groups[1].Value] = @($m.Groups[2].Value.Split(',') | ForEach-Object {
        [Convert]::ToInt32($_.Trim().Substring(2), 16)
    })
}
$rows['lgGrid'] = $rows['cross']
$styles = @{
    horz='Horizontal'; vert='Vertical'; dnDiag='ForwardDiagonal'; upDiag='BackwardDiagonal'
    cross='Cross'; lgGrid='LargeGrid'; diagCross='DiagonalCross'
    pct5='Percent05'; pct10='Percent10'; pct20='Percent20'; pct25='Percent25'
    pct30='Percent30'; pct40='Percent40'; pct50='Percent50'; pct60='Percent60'
    pct70='Percent70'; pct75='Percent75'; pct80='Percent80'; pct90='Percent90'
    ltDnDiag='LightDownwardDiagonal'; ltUpDiag='LightUpwardDiagonal'
    dkDnDiag='DarkDownwardDiagonal'; dkUpDiag='DarkUpwardDiagonal'
    wdDnDiag='WideDownwardDiagonal'; wdUpDiag='WideUpwardDiagonal'
    ltVert='LightVertical'; ltHorz='LightHorizontal'; narVert='NarrowVertical'; narHorz='NarrowHorizontal'
    dkVert='DarkVertical'; dkHorz='DarkHorizontal'; dashDnDiag='DashedDownwardDiagonal'
    dashUpDiag='DashedUpwardDiagonal'; dashHorz='DashedHorizontal'; dashVert='DashedVertical'
    smConfetti='SmallConfetti'; lgConfetti='LargeConfetti'; zigZag='ZigZag'; wave='Wave'
    diagBrick='DiagonalBrick'; horzBrick='HorizontalBrick'; weave='Weave'; plaid='Plaid'; divot='Divot'
    dotGrid='DottedGrid'; dotDmnd='DottedDiamond'; shingle='Shingle'; trellis='Trellis'; sphere='Sphere'
    smGrid='SmallGrid'; smCheck='SmallCheckerBoard'; lgCheck='LargeCheckerBoard'
    openDmnd='OutlinedDiamond'; solidDmnd='SolidDiamond'
}
if ($rows.Count -ne 54 -or $styles.Count -ne 54) { throw 'Incomplete hatch coverage' }
$levels = @(255, 191, 21, 0)
$failures = [System.Collections.Generic.List[string]]::new()
foreach ($name in ($styles.Keys | Sort-Object)) {
    if (-not $rows.ContainsKey($name) -or $rows[$name].Count -ne 8) { throw "Missing tile: $name" }
    $style = [System.Enum]::Parse([System.Drawing.Drawing2D.HatchStyle], $styles[$name])
    $bitmap = New-Object System.Drawing.Bitmap(16, 16, [System.Drawing.Imaging.PixelFormat]::Format32bppRgb)
    try {
        $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
        try {
            $graphics.PageUnit = [System.Drawing.GraphicsUnit]::Pixel
            $graphics.RenderingOrigin = [System.Drawing.Point]::new(0, 0)
            $brush = New-Object System.Drawing.Drawing2D.HatchBrush($style, [System.Drawing.Color]::Black, [System.Drawing.Color]::White)
            try { $graphics.FillRectangle($brush, 0, 0, 16, 16) }
            finally { $brush.Dispose() }
        } finally { $graphics.Dispose() }
        $bad = 0
        for ($y = 0; $y -lt 16; $y++) {
            for ($x = 0; $x -lt 16; $x++) {
                $index = ($rows[$name][$y % 8] -shr (14 - 2 * ($x % 8))) -band 3
                $expected = $levels[$index]
                $pixel = $bitmap.GetPixel($x, $y)
                if ([Math]::Abs([int]$pixel.R - $expected) -gt 1 -or
                    [Math]::Abs([int]$pixel.G - $expected) -gt 1 -or
                    [Math]::Abs([int]$pixel.B - $expected) -gt 1) { $bad++ }
            }
        }
        if ($bad -gt 0) { $failures.Add("$name : $bad mismatched pixels") }
    } finally { $bitmap.Dispose() }
}
if ($failures.Count -gt 0) {
    $failures | ForEach-Object { Write-Host $_ }
    throw "$($failures.Count) of 54 GDI+ reference patterns differ"
}
Write-Host 'All 54 GDI+ reference tiles matched at 256 pixels each.'
