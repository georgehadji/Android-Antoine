; electron-builder includes this file in the NSIS installer automatically.
; Every install copies the installer (about 145 MB) into electron-updater's cache, as
; $LOCALAPPDATA\${APP_INSTALLER_STORE_FILE}. On a real uninstall, remove that cache.
; An update also runs the old version's uninstaller, and then the cache must stay.
!macro customUnInstall
  ${ifNot} ${isUpdated}
    Push $R0
    ; the installer writes the cache as the current user even for an all-users install
    ${if} $installMode == "all"
      SetShellVarContext current
    ${endIf}
    ${GetParent} "$LOCALAPPDATA\${APP_INSTALLER_STORE_FILE}" $R0
    RMDir /r "$R0"
    ${if} $installMode == "all"
      SetShellVarContext all
    ${endIf}
    Pop $R0
  ${endIf}
!macroend
