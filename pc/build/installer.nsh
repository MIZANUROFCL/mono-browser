; Puts Mono on Windows' list of browsers, for this user only.
!macro customInstall
  WriteRegStr HKCU "Software\Classes\MonoHTML" "" "Mono Document"
  WriteRegStr HKCU "Software\Classes\MonoHTML\DefaultIcon" "" "$INSTDIR\${APP_EXECUTABLE_FILENAME},0"
  WriteRegStr HKCU "Software\Classes\MonoHTML\shell\open\command" "" '"$INSTDIR\${APP_EXECUTABLE_FILENAME}" "%1"'
  WriteRegStr HKCU "Software\Clients\StartMenuInternet\Mono" "" "Mono"
  WriteRegStr HKCU "Software\Clients\StartMenuInternet\Mono\DefaultIcon" "" "$INSTDIR\${APP_EXECUTABLE_FILENAME},0"
  WriteRegStr HKCU "Software\Clients\StartMenuInternet\Mono\shell\open\command" "" '"$INSTDIR\${APP_EXECUTABLE_FILENAME}"'
  WriteRegStr HKCU "Software\Clients\StartMenuInternet\Mono\Capabilities" "ApplicationName" "Mono"
  WriteRegStr HKCU "Software\Clients\StartMenuInternet\Mono\Capabilities" "ApplicationDescription" "A light, monochrome web browser"
  WriteRegStr HKCU "Software\Clients\StartMenuInternet\Mono\Capabilities" "ApplicationIcon" "$INSTDIR\${APP_EXECUTABLE_FILENAME},0"
  WriteRegStr HKCU "Software\Clients\StartMenuInternet\Mono\Capabilities\URLAssociations" "http" "MonoHTML"
  WriteRegStr HKCU "Software\Clients\StartMenuInternet\Mono\Capabilities\URLAssociations" "https" "MonoHTML"
  WriteRegStr HKCU "Software\Clients\StartMenuInternet\Mono\Capabilities\FileAssociations" ".html" "MonoHTML"
  WriteRegStr HKCU "Software\Clients\StartMenuInternet\Mono\Capabilities\FileAssociations" ".htm" "MonoHTML"
  WriteRegStr HKCU "Software\RegisteredApplications" "Mono" "Software\Clients\StartMenuInternet\Mono\Capabilities"
!macroend
!macro customUnInstall
  ${ifNot} ${isUpdated}
    DeleteRegKey HKCU "Software\Classes\MonoHTML"
    DeleteRegKey HKCU "Software\Clients\StartMenuInternet\Mono"
    DeleteRegValue HKCU "Software\RegisteredApplications" "Mono"
  ${endIf}
!macroend
