[CmdletBinding()]
param(
    [Parameter(Mandatory)][string]$JdkRoot,
    [Parameter(Mandatory)][string]$WorkRoot,
    [Parameter(Mandatory)][string]$Destination
)
$ErrorActionPreference='Stop'
$vswhere=Join-Path ${env:ProgramFiles(x86)} 'Microsoft Visual Studio/Installer/vswhere.exe'
$vs=& $vswhere -latest -products '*' -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
if($LASTEXITCODE -ne 0 -or -not $vs){throw 'MSVC x64 tools not found for the PZOpt AOT bootstrap'}
$msvc=Get-ChildItem -LiteralPath (Join-Path $vs 'VC/Tools/MSVC') -Directory | Sort-Object Name -Descending | Select-Object -First 1
$bin=Join-Path $msvc.FullName 'bin/Hostx64/x64'
$sdkRoot=Join-Path ${env:ProgramFiles(x86)} 'Windows Kits/10'
$sdk=Get-ChildItem -LiteralPath (Join-Path $sdkRoot 'Lib') -Directory | Sort-Object Name -Descending | Select-Object -First 1
$sdkInclude=Join-Path $sdkRoot ('Include/'+$sdk.Name)
$includeDirs=@((Join-Path $msvc.FullName 'include'),(Join-Path $JdkRoot 'include'),(Join-Path $JdkRoot 'include/win32'))
$includeDirs+=@('um','shared','ucrt' | ForEach-Object {Join-Path $sdkInclude $_})
$includes=@($includeDirs | ForEach-Object {'/I'+$_})
$source=Join-Path (Split-Path $PSScriptRoot -Parent) 'src/pzopt-preloader/native/windows/aot_bootstrap.c'
$object=Join-Path $WorkRoot 'aot_bootstrap.obj'
& (Join-Path $bin 'cl.exe') /nologo /c /O1 /GS- /Zl /W4 /WX @includes ('/Fo'+$object) $source
if($LASTEXITCODE -ne 0){throw 'PZOpt AOT bootstrap compilation failed'}
[IO.Directory]::CreateDirectory((Split-Path $Destination -Parent)) | Out-Null
$kernel=Join-Path $sdk.FullName 'um/x64/kernel32.lib'
$win32=Join-Path $sdk.FullName 'um/x64/user32.lib'
& (Join-Path $bin 'link.exe') /nologo /DLL /NODEFAULTLIB /ENTRY:DllMain /MACHINE:X64 /DYNAMICBASE /NXCOMPAT /Brepro ('/OUT:'+$Destination) ('/IMPLIB:'+(Join-Path $WorkRoot 'aot_bootstrap.lib')) $object $kernel $win32
if($LASTEXITCODE -ne 0){throw 'PZOpt AOT bootstrap linking failed'}
