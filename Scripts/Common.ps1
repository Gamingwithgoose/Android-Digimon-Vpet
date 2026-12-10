$ErrorActionPreference='Stop'
$Root=Split-Path -Parent $PSScriptRoot
$Tools=Join-Path $Root 'Tools'
New-Item -ItemType Directory -Force $Tools | Out-Null
[Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
function FetchZip([string[]]$Urls,[string]$Dest,[scriptblock]$Validate,[string]$ArchiveName) {
 if(Test-Path $Dest){if(& $Validate $Dest){return}}
 $manual=Join-Path $Tools $ArchiveName
 $sources=@()
 if(Test-Path $manual){$sources+=@($manual)}
 if(!$Offline){$sources+=@($Urls)}
 $errors=@()
 foreach($source in $sources){
  $attempts=if($source -eq $manual){1}else{3}
  for($i=1;$i -le $attempts;$i++){
   $zip=Join-Path $Tools ([guid]::NewGuid().ToString()+'.zip')
   $temp=$Dest+'.partial-'+[guid]::NewGuid().ToString()
   try {
    if($source -eq $manual){Copy-Item -LiteralPath $manual -Destination $zip}
    else {
     Write-Host "Downloading $source (attempt $i/$attempts)"
     try {Invoke-WebRequest -UseBasicParsing -Uri $source -OutFile $zip -TimeoutSec 300}
     catch {
      Write-Warning "PowerShell download failed: $($_.Exception.Message). Trying curl."
      if(!(Get-Command curl.exe -ErrorAction SilentlyContinue)){throw}
      & curl.exe --fail --location --connect-timeout 30 --max-time 600 --output $zip $source | Out-Host
      if($LASTEXITCODE -ne 0){throw "curl failed (exit $LASTEXITCODE)"}
     }
    }
    Expand-Archive -LiteralPath $zip -DestinationPath $temp -Force
    if(!(& $Validate $temp)){throw 'Archive does not contain the required tools.'}
    if(Test-Path $Dest){Remove-Item -LiteralPath $Dest -Recurse -Force}
    Move-Item -LiteralPath $temp -Destination $Dest
    return
   }catch{
    $errors+="${source}: $($_.Exception.Message)"
    Write-Warning $errors[-1]
    if($i -lt $attempts){Start-Sleep -Seconds (2*$i)}
   }finally{
    foreach($item in @($zip,$temp)){if(Test-Path $item){Remove-Item -LiteralPath $item -Recurse -Force -ErrorAction SilentlyContinue}}
   }
  }
 }
 throw "Unable to prepare $Dest. Check network/proxy settings or manually download an official ZIP to $manual. Sources: $($Urls -join ', '). $($errors -join '; ')"
}
function RunChecked($Exe,[string[]]$ArgsList) {
 & $Exe @ArgsList
 if($LASTEXITCODE -ne 0){throw "$Exe failed (exit $LASTEXITCODE)"}
}
function FindJava($Folder) {
 if(!$Folder -or !(Test-Path $Folder)){return}
 $candidates=@(Join-Path $Folder 'bin/java.exe')
 $candidates+=@(Get-ChildItem -LiteralPath $Folder -Filter java.exe -Recurse -File -ErrorAction SilentlyContinue | Where-Object {$_.Directory.Name -eq 'bin'} | ForEach-Object {$_.FullName})
 foreach($java in ($candidates | Select-Object -Unique)){
  if(!(Test-Path $java)){continue}
  $jdkHome=Split-Path (Split-Path $java -Parent) -Parent
  if(!(Test-Path (Join-Path $jdkHome 'bin/javac.exe'))){continue}
  $release=Join-Path $jdkHome 'release'
  if((Test-Path $release) -and ((Get-Content $release -Raw) -match '(?m)^JAVA_VERSION="17(?:[."]|$)')){return $jdkHome}
 }
}
function GetAdb {
 $local=Join-Path $Tools 'platform-tools-package/platform-tools/adb.exe'
 if(Test-Path $local){return $local}
 foreach($sdk in @($env:ANDROID_HOME,$env:ANDROID_SDK_ROOT,(Join-Path $env:LOCALAPPDATA 'Android/Sdk'))){
  if($sdk){$a=Join-Path $sdk 'platform-tools/adb.exe';if(Test-Path $a){return $a}}
 }
 $existing=Get-Command adb.exe -ErrorAction SilentlyContinue
 if($existing){return $existing.Source}
 FetchZip @('https://dl.google.com/android/repository/platform-tools-latest-windows.zip') (Join-Path $Tools 'platform-tools-package') {param($d) Test-Path (Join-Path $d 'platform-tools/adb.exe')} 'platform-tools.zip'
 return $local
}
function TestSdk($sdk){
 if(!$sdk){return $false}
 foreach($file in @('platforms/android-36/android.jar','build-tools/36.0.0/aapt2.exe','build-tools/36.0.0/d8.bat','platform-tools/adb.exe')){
  if(!(Test-Path (Join-Path $sdk $file))){return $false}
 }
 return $true
}
function SetupBuildTools {
 $javaHome=$null
 $javaCommand=Get-Command java.exe -ErrorAction SilentlyContinue
 $javaPath=if($javaCommand){Split-Path (Split-Path $javaCommand.Source -Parent) -Parent}
 foreach($candidate in @($env:JAVA_HOME,$javaPath,(Join-Path $Tools 'jdk'),(Join-Path $env:ProgramFiles 'Eclipse Adoptium'),(Join-Path $env:ProgramFiles 'Microsoft'),(Join-Path $env:ProgramFiles 'Java'),(Join-Path $env:ProgramFiles 'Android/Android Studio/jbr'))){
  $javaHome=FindJava $candidate
  if($javaHome){break}
 }
 if(!$javaHome){
  FetchZip @('https://aka.ms/download-jdk/microsoft-jdk-17-windows-x64.zip','https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jdk/hotspot/normal/eclipse') (Join-Path $Tools 'jdk') {param($d) [bool](FindJava $d)} 'jdk17.zip'
  $javaHome=FindJava (Join-Path $Tools 'jdk')
 }
 $env:JAVA_HOME=$javaHome
 $env:Path=(Join-Path $javaHome 'bin')+';'+$env:Path
 Write-Host "Java: $javaHome"
 $sdk=$null
 $localSdk=Join-Path $Tools 'AndroidSDK'
 foreach($candidate in @($env:ANDROID_HOME,$env:ANDROID_SDK_ROOT,(Join-Path $env:LOCALAPPDATA 'Android/Sdk'),$localSdk)){
  if(TestSdk $candidate){$sdk=$candidate;break}
 }
 if(!$sdk){
  if($Offline){throw 'Offline build requires Android SDK platform 36, build-tools 36.0.0 and platform-tools already installed.'}
  $sdk=$localSdk
  New-Item -ItemType Directory -Force $sdk | Out-Null
  $manager=Join-Path $sdk 'cmdline-tools/latest/bin/sdkmanager.bat'
  if(!(Test-Path $manager)){
   FetchZip @('https://dl.google.com/android/repository/commandlinetools-win-15859902_latest.zip') (Join-Path $Tools 'cmdline-package') {param($d) Test-Path (Join-Path $d 'cmdline-tools/bin/sdkmanager.bat')} 'android-commandline-tools.zip'
   $latest=Join-Path $sdk 'cmdline-tools/latest'
   if(Test-Path $latest){Remove-Item -LiteralPath $latest -Recurse -Force}
   New-Item -ItemType Directory -Force (Split-Path $latest -Parent) | Out-Null
   Copy-Item (Join-Path $Tools 'cmdline-package/cmdline-tools') $latest -Recurse
  }
  Write-Host 'Android SDK licenses must be accepted to install the build tools.'
  try {RunChecked $manager @("--sdk_root=$sdk",'--licenses') | Out-Host
   for($i=1;$i -le 3;$i++){
    try {RunChecked $manager @("--sdk_root=$sdk",'platform-tools','platforms;android-36','build-tools;36.0.0') | Out-Host; if(!(TestSdk $sdk)){throw 'SDK packages incomplete'};break}
    catch {if($i -eq 3){throw};Write-Warning "SDK install attempt $i failed; retrying.";Start-Sleep -Seconds (2*$i)}
   }
  }catch{throw "Android SDK setup failed. Accept licenses and check access to dl.google.com, or install the required packages using Android Studio and set ANDROID_HOME. $($_.Exception.Message)"}
 }
 $env:ANDROID_HOME=$sdk;$env:ANDROID_SDK_ROOT=$sdk
 Write-Host "Android SDK: $sdk"
 if(!$env:GRADLE_USER_HOME){$env:GRADLE_USER_HOME=Join-Path $Tools 'gradle-cache'}
 $gradle=Join-Path $Tools 'gradle/gradle-9.1.0/bin/gradle.bat'
 if($env:VPET_GRADLE){if(!(Test-Path $env:VPET_GRADLE)){throw 'VPET_GRADLE does not point to an existing Gradle executable.'};return $env:VPET_GRADLE}
 FetchZip @('https://services.gradle.org/distributions/gradle-9.1.0-bin.zip','https://downloads.gradle.org/distributions/gradle-9.1.0-bin.zip') (Join-Path $Tools 'gradle') {param($d) Test-Path (Join-Path $d 'gradle-9.1.0/bin/gradle.bat')} 'gradle-9.1.0-bin.zip'
 return $gradle
}
