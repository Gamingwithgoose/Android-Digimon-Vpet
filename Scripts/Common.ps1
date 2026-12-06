$ErrorActionPreference='Stop'
$Root=Split-Path -Parent $PSScriptRoot
$Tools=Join-Path $Root 'Tools'
New-Item -ItemType Directory -Force $Tools | Out-Null
function FetchZip($Url,$Dest) {
 if(Test-Path $Dest){return}
 $zip=Join-Path $Tools ([guid]::NewGuid().ToString()+'.zip')
 $temp=$Dest+'.partial'
 if(Test-Path $temp){Remove-Item $temp -Recurse -Force}
 try {
  Write-Host "Downloading $Url"
  Invoke-WebRequest -UseBasicParsing $Url -OutFile $zip
  Expand-Archive -LiteralPath $zip -DestinationPath $temp -Force
  Move-Item $temp $Dest
 } finally {if(Test-Path $zip){Remove-Item $zip -Force}}
}
function RunChecked($Exe,[string[]]$ArgsList) {
 & $Exe @ArgsList
 if($LASTEXITCODE -ne 0){throw "$Exe failed (exit $LASTEXITCODE)"}
}
function GetAdb {
 $local=Join-Path $Tools 'platform-tools-package/platform-tools/adb.exe'
 if(Test-Path $local){return $local}
 foreach($sdk in @($env:ANDROID_HOME,$env:ANDROID_SDK_ROOT)){
  if($sdk){$a=Join-Path $sdk 'platform-tools/adb.exe';if(Test-Path $a){return $a}}
 }
 FetchZip 'https://dl.google.com/android/repository/platform-tools-latest-windows.zip' (Join-Path $Tools 'platform-tools-package')
 if(!(Test-Path $local)){throw 'ADB download incomplete'}
 return $local
}
function SetupBuildTools {
 if(!$env:JAVA_HOME -or !(Test-Path (Join-Path $env:JAVA_HOME 'bin/java.exe'))){
  FetchZip 'https://aka.ms/download-jdk/microsoft-jdk-17-windows-x64.zip' (Join-Path $Tools 'jdk')
  $java=Get-ChildItem (Join-Path $Tools 'jdk') -Filter java.exe -Recurse | Where-Object {$_.Directory.Name -eq 'bin'} | Select-Object -First 1
  if(!$java){throw 'JDK not found'}
  $env:JAVA_HOME=$java.Directory.Parent.FullName
 }
 $env:Path=(Join-Path $env:JAVA_HOME 'bin')+';'+$env:Path
 $sdk=$env:ANDROID_HOME
 if(!$sdk -or !(Test-Path (Join-Path $sdk 'platforms/android-36/android.jar')) -or !(Test-Path (Join-Path $sdk 'build-tools/36.0.0/aapt2.exe'))){
  $sdk=Join-Path $Tools 'AndroidSDK'
  New-Item -ItemType Directory -Force $sdk | Out-Null
  if(!(Test-Path (Join-Path $sdk 'cmdline-tools/latest/bin/sdkmanager.bat'))){
   FetchZip 'https://dl.google.com/android/repository/commandlinetools-win-15859902_latest.zip' (Join-Path $Tools 'cmdline-package')
   New-Item -ItemType Directory -Force (Join-Path $sdk 'cmdline-tools') | Out-Null
   Copy-Item (Join-Path $Tools 'cmdline-package/cmdline-tools') (Join-Path $sdk 'cmdline-tools/latest') -Recurse
  }
  $manager=Join-Path $sdk 'cmdline-tools/latest/bin/sdkmanager.bat'
  Write-Host 'Android SDK licenses must be accepted to install the build tools.'
  RunChecked $manager @("--sdk_root=$sdk",'--licenses')
  RunChecked $manager @("--sdk_root=$sdk",'platform-tools','platforms;android-36','build-tools;36.0.0')
 }
 $env:ANDROID_HOME=$sdk;$env:ANDROID_SDK_ROOT=$sdk
 if(!$env:GRADLE_USER_HOME){$env:GRADLE_USER_HOME=Join-Path $Tools 'gradle-cache'}
 $gradle=Join-Path $Tools 'gradle/gradle-9.1.0/bin/gradle.bat'
 if($env:VPET_GRADLE -and (Test-Path $env:VPET_GRADLE)){return $env:VPET_GRADLE}
 FetchZip 'https://services.gradle.org/distributions/gradle-9.1.0-bin.zip' (Join-Path $Tools 'gradle')
 return $gradle
}
