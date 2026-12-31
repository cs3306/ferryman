; 安装包：装在自己的用户目录，不用管理员。由 setup.sh 调用，传进来 APP（程序目录）、OUT、VERSION
Unicode true
ManifestDPIAware true
ManifestSupportedOS all
RequestExecutionLevel user
SetCompressor /SOLID lzma
SetCompressorDictSize 64

!include MUI2.nsh
!include LogicLib.nsh
!include WinVer.nsh
!include FileFunc.nsh
!include x64.nsh
!include Win\COM.nsh
!include Win\Propkey.nsh

!define NAME FreeFerry
!define UNINSTALL "Software\Microsoft\Windows\CurrentVersion\Uninstall\${NAME}"
!define RUN "Software\Microsoft\Windows\CurrentVersion\Run"
!define LINK "${NAME}.Link"
!define ICON "$INSTDIR\app\${NAME}.ico"

Name "${NAME}"
OutFile "${OUT}"
InstallDir "$LOCALAPPDATA\Programs\${NAME}"
BrandingText " "
ShowInstDetails nevershow
ShowUninstDetails nevershow
VIProductVersion "${VERSION}.0"

!define MUI_ICON icon.ico
!define MUI_UNICON icon.ico
!define MUI_WELCOMEFINISHPAGE_BITMAP side.bmp
!define MUI_WELCOMEFINISHPAGE_BITMAP_STRETCH AspectFitHeight
!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TITLE "安装 ${NAME}"
!define MUI_WELCOMEPAGE_TEXT "填入订阅链接，点一下就能连接。$\r$\n$\r$\n只为当前用户安装，不需要管理员权限。"
!define MUI_FINISHPAGE_TITLE "安装完成"
!define MUI_FINISHPAGE_TEXT "关闭窗口后，${NAME} 会留在任务栏右侧继续运行。"
!define MUI_FINISHPAGE_RUN "$INSTDIR\${NAME}.exe"
!define MUI_FINISHPAGE_RUN_TEXT "打开 ${NAME}"
!define MUI_FINISHPAGE_SHOWREADME
!define MUI_FINISHPAGE_SHOWREADME_TEXT "创建桌面快捷方式"
!define MUI_FINISHPAGE_SHOWREADME_FUNCTION shortcut
!insertmacro MUI_PAGE_WELCOME
!insertmacro MUI_PAGE_INSTFILES
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE SimpChinese
; 默认是宋体
SetFont /LANG=2052 "Microsoft YaHei UI" 9
VIAddVersionKey /LANG=2052 ProductName "${NAME}"
VIAddVersionKey /LANG=2052 FileDescription "${NAME} 安装程序"
VIAddVersionKey /LANG=2052 FileVersion "${VERSION}"
VIAddVersionKey /LANG=2052 ProductVersion "${VERSION}"
VIAddVersionKey /LANG=2052 LegalCopyright "GPL-3.0"

; 请正在运行的那一份退出，它会先把系统代理还原。等到程序文件不再被占用为止，$0 大于 80 是没等到
!macro quit un
Function ${un}quit
  StrCpy $0 0
  IfFileExists "$INSTDIR\${NAME}.exe" 0 done
  ExecWait '"$INSTDIR\${NAME}.exe" --quit'
  ${Do}
    ClearErrors
    FileOpen $1 "$INSTDIR\${NAME}.exe" a
    FileOpen $2 "$INSTDIR\freeferry-core.exe" a
    ${IfNot} ${Errors}
      FileClose $1
      FileClose $2
      Goto done
    ${EndIf}
    FileClose $1
    FileClose $2
    Sleep 250
    IntOp $0 $0 + 1
    ; 十秒还没退，直接结束界面，内核发现界面没了会自己还原代理再退出
    ${If} $0 = 40
      nsExec::Exec '"$SYSDIR\taskkill.exe" /F /IM ${NAME}.exe'
    ${EndIf}
  ${LoopUntil} $0 > 80
  done:
FunctionEnd
!macroend
!insertmacro quit ""
!insertmacro quit "un."

; 网页上的「一键导入」。已经归别的软件的不抢，在 Windows 的「默认应用」里可以改
!macro schemes do
  !insertmacro ${do} freeferry
  !insertmacro ${do} clash
  !insertmacro ${do} clashmeta
  !insertmacro ${do} mihomo
  !insertmacro ${do} sing-box
  !insertmacro ${do} hiddify
  !insertmacro ${do} v2rayng
  !insertmacro ${do} sub
  !insertmacro ${do} vless
  !insertmacro ${do} vmess
  !insertmacro ${do} trojan
  !insertmacro ${do} ss
  !insertmacro ${do} ssr
  !insertmacro ${do} hysteria2
  !insertmacro ${do} hy2
  !insertmacro ${do} tuic
  !insertmacro ${do} anytls
!macroend
!macro claim scheme
  WriteRegStr HKCU "Software\${NAME}\Capabilities\URLAssociations" "${scheme}" "${LINK}"
  ReadRegStr $0 HKCR "${scheme}\shell\open\command" ""
  ${If} $0 == ""
    WriteRegStr HKCU "Software\Classes\${scheme}" "" "URL:${NAME}"
    WriteRegStr HKCU "Software\Classes\${scheme}" "URL Protocol" ""
    WriteRegStr HKCU "Software\Classes\${scheme}\shell\open\command" "" '"$INSTDIR\${NAME}.exe" "%1"'
  ${EndIf}
!macroend
!macro release scheme
  ReadRegStr $0 HKCU "Software\Classes\${scheme}\shell\open\command" ""
  ${If} $0 == '"$INSTDIR\${NAME}.exe" "%1"'
    DeleteRegKey HKCU "Software\Classes\${scheme}"
  ${EndIf}
!macroend

; 快捷方式带上应用身份（跟程序里 WinKit.introduce 的一样），通知和任务栏才写 FreeFerry
!macro shortcut path
  CreateShortCut "${path}" "$INSTDIR\${NAME}.exe" "" "${ICON}"
  !insertmacro ComHlpr_CreateInProcInstance ${CLSID_ShellLink} ${IID_IShellLink} r0 ""
  ${If} $0 P<> 0
    ${IUnknown::QueryInterface} $0 '("${IID_IPersistFile}",.r1)'
    ${IPersistFile::Load} $1 '("${path}",${STGM_READWRITE})'
    ${IUnknown::QueryInterface} $0 '("${IID_IPropertyStore}",.r2)'
    ${If} $2 P<> 0
      System::Call '*${SYSSTRUCT_PROPERTYKEY}(${PKEY_AppUserModel_ID})p.r3'
      System::Call '*(&w32 "${NAME}")p.r4'
      System::Call '*${SYSSTRUCT_PROPVARIANT}(${VT_LPWSTR},,p r4)p.r5'
      ${IPropertyStore::SetValue} $2 '($3,$5)'
      ${IPropertyStore::Commit} $2 ""
      ${IUnknown::Release} $2 ""
      ${IPersistFile::Save} $1 '("${path}",1)'
      System::Free $3
      System::Free $4
      System::Free $5
    ${EndIf}
    ${IUnknown::Release} $1 ""
    ${IUnknown::Release} $0 ""
  ${EndIf}
!macroend

Function .onInit
  ${IfNot} ${AtLeastWin10}
  ${OrIfNot} ${RunningX64}
    MessageBox MB_ICONSTOP|MB_OK "${NAME} 需要 64 位的 Windows 10 或更新的系统。" /SD IDOK
    Abort
  ${EndIf}
FunctionEnd

; 应用自己升级时，用 /S /THEN 加参数来装，装没装成都按这些参数把应用重新打开
Function reopen
  ${GetParameters} $1
  ClearErrors
  ${GetOptions} $1 "/THEN " $1
  ${IfNot} ${Errors}
    Exec '"$INSTDIR\${NAME}.exe" $1'
  ${EndIf}
FunctionEnd
Function .onInstSuccess
  Call reopen
FunctionEnd
Function .onInstFailed
  Call reopen
FunctionEnd

Section
  again:
  Call quit
  ${If} $0 > 80
    MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "${NAME} 仍在运行，请先退出再继续。" /SD IDCANCEL IDRETRY again
    Abort
  ${EndIf}
  ; 启动程序最先删、最后放：装到一半断电的话，不会留下一个打不开的，再装一次就好
  Delete "$INSTDIR\${NAME}.exe"
  ; 旧版本的文件名带版本号，先清掉再放新的
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\runtime"
  SetOutPath "$INSTDIR"
  File /r /x "${NAME}.exe" "${APP}\*"
  WriteUninstaller "$INSTDIR\uninstall.exe"
  File "${APP}\${NAME}.exe"
  !insertmacro shortcut "$SMPROGRAMS\${NAME}.lnk"
  WriteRegStr HKCU "${UNINSTALL}" DisplayName "${NAME}"
  WriteRegStr HKCU "${UNINSTALL}" DisplayVersion "${VERSION}"
  WriteRegStr HKCU "${UNINSTALL}" DisplayIcon "${ICON}"
  WriteRegStr HKCU "${UNINSTALL}" Publisher "${NAME}"
  WriteRegStr HKCU "${UNINSTALL}" InstallLocation "$INSTDIR"
  WriteRegStr HKCU "${UNINSTALL}" UninstallString '"$INSTDIR\uninstall.exe"'
  WriteRegStr HKCU "${UNINSTALL}" QuietUninstallString '"$INSTDIR\uninstall.exe" /S'
  WriteRegDWORD HKCU "${UNINSTALL}" EstimatedSize ${SIZE}
  WriteRegDWORD HKCU "${UNINSTALL}" NoModify 1
  WriteRegDWORD HKCU "${UNINSTALL}" NoRepair 1
  WriteRegStr HKCU "Software\Classes\${LINK}" "" "${NAME}"
  WriteRegStr HKCU "Software\Classes\${LINK}\DefaultIcon" "" "${ICON}"
  WriteRegStr HKCU "Software\Classes\${LINK}\shell\open\command" "" '"$INSTDIR\${NAME}.exe" "%1"'
  WriteRegStr HKCU "Software\${NAME}\Capabilities" ApplicationName "${NAME}"
  WriteRegStr HKCU "Software\${NAME}\Capabilities" ApplicationDescription "代理客户端"
  !insertmacro schemes claim
  WriteRegStr HKCU "Software\RegisteredApplications" "${NAME}" "Software\${NAME}\Capabilities"
  System::Call 'shell32::SHChangeNotify(i 0x08000000, i 0, p 0, p 0)'
SectionEnd

Function shortcut
  !insertmacro shortcut "$DESKTOP\${NAME}.lnk"
FunctionEnd

Section Uninstall
  Call un.quit
  ; 上次断电之类没来得及还原的，趁程序还在补上
  IfFileExists "$INSTDIR\freeferry-core.exe" 0 +2
  ExecWait '"$INSTDIR\freeferry-core.exe" --restore'
  DeleteRegValue HKCU "${RUN}" "${NAME}"
  DeleteRegValue HKCU "${RUN}Once" "${NAME}"
  !insertmacro schemes release
  DeleteRegValue HKCU "Software\RegisteredApplications" "${NAME}"
  DeleteRegKey HKCU "Software\${NAME}"
  DeleteRegKey HKCU "Software\Classes\${LINK}"
  DeleteRegKey HKCU "${UNINSTALL}"
  Delete "$SMPROGRAMS\${NAME}.lnk"
  Delete "$DESKTOP\${NAME}.lnk"
  RMDir /r "$INSTDIR\app"
  RMDir /r "$INSTDIR\runtime"
  Delete "$INSTDIR\${NAME}.exe"
  Delete "$INSTDIR\freeferry-core.exe"
  Delete "$INSTDIR\uninstall.exe"
  RMDir "$INSTDIR"
  ${If} ${FileExists} "$LOCALAPPDATA\${NAME}\settings.json"
    MessageBox MB_YESNO|MB_ICONQUESTION|MB_DEFBUTTON2 "订阅和设置也一起删除吗？$\r$\n留着的话，重新安装后可以接着用。" /SD IDNO IDNO keep
    RMDir /r "$LOCALAPPDATA\${NAME}"
    keep:
  ${EndIf}
  System::Call 'shell32::SHChangeNotify(i 0x08000000, i 0, p 0, p 0)'
SectionEnd
