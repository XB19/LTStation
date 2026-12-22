; L'ancienne version est désinstallée avant la copie de la nouvelle, avec tout son dossier.
; À garder d'une version à l'autre : les journaux, et le pilote Mifare (mwrf32.dll, fourni par le fabricant du lecteur,
; absent des versions publiées sur GitHub).
!macro lctKeep ROOT
  ReadRegStr $R8 ${ROOT} "${INSTALL_REGISTRY_KEY}" InstallLocation
  ${if} $R8 != ""
    ${if} ${FileExists} "$R8\resources\mifare\mwrf32.dll"
      CopyFiles /SILENT "$R8\resources\mifare\mwrf32.dll" "$PLUGINSDIR\mwrf32.dll"
    ${endif}
    ${if} ${FileExists} "$R8\Journaux\*.*"
      CreateDirectory "$PLUGINSDIR\Journaux"
      CopyFiles /SILENT "$R8\Journaux\*.*" "$PLUGINSDIR\Journaux"
    ${endif}
  ${endif}
!macroend

!macro customInit
  InitPluginsDir
  !insertmacro lctKeep HKLM
  !insertmacro lctKeep HKCU
!macroend

!macro customInstall
  ${ifNot} ${FileExists} "$INSTDIR\resources\mifare\mwrf32.dll"
  ${andIf} ${FileExists} "$PLUGINSDIR\mwrf32.dll"
    CreateDirectory "$INSTDIR\resources\mifare"
    CopyFiles /SILENT "$PLUGINSDIR\mwrf32.dll" "$INSTDIR\resources\mifare\mwrf32.dll"
  ${endif}
  ${if} ${FileExists} "$PLUGINSDIR\Journaux\*.*"
    CreateDirectory "$INSTDIR\Journaux"
    CopyFiles /SILENT "$PLUGINSDIR\Journaux\*.*" "$INSTDIR\Journaux"
  ${endif}
!macroend
