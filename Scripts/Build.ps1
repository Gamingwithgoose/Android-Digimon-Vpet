param([ValidateRange(0,3)][int]$Version=0,[ValidateRange(0,3)][int]$Target=0,[string]$FirmwareDir='', [switch]$Offline,[switch]$VerifyOnly)
. "$PSScriptRoot/Common.ps1"
function Choose($Prompt,$Items){
 do {Write-Host $Prompt;for($i=0;$i -lt $Items.Count;$i++){Write-Host ("{0}. {1}" -f ($i+1),$Items[$i])};$a=Read-Host 'Select 1-3'}until($a -match '^[123]$')
 return [int]$a
}
if(!$Version){$Version=Choose 'Which version to create?' @('Version 1','Version 2','Version 3')}
if(!$Target){$Target=Choose 'Which APK to build?' @('Build Android Phone APK','Build WearOS/Android Watch APK','Build Both')}
if(!$FirmwareDir){$FirmwareDir=Join-Path $Root 'Firmware'}
function HashBytes([byte[]]$b){$sha=[Security.Cryptography.SHA256]::Create();try{return ([BitConverter]::ToString($sha.ComputeHash($b))).Replace('-','').ToLower()}finally{$sha.Dispose()}}
$inputs=@{}
$patched=@{}
foreach($v in 1..3){
 $patch=Get-Content (Join-Path $Root "Patches/V$v.json") -Raw | ConvertFrom-Json
 foreach($j in 1..3){
  if(!$inputs.ContainsKey($j)){
   $f=Join-Path $FirmwareDir "V$j.bin"
   if(!(Test-Path $f)){throw "Missing $f. Place your original V1, V2 and V3 dumps in Firmware. See Firmware/README.md."}
   $inputs[$j]=[IO.File]::ReadAllBytes($f)
  }
  $expected=$patch.input_sha256."V$j.bin"
  if((HashBytes $inputs[$j]) -ne $expected){throw "Incorrect original V$j.bin SHA-256. Expected $expected"}
 }
 $stream=New-Object IO.MemoryStream
 try {
  foreach($op in $patch.operations){
   if($null -ne $op.copy){$j=[int]$op.copy[0];$offset=[int]$op.copy[1];$len=[int]$op.copy[2];$stream.Write($inputs[$j],$offset,$len)}
   else {$hex=$op.hex;for($i=0;$i -lt $hex.Length;$i+=2){$stream.WriteByte([Convert]::ToByte($hex.Substring($i,2),16))}}
  }
  $b=$stream.ToArray()
 }finally{$stream.Dispose()}
 if($b.Length -ne $patch.size -or (HashBytes $b) -ne $patch.output_sha256){throw "V$v patch verification failed"}
 $patched[$v]=$b;Write-Host "V$v firmware verified."
}
if($VerifyOnly){return}
$gradle=SetupBuildTools
$work=Join-Path $Root "Work/V$Version"
# Stage a fresh source tree, isolated from checked-in sources.
if(Test-Path $work){Remove-Item $work -Recurse -Force}
New-Item -ItemType Directory -Force (Split-Path $work -Parent)|Out-Null
Copy-Item (Join-Path $Root "Source/V$Version") $work -Recurse
foreach($kind in @('Shared','Watch','Phone')){
 $art=Join-Path $Root "Artwork/$kind/V$Version"
 $flavor=if($kind -eq 'Phone'){'phone'}else{'main'}
 foreach($f in Get-ChildItem $art -Recurse -File){
  $rel=$f.FullName.Substring($art.Length+1)
  $dest=Join-Path $work "src/$flavor/$rel"
  New-Item -ItemType Directory -Force (Split-Path $dest -Parent)|Out-Null
  Copy-Item $f.FullName $dest -Force
 }
}
$asset=Join-Path $work 'src/main/assets';$battle=Join-Path $asset 'battle'
New-Item -ItemType Directory -Force $battle | Out-Null
[IO.File]::WriteAllBytes((Join-Path $asset 'digimon.bin'),$patched[$Version])
foreach($v in 1..3){$b=$patched[$v];[IO.File]::WriteAllBytes((Join-Path $battle ((HashBytes $b)+'.bin')),$b)}
$tasks=@();if($Target -in 1,3){$tasks+='assemblePhoneDebug'};if($Target -in 2,3){$tasks+='assembleWatchDebug'}
try{
 $argsList=@('-p',$work)+$tasks;if($Offline){$argsList=@('--offline')+$argsList}
 RunChecked $gradle $argsList
 foreach($flavor in @('phone','watch')){
  if(($flavor -eq 'phone' -and $Target -eq 2) -or ($flavor -eq 'watch' -and $Target -eq 1)){continue}
  $folder=if($flavor -eq 'phone'){'Phone APK'}else{'Watch APK'}
  $apk=Get-ChildItem (Join-Path $work "build/outputs/apk/$flavor/debug") -Filter *.apk | Select-Object -First 1
  if(!$apk){throw "Missing $flavor APK"}
  $dest=Join-Path $Root "Release/$folder/Digimon-V$Version-$flavor.apk"
  New-Item -ItemType Directory -Force (Split-Path $dest -Parent) | Out-Null
  Copy-Item $apk.FullName $dest -Force
  Write-Host "Built: $dest"
 }
}finally{
 # Remove generated ROMs even after a failed Gradle invocation. Work is ignored.
 foreach($f in Get-ChildItem $asset -Recurse -Filter *.bin -ErrorAction SilentlyContinue){Remove-Item $f.FullName -Force}
}
