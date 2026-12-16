# Opt-in desktop PowerPoint export comparison.
# Run with Windows PowerShell on a workstation with licensed PowerPoint.
# Input deck and candidate slide PNGs are supplied by the operator. No uploads.
[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$Presentation,
    [Parameter(Mandatory=$true)][string]$CandidateDirectory,
    [Parameter(Mandatory=$true)][string]$ReferenceDirectory,
    [ValidateRange(16,4096)][int]$Width=1600,
    [ValidateRange(16,4096)][int]$Height=900,
    [ValidateRange(0,255)][int]$ChannelTolerance=2,
    [ValidateRange(0.0,1.0)][double]$AllowedMismatchFraction=0.0
)
$ErrorActionPreference='Stop'
Add-Type -AssemblyName System.Drawing
$deck=(Resolve-Path -LiteralPath $Presentation).Path
$candidates=(Resolve-Path -LiteralPath $CandidateDirectory).Path
$reference=[IO.Path]::GetFullPath($ReferenceDirectory)
if ($reference.TrimEnd('\') -ieq $candidates.TrimEnd('\')) {
    throw 'Reference and candidate directories must differ.'
}
if (Test-Path -LiteralPath $reference) {
    if (@(Get-ChildItem -LiteralPath $reference -Force).Count -ne 0) {
        throw 'Reference directory must be empty; refusing to overwrite.'
    }
} else { New-Item -ItemType Directory -Path $reference | Out-Null }
$application=$null
$document=$null
$previousSecurity=$null
try {
    $application=New-Object -ComObject PowerPoint.Application
    # Disable macros before opening untrusted decks. Open read-only without window.
    $previousSecurity=$application.AutomationSecurity
    $application.AutomationSecurity=3
    $document=$application.Presentations.Open($deck,-1,0,0)
    $slideCount=[int]$document.Slides.Count
    if ($slideCount -lt 1 -or $slideCount -gt 100 -or
        ([long]$slideCount*$Width*$Height) -gt 64000000) { throw 'Slide/pixel budget exceeded' }
    $ratio=[double]$document.PageSetup.SlideWidth/[double]$document.PageSetup.SlideHeight
    if ([Math]::Abs($ratio-([double]$Width/$Height)) -gt 0.002) {
        throw 'Export dimensions must match the deck aspect ratio.'
    }
    for ($i=1;$i -le $slideCount;$i++) {
        $slide=$document.Slides.Item($i)
        try { $slide.Export((Join-Path $reference ('slide-{0:D3}.png' -f $i)),'PNG',$Width,$Height) }
        finally { [void][Runtime.InteropServices.Marshal]::ReleaseComObject($slide) }
    }
} finally {
    if ($null -ne $document) {
        try { $document.Close() } finally { [void][Runtime.InteropServices.Marshal]::ReleaseComObject($document) }
    }
    # Do not quit a potentially shared desktop PowerPoint session.
    if ($null -ne $application) {
        try {
            if ($null -ne $previousSecurity) { $application.AutomationSecurity=$previousSecurity }
        } finally { [void][Runtime.InteropServices.Marshal]::ReleaseComObject($application) }
    }
}

# Compare without resampling or offset correction. Missing slide/dimension is a failure.
$results=@()
for ($i=1;$i -le $slideCount;$i++) {
    $name='slide-{0:D3}.png' -f $i
    $expected=[System.Drawing.Bitmap]::new((Join-Path $reference $name))
    $actual=$null
    try {
        $actual=[System.Drawing.Bitmap]::new((Join-Path $candidates $name))
        if ($expected.Width -ne $actual.Width -or $expected.Height -ne $actual.Height) {
            throw "Dimension mismatch: $name"
        }
        $bad=0L
        $total=[long]$expected.Width*$expected.Height
        $max=0
        $sum=0L
        for ($y=0;$y -lt $expected.Height;$y++) {
            for ($x=0;$x -lt $expected.Width;$x++) {
                $a=$actual.GetPixel($x,$y); $e=$expected.GetPixel($x,$y)
                $d=[Math]::Max([Math]::Abs([int]$a.R-$e.R),
                    [Math]::Max([Math]::Abs([int]$a.G-$e.G),
                    [Math]::Max([Math]::Abs([int]$a.B-$e.B),[Math]::Abs([int]$a.A-$e.A))))
                $max=[Math]::Max($max,$d)
                $sum+=$d
                if ($d -gt $ChannelTolerance) { $bad++ }
            }
        }
        $results += [pscustomobject]@{
            slide=$name; width=$expected.Width; height=$expected.Height
            mismatchedPixels=$bad; pixels=$total; mismatchFraction=([double]$bad/$total)
            maxChannelDifference=$max; meanMaxChannelDifference=([double]$sum/$total)
        }
    } finally {
        if ($null -ne $actual) { $actual.Dispose() }
        $expected.Dispose()
    }
}
$report=Join-Path $reference 'comparison.json'
$results | ConvertTo-Json -Depth 4 | Set-Content -LiteralPath $report -Encoding UTF8
$results | Format-Table -AutoSize
if (@($results | Where-Object { $_.mismatchFraction -gt $AllowedMismatchFraction }).Count -gt 0) {
    throw "PowerPoint reference comparison exceeded the supplied tolerance. See $report"
}
Write-Host "PowerPoint export comparison passed: $report"
