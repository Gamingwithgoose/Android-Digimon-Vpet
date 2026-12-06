param([switch]$DiscoverOnly)
. "$PSScriptRoot/Common.ps1"
$adb=GetAdb
Write-Host @'
Wireless debugging setup (Android 11+):
1. Connect the PC and target device to the same Wi-Fi network.
2. Phone: Settings > About phone > tap Build number seven times.
   Watch: Settings > About watch > Software information > tap Software version
   or Build number seven times. Menu names vary by manufacturer.
3. Open Developer options, enable ADB debugging if offered, and enable
   Wireless debugging. Keep the device awake and accept its network prompt.
4. Open Pair device with pairing code. Enter the displayed IP:PAIRING PORT
   and six-digit code when prompted here. The pairing port is not the
   connection port: after pairing, use the IP:PORT on the main debugging page.
5. Turn wireless debugging off when finished.
'@
RunChecked $adb @('start-server')
function Discover {
 $found=@()
 $lines=& $adb devices -l
 foreach($line in $lines){
  if($line -match '^([^ ]+)[ ]+device(?:[ ]|$)'){
   $serial=$Matches[1]
   $model=((& $adb -s $serial shell getprop ro.product.model) -join '').Trim()
   if($LASTEXITCODE -ne 0){continue}
   $features=(& $adb -s $serial shell pm list features) -join "`n"
   if($LASTEXITCODE -ne 0){continue}
   $type=if($features -match 'feature:android.hardware.type.watch'){'Watch'}else{'Phone'}
   $found+=[pscustomobject]@{Serial=$serial;Model=$model;Type=$type}
  }
 }
 return $found
}
function ShowDevices($devices){
 Write-Host 'Authorized devices:'
 for($i=0;$i -lt $devices.Count;$i++){Write-Host ("{0}. {1} - {2} [{3}]" -f ($i+1),$devices[$i].Model,$devices[$i].Type,$devices[$i].Serial)}
}
if($DiscoverOnly){$devices=@(Discover);ShowDevices $devices;return}
while($true){
 $devices=@(Discover);ShowDevices $devices
 Write-Host 'P = pair with code; C = connect by IP:port; R = rescan; Q = quit'
 $choice=Read-Host 'Select a discovered device number or action'
 switch -Regex ($choice){
  '^[Qq]$'{return}
  '^[Pp]$'{
   $endpoint=Read-Host 'IP:pairing port';if($endpoint){& $adb pair $endpoint};continue
  }
  '^[Cc]$'{
   $endpoint=Read-Host 'IP:connection port';if($endpoint){& $adb connect $endpoint};continue
  }
  '^[Rr]$'{continue}
  '^[0-9]+$'{
   $n=0;if(![int]::TryParse($choice,[ref]$n) -or $n -lt 1 -or $n -gt $devices.Count){continue}
   $selected=$devices[$n-1]
   $folder=Join-Path $Root ("Release/"+$selected.Type+" APK")
   $apks=@(Get-ChildItem $folder -Filter *.apk -File | Sort-Object Name)
   if(!$apks.Count){Write-Host "No $($selected.Type) APKs built yet. Run Build.bat first.";continue}
   for($i=0;$i -lt $apks.Count;$i++){Write-Host ("{0}. {1}" -f ($i+1),$apks[$i].Name)}
   $pick=Read-Host 'Select APK number (or Enter to return)'
   $j=0;if(![int]::TryParse($pick,[ref]$j) -or $j -lt 1 -or $j -gt $apks.Count){continue}
   $apk=$apks[$j-1]
   Write-Host "Install $($apk.Name) on $($selected.Model) [$($selected.Serial)]?"
   if((Read-Host 'Type YES to confirm') -cne 'YES'){continue}
   & $adb -s $selected.Serial install -r $apk.FullName
   if($LASTEXITCODE -ne 0){Write-Warning 'Installation failed. No uninstall or data clearing attempted. Check device authorization and signing compatibility.'}else{Write-Host 'Installation successful.'}
   continue
  }
  default {continue}
 }
}
