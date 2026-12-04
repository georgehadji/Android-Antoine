; electron-builder includes this file in the NSIS installer automatically.
; electron-updater keeps a copy of the installer (about 145 MB) in its cache.
; On a real uninstall, remove that cache. On an update, the old version's uninstaller
; also runs, and the cache must stay, so skip it then.
; Known limit (electron-builder 26.18): once the app has updated itself, a later uninstall
; skips this, and also leaves the Start menu shortcut, with or without this macro.
!macro customUnInstall
  ${ifNot} ${isUpdated}
    RMDir /r "$LOCALAPPDATA\antoine-desktop-updater"
  ${endIf}
!macroend
