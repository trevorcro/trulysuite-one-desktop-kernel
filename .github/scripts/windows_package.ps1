<#
.SYNOPSIS
  Packs a built Flutter Windows Release folder into a Truly app's two
  Windows downloads (2026-12-18): one shared copy, dot-sourced by
  build_standalone_WINDOWS_EXE.ps1 (built on this PC) and by the GitHub
  Windows build itself (tools\github\windows_build.yml: copied with
  win_pack_portable_exe.ps1 into each desktop kernel repo's .github\scripts
  by tools\apple\kernel.ps1 Copy-KernelScripts; the runner installs Enigma
  Virtual Box and publishes the two files on trulysuite.com). DESIGN
  DECISION #1: one copy.

    <OutDir>\TrulySuite-<Name>-Windows.exe  one portable exe
      (win_pack_portable_exe.ps1, Enigma Virtual Box)
    <OutDir>\TrulySuite-<Name>-Windows.zip  the same build unpacked, for a
      PC whose antivirus distrusts the packed exe: a "Truly Suite <Title>"
      folder (Truly One: "Truly One") with the exe named TrulySuite-<Name>.exe

    <OutDir>\TrulySuite-<Name>-Windows.msi  an installer (New-WindowsAppMsi,
      2026-12-29), on GitHub only, for the apps marked Msi in
      build_standalone_WINDOWS_EXE.ps1's table

  No build number in any name (build rule 10).
#>

# Answers @{ Exe = <path>; Zip = <path> }. $binary: the exe's name in the
# Release folder without .exe (the runner's BINARY_NAME). $folderTitle: the
# zip's folder name.
function New-WindowsAppPackages([string]$release, [string]$binary, [string]$name, [string]$folderTitle, [string]$outDir) {
    $packer = Join-Path $PSScriptRoot 'win_pack_portable_exe.ps1'
    if (-not (Test-Path (Join-Path $release "$binary.exe"))) { throw "No $binary.exe in $release" }
    New-Item -ItemType Directory -Force $outDir | Out-Null
    $packed = Join-Path $outDir "TrulySuite-$name-Windows.exe"
    if (Test-Path $packed) { Remove-Item $packed -Force }
    & powershell -NoProfile -ExecutionPolicy Bypass -File $packer -ReleaseDir $release -ExeName "$binary.exe" -OutFile $packed |
        Out-Host
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path $packed)) { throw "Packing $packed failed" }
    Write-Host "Packed exe: $packed"

    $stage = Join-Path $env:TEMP ('truly-zip-' + [guid]::NewGuid().ToString('N'))
    $inside = Join-Path $stage $folderTitle
    $zipped = Join-Path $outDir "TrulySuite-$name-Windows.zip"
    try {
        Copy-Item $release $inside -Recurse
        Rename-Item (Join-Path $inside "$binary.exe") "TrulySuite-$name.exe"
        if (Test-Path $zipped) { Remove-Item $zipped -Force }
        Compress-Archive -Path $inside -DestinationPath $zipped -CompressionLevel Optimal
        Write-Host "Packed zip: $zipped"
    } finally {
        Remove-Item $stage -Recurse -Force -ErrorAction SilentlyContinue
    }
    return @{ Exe = $packed; Zip = $zipped }
}

# ---- The .msi installer (the user, 2026-12-29: "yes, add the .msi, starting
# with mail by truly") ------------------------------------------------------
# Made with WiX 5.0.2 on GitHub's runner (windows_build.yml installs it). Kept
# at 5: from 6 on WiX asks businesses for a fee, and 7 wants its licence
# accepted. Installed for the person alone, no administrator needed, into
# %LOCALAPPDATA%\Programs\<title>, with a Start menu entry; unsigned. What the
# app keeps for the person is in other folders and is never touched, by an
# upgrade or an uninstall (DESIGN DECISION #3).

# One GUID per app for ever, made from its file name: it is how a newer .msi
# finds the older one to replace. Never change this text or an app's Name.
function Get-WindowsUpgradeCode([string]$name) {
    $md5 = [System.Security.Cryptography.MD5]::Create()
    try { return [guid]::new($md5.ComputeHash([Text.Encoding]::UTF8.GetBytes("com.trulysuite.windows.msi/$name"))).ToString('D') }
    finally { $md5.Dispose() }
}

# Writes $outFile from $inside, a folder holding the app as it is installed.
# Its version is 1.0.<build number>: Windows compares only those three parts.
function New-WindowsMsiFile([string]$inside, [string]$name, [string]$title, [int]$number, [string]$icon, [string]$outFile, [string]$compression = 'high') {
    if ($number -lt 0 -or $number -gt 65535) { throw "An .msi cannot carry build number $number (0 to 65535)" }
    $wix = Join-Path $HOME '.dotnet\tools\wix.exe'
    if (-not (Test-Path $wix)) { throw 'WiX is not installed (dotnet tool install --global wix --version 5.0.2).' }
    $t = [System.Security.SecurityElement]::Escape($title)
    $files = [System.Security.SecurityElement]::Escape((Join-Path $inside '**'))
    $ico = [System.Security.SecurityElement]::Escape($icon)
    $exe = "TrulySuite-$name.exe"
    # The app opens once a person's own install ends; never on /qn or an uninstall.
    $wxs = @"
<Wix xmlns="http://wixtoolset.org/schemas/v4/wxs">
  <Package Name="$t" Manufacturer="Truly Suite" Version="1.0.$number" UpgradeCode="$(Get-WindowsUpgradeCode $name)" Scope="perUser" Compressed="yes">
    <MajorUpgrade Schedule="afterInstallInitialize" DowngradeErrorMessage="A newer version of [ProductName] is already installed." />
    <MediaTemplate EmbedCab="yes" CompressionLevel="$compression" />
    <Icon Id="AppIcon.ico" SourceFile="$ico" />
    <Property Id="ARPPRODUCTICON" Value="AppIcon.ico" />
    <Property Id="ARPURLINFOABOUT" Value="https://trulysuite.com" />
    <Property Id="ARPNOMODIFY" Value="1" />
    <StandardDirectory Id="LocalAppDataFolder">
      <Directory Id="TrulyPrograms" Name="Programs">
        <Directory Id="INSTALLFOLDER" Name="$t" />
      </Directory>
    </StandardDirectory>
    <ComponentGroup Id="AppFiles" Directory="INSTALLFOLDER">
      <Files Include="$files" />
    </ComponentGroup>
    <StandardDirectory Id="ProgramMenuFolder">
      <Component Id="StartMenu">
        <Shortcut Id="StartMenuShortcut" Name="$t" Target="[INSTALLFOLDER]$exe" WorkingDirectory="INSTALLFOLDER" />
        <RegistryValue Root="HKCU" Key="Software\Truly Suite\Installed\$name" Name="StartMenu" Type="integer" Value="1" KeyPath="yes" />
      </Component>
    </StandardDirectory>
    <Feature Id="App" Title="$t">
      <ComponentGroupRef Id="AppFiles" />
      <ComponentRef Id="StartMenu" />
    </Feature>
    <CustomAction Id="OpenApp" Directory="INSTALLFOLDER" ExeCommand="&quot;[INSTALLFOLDER]$exe&quot;" Return="asyncNoWait" />
    <InstallExecuteSequence>
      <Custom Action="OpenApp" After="InstallFinalize" Condition="UILevel &gt;= 3 AND NOT Installed" />
    </InstallExecuteSequence>
  </Package>
</Wix>
"@
    $work = Join-Path $env:TEMP ('truly-wix-' + [guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Force $work | Out-Null
    try {
        $source = Join-Path $work 'app.wxs'
        [IO.File]::WriteAllText($source, $wxs, (New-Object System.Text.UTF8Encoding $false))
        & $wix build $source -arch x64 -pdbtype none -intermediatefolder (Join-Path $work 'obj') -o $outFile | Out-Host
        if ($LASTEXITCODE -ne 0 -or -not (Test-Path $outFile)) { throw "WiX could not make $outFile (exit $LASTEXITCODE)" }
    } finally {
        Remove-Item $work -Recurse -Force -ErrorAction SilentlyContinue
    }
}

# msiexec, silently; its log's end on a failure.
function Invoke-Msi([string]$what, [string]$msi) {
    $log = Join-Path $env:TEMP ('truly-msi-' + [guid]::NewGuid().ToString('N') + '.log')
    $p = Start-Process msiexec.exe -ArgumentList $what, "`"$msi`"", '/qn', '/norestart', '/l*v', "`"$log`"" -Wait -PassThru
    if ($p.ExitCode -ne 0) {
        if (Test-Path $log) { Get-Content $log -Tail 60 | Out-Host }
        throw "msiexec $what $(Split-Path $msi -Leaf) failed (exit $($p.ExitCode))"
    }
    Remove-Item $log -Force -ErrorAction SilentlyContinue
}

# The files in $folder, as paths inside it. Not from Get-ChildItem's FullName:
# that spells out a shortened folder (GitHub's TEMP is C:\Users\RUNNER~1\...),
# so it does not begin with $folder (the second run, 2026-12-29).
function Get-FilesInside([string]$folder) {
    [IO.Directory]::GetFiles($folder, '*', [IO.SearchOption]::AllDirectories) | ForEach-Object { $_.Substring($folder.Length).TrimStart('\') }
}

# Really installs $older, then $msi over it, then uninstalls: throws, naming
# everything that is not as it should be. For a build machine only: it would remove
# the app from a PC that has it, so it refuses to run anywhere but on GitHub.
function Test-WindowsMsi([string]$older, [string]$msi, [string]$inside, [string]$name, [string]$title, [int]$number) {
    if ($env:GITHUB_ACTIONS -ne 'true') { throw 'Test-WindowsMsi runs on a GitHub runner only.' }
    $place = Join-Path $env:LOCALAPPDATA "Programs\$title"
    $shortcut = Join-Path ([Environment]::GetFolderPath('Programs')) "$title.lnk"
    # Windows may list an app installed for one person under HKLM too (the
    # first run, 2026-12-29: installed, and not found under HKCU alone).
    function Get-Entries {
        @('HKCU:\Software', 'HKLM:\Software', 'HKLM:\Software\WOW6432Node' |
            ForEach-Object { Get-ChildItem "$_\Microsoft\Windows\CurrentVersion\Uninstall" -ErrorAction SilentlyContinue } |
            ForEach-Object { Get-ItemProperty $_.PSPath } | Where-Object { $_.PSObject.Properties['DisplayName'] -and $_.DisplayName -eq $title })
    }
    $wrong = New-Object System.Collections.Generic.List[string]
    function Test-Installed([int]$build) {
        $before = $wrong.Count
        $entries = @(Get-Entries)
        if ($entries.Count -ne 1 -or $entries[0].DisplayVersion -ne "1.0.$build") {
            $wrong.Add("Windows lists '$title' as: $(($entries | ForEach-Object DisplayVersion) -join ', '); expected 1.0.$build once")
        }
        foreach ($f in Get-FilesInside $inside) {
            $there = New-Object IO.FileInfo (Join-Path $place $f)
            if (-not $there.Exists -or $there.Length -ne (New-Object IO.FileInfo (Join-Path $inside $f)).Length) { $wrong.Add("Build $build, not installed whole: $f") }
        }
        if (-not (Test-Path -LiteralPath $shortcut)) { $wrong.Add("No Start menu entry: $shortcut") }
        else {
            $target = (New-Object -ComObject WScript.Shell).CreateShortcut($shortcut).TargetPath
            if ($target -ne (Join-Path $place "TrulySuite-$name.exe")) { $wrong.Add("The Start menu entry opens $target") }
        }
        return $wrong.Count -eq $before
    }
    Invoke-Msi '/i' $older
    if (Test-Installed ($number - 1)) { Write-Host 'Checked: installs' }
    Invoke-Msi '/i' $msi
    if (Test-Installed $number) { Write-Host 'Checked: upgrades the older one' }
    Invoke-Msi '/x' $msi
    $left = @()
    if (@(Get-Entries).Count) { $left += 'its entry in the list of apps' }
    if (Test-Path -LiteralPath $shortcut) { $left += $shortcut }
    if (Test-Path -LiteralPath $place) { $left += $place; $left += @(Get-FilesInside $place) }
    if ($left.Count) { $wrong.Add("The uninstall left: $($left -join ', ')") } else { Write-Host 'Checked: uninstalls, nothing left' }
    if ($wrong.Count) { throw "The .msi is not right:`n$(($wrong | Select-Object -First 40) -join "`n")" }
}

# <OutDir>\TrulySuite-<Name>-Windows.msi, put there only once it was really
# installed, upgraded and uninstalled. After New-WindowsAppPackages, whose exe
# packer puts the Visual C++ runtime in $release. $icon: the app's .ico.
function New-WindowsAppMsi([string]$release, [string]$binary, [string]$name, [string]$title, [int]$number, [string]$icon, [string]$outDir) {
    if (-not (Test-Path (Join-Path $release 'vcruntime140.dll'))) { throw "No Visual C++ runtime in $release (New-WindowsAppPackages first)" }
    if ($number -lt 1) { throw "The .msi needs a build number of 1 or more, not $number" }
    $stage = Join-Path $env:TEMP ('truly-msi-' + [guid]::NewGuid().ToString('N'))
    $inside = Join-Path $stage 'app'
    try {
        New-Item -ItemType Directory -Force $stage | Out-Null
        Copy-Item $release $inside -Recurse
        Rename-Item (Join-Path $inside "$binary.exe") "TrulySuite-$name.exe"
        $older = Join-Path $stage 'older.msi'
        $made = Join-Path $stage "TrulySuite-$name-Windows.msi"
        New-WindowsMsiFile $inside $name $title ($number - 1) $icon $older 'none'
        New-WindowsMsiFile $inside $name $title $number $icon $made
        Test-WindowsMsi $older $made $inside $name $title $number
        $final = Join-Path $outDir "TrulySuite-$name-Windows.msi"
        Copy-Item $made $final -Force
        Write-Host "Made msi: $final"
        return $final
    } finally {
        Remove-Item $stage -Recurse -Force -ErrorAction SilentlyContinue
    }
}
