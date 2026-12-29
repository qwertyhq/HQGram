#define Name "HQGram Desktop"
#define VersionString "7.6.0"
#define Repo "https://github.com/qwertyhq/HQGram"
#define ReleasePath "..\..\out\Release"

[Setup]
AppId={{839D2624-7558-4603-A457-3AA69A5407D5}
AppName={#Name}
AppVersion={#VersionString} ({#HQBuild})
AppPublisher=HQGram
AppPublisherURL={#Repo}
AppSupportURL={#Repo}
AppUpdatesURL={#Repo}
VersionInfoVersion={#VersionString}.0
VersionInfoTextVersion=HQGram {#VersionString} ({#HQBuild})
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0
DefaultDirName={userappdata}\{#Name}
DefaultGroupName={#Name}
DisableProgramGroupPage=yes
CloseApplications=no
RestartApplications=no
SetupMutex=HQGramDesktopSetup
OutputDir=..\..\out
OutputBaseFilename=HQGram-{#VersionString}-{#HQBuild}-windows-x64-setup
SetupIconFile=..\Resources\art\icon256.ico
UninstallDisplayIcon={app}\HQGram.exe
Compression=lzma
SolidCompression=yes
WizardStyle=modern

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"
Name: "ru"; MessagesFile: "compiler:Languages\Russian.isl"

[Tasks]
Name: "desktopicon"; Description: "{cm:CreateDesktopIcon}"; GroupDescription: "{cm:AdditionalIcons}"; Flags: unchecked

[Files]
Source: "{#ReleasePath}\HQGram.exe"; DestDir: "{app}"; Flags: ignoreversion
Source: "{#ReleasePath}\modules\x64\TelegramWidgetHelper.exe"; DestDir: "{app}\modules\x64"; Flags: ignoreversion
Source: "{#ReleasePath}\modules\x64\d3d\d3dcompiler_47.dll"; DestDir: "{app}\modules\x64\d3d"; Flags: ignoreversion

[Icons]
Name: "{group}\HQGram"; Filename: "{app}\HQGram.exe"
Name: "{userdesktop}\HQGram"; Filename: "{app}\HQGram.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\HQGram.exe"; Description: "{cm:LaunchProgram,HQGram}"; Flags: nowait postinstall skipifsilent

[Registry]
Root: HKCU; Subkey: "Software\HQGram\Desktop"; ValueType: dword; ValueName: "Build"; ValueData: "{#HQBuild}"; Flags: uninsdeletevalue

[CustomMessages]
english.NewerInstalled=A newer HQGram build is already installed.
ru.NewerInstalled=Уже установлена более новая сборка HQGram.
english.UpdateDirectory=This copy of HQGram was not installed in the registered folder. Open the release page to install it manually.
ru.UpdateDirectory=Эта копия HQGram находится вне зарегистрированной папки установки. Откройте страницу релиза для ручной установки.
english.UpdateBusy=HQGram is still running or its files are unavailable. Close all copies from this folder and try again.
ru.UpdateBusy=HQGram ещё работает или его файлы недоступны. Закройте все копии из этой папки и повторите обновление.
english.CloseRunning=HQGram is running. Close it and continue?%n%nAn active call or file transfer will be interrupted.
ru.CloseRunning=HQGram сейчас запущен. Закрыть его и продолжить?%n%nЗвонок или передача файлов прервутся.
english.CloseFailed=HQGram is still running. Quit it from the icon near the clock and run the installation again.
ru.CloseFailed=HQGram ещё работает. Выйдите из него через значок возле часов и запустите установку ещё раз.
english.UpdateBackup=Could not save the previous version. The update was cancelled.
ru.UpdateBackup=Не удалось сохранить прежнюю версию. Обновление отменено.
english.UpdateStart=Could not start the new version. Restoring the previous version.
ru.UpdateStart=Не удалось запустить новую версию. Возвращаем прежнюю версию.
english.UpdateRestore=Could not restore every file of the previous version. The saved files remain in %1.
ru.UpdateRestore=Не удалось вернуть все файлы прежней версии. Сохранённые файлы остались в %1.

[Code]
const
  UninstallKey = 'Software\Microsoft\Windows\CurrentVersion\Uninstall\{839D2624-7558-4603-A457-3AA69A5407D5}_is1';

var
  AutomaticUpdate: Boolean;
  ParentExited: Boolean;
  ParentProcess: LongWord;
  ParentProcessId: Integer;
  RestartAllowed: Boolean;
  CancelHandle: LongWord;
  BackupReady: Boolean;
  BackupCreated: Boolean;
  UpdateSucceeded: Boolean;
  InstallationStarted: Boolean;
  PreviousBuild: Cardinal;
  PreviousVersion: String;
  UpdateWorkDir: String;
  BackupDirectory: String;
  ManagedFiles: TArrayOfString;

function OpenProcess(Access: Cardinal; Inherit: Boolean; ProcessId: Cardinal): LongWord;
external 'OpenProcess@kernel32.dll stdcall';
function WaitForSingleObject(Handle: LongWord; Milliseconds: Cardinal): Cardinal;
external 'WaitForSingleObject@kernel32.dll stdcall';
function CloseHandle(Handle: LongWord): Boolean;
external 'CloseHandle@kernel32.dll stdcall';
function OpenEvent(Access: Cardinal; Inherit: Boolean; Name: String): LongWord;
external 'OpenEventW@kernel32.dll stdcall';
function SetEvent(Handle: LongWord): Boolean;
external 'SetEvent@kernel32.dll stdcall';
function CreateFile(Name: String; Access, Share: Cardinal; Security: LongWord;
  Creation, Flags: Cardinal; Template: LongWord): LongWord;
external 'CreateFileW@kernel32.dll stdcall';
function QueryFullProcessImageName(Process: LongWord; Flags: Cardinal;
  Buffer: String; var Size: Cardinal): Boolean;
external 'QueryFullProcessImageNameW@kernel32.dll stdcall';

function SameDirectory(const First, Second: String): Boolean;
begin
  Result := (First <> '') and (Second <> '') and
    (CompareText(RemoveBackslashUnlessRoot(ExpandFileName(First)),
      RemoveBackslashUnlessRoot(ExpandFileName(Second))) = 0);
end;

function RegisteredUpdateDirectory: Boolean;
var
  Installed, Uninstaller: String;
begin
  Result := False;
  if not RegQueryStringValue(HKCU64, UninstallKey, 'InstallLocation', Installed) or
    not RegQueryStringValue(HKCU64, UninstallKey, 'UninstallString', Uninstaller) then
    Exit;
  Uninstaller := RemoveQuotes(Uninstaller);
  Result := SameDirectory(Installed, ExpandConstant('{app}')) and
    SameDirectory(ExtractFileDir(Uninstaller), Installed) and
    (CompareText(Copy(ExtractFileName(Uninstaller), 1, 5), 'unins') = 0) and
    (CompareText(ExtractFileExt(Uninstaller), '.exe') = 0) and
    FileExists(Uninstaller);
end;

function SignalReady: Boolean;
var
  Name: String;
  Handle: LongWord;
begin
  Result := False;
  Name := ExpandConstant('{param:HQCANCEL|}');
  if Pos('Local\HQGramCancel-', Name) <> 1 then
    Exit;
  CancelHandle := OpenEvent($00100000, False, Name);
  if CancelHandle = 0 then
    Exit;
  Name := ExpandConstant('{param:HQREADY|}');
  if Pos('Local\HQGramUpdate-', Name) <> 1 then
    Exit;
  Handle := OpenEvent($0002, False, Name);
  if Handle = 0 then
    Exit;
  Result := SetEvent(Handle);
  if not CloseHandle(Handle) then
    Result := False;
end;

function OpenParentProcess: Boolean;
var
  Image: String;
  Size: Cardinal;
begin
  Result := False;
  ParentProcessId := StrToIntDef(ExpandConstant('{param:HQWAITPID|0}'), 0);
  if ParentProcessId <= 0 then
    Exit;
  ParentProcess := OpenProcess($00101000, False, ParentProcessId);
  if ParentProcess = 0 then
    Exit;
  Size := 32768;
  Image := StringOfChar(#0, Size);
  if not QueryFullProcessImageName(ParentProcess, 0, Image, Size) then
    Exit;
  SetLength(Image, Size);
  Result := CompareText(Image, ExpandConstant('{app}\HQGram.exe')) = 0;
end;

function WaitForHQGram: Boolean;
var
  Attempt: Integer;
begin
  Result := False;
  for Attempt := 1 to 1200 do begin
    if WaitForSingleObject(CancelHandle, 0) = 0 then
      Exit;
    if WaitForSingleObject(ParentProcess, 100) = 0 then begin
      ParentExited := True;
      Result := True;
      Exit;
    end;
  end;
end;

function RunningCopy(IgnoredProcess: Integer): Boolean;
var
  Locator, Service, Processes, Process: Variant;
  Index: Integer;
begin
  Result := True;
  try
    Locator := CreateOleObject('WbemScripting.SWbemLocator');
    Service := Locator.ConnectServer('', 'root\CIMV2');
    Processes := Service.ExecQuery('SELECT ProcessId, ExecutablePath FROM Win32_Process WHERE Name = ''HQGram.exe''');
    for Index := 0 to Processes.Count - 1 do begin
      Process := Processes.ItemIndex(Index);
      if Process.ProcessId <> IgnoredProcess then begin
        if VarIsNull(Process.ExecutablePath) then
          Exit;
        if CompareText(Process.ExecutablePath, ExpandConstant('{app}\HQGram.exe')) = 0 then
          Exit;
      end;
    end;
    Result := False;
  except
    Log('Could not inspect running HQGram copies.');
  end;
end;

function FilesAvailable: Boolean;
var
  Index: Integer;
  Handle: LongWord;
begin
  Result := False;
  for Index := 0 to GetArrayLength(ManagedFiles) - 1 do begin
    if not AutomaticUpdate and
      not FileExists(ExpandConstant('{app}\') + ManagedFiles[Index]) then
      Continue;
    Handle := CreateFile(ExpandConstant('{app}\') + ManagedFiles[Index],
      $40000000, 0, 0, 3, 0, 0);
    if Handle = $FFFFFFFF then
      Exit;
    if not CloseHandle(Handle) then
      Exit;
  end;
  Result := True;
end;

// Command lines of the copies started from the installation folder.
function RunningCommands: TArrayOfString;
var
  Locator, Service, Processes, Process: Variant;
  Index: Integer;
begin
  SetArrayLength(Result, 0);
  try
    Locator := CreateOleObject('WbemScripting.SWbemLocator');
    Service := Locator.ConnectServer('', 'root\CIMV2');
    Processes := Service.ExecQuery('SELECT ExecutablePath, CommandLine FROM Win32_Process WHERE Name = ''HQGram.exe''');
    for Index := 0 to Processes.Count - 1 do begin
      Process := Processes.ItemIndex(Index);
      if VarIsNull(Process.ExecutablePath) or VarIsNull(Process.CommandLine) then
        Continue;
      if CompareText(Process.ExecutablePath, ExpandConstant('{app}\HQGram.exe')) <> 0 then
        Continue;
      SetArrayLength(Result, GetArrayLength(Result) + 1);
      Result[GetArrayLength(Result) - 1] := Process.CommandLine;
    end;
  except
    Log('Could not inspect running HQGram copies.');
  end;
end;

function QuotedArgument(Value: String): String;
begin
  if (Length(Value) > 0) and (Value[Length(Value)] = '\') then
    Value := Value + '\';
  Result := '"' + Value + '"';
end;

// The quit command reaches only the copy with the same data folder.
function QuitParameters(CommandLine: String): String;
var
  Index: Integer;
begin
  Result := '-quit';
  Index := Pos('-workdir ', CommandLine);
  if Index = 0 then
    Exit;
  CommandLine := Trim(Copy(CommandLine, Index + 9, Length(CommandLine)));
  if Copy(CommandLine, 1, 1) = '"' then begin
    Delete(CommandLine, 1, 1);
    Index := Pos('"', CommandLine);
  end else
    Index := Pos(' ', CommandLine);
  if Index > 0 then
    CommandLine := Copy(CommandLine, 1, Index - 1);
  while Copy(CommandLine, Length(CommandLine) - 1, 2) = '\\' do
    Delete(CommandLine, Length(CommandLine), 1);
  if CommandLine <> '' then
    Result := Result + ' -workdir ' + QuotedArgument(CommandLine);
end;

// Asks once, then lets HQGram save its data and quit by itself.
function CloseHQGram: Boolean;
var
  Commands: TArrayOfString;
  Index, Attempt, ResultCode: Integer;
begin
  Commands := RunningCommands;
  Result := GetArrayLength(Commands) = 0;
  if Result then
    Exit;
  if SuppressibleMsgBox(CustomMessage('CloseRunning'), mbConfirmation, MB_OKCANCEL, IDOK) <> IDOK then
    Exit;
  for Index := 0 to GetArrayLength(Commands) - 1 do begin
    if not Exec(ExpandConstant('{app}\HQGram.exe'), QuitParameters(Commands[Index]),
      ExpandConstant('{app}'), SW_HIDE, ewNoWait, ResultCode) then
      Log('Could not ask HQGram to quit.');
  end;
  for Attempt := 1 to 60 do begin
    Sleep(250);
    if (GetArrayLength(RunningCommands) = 0) and FilesAvailable then begin
      Result := True;
      Exit;
    end;
  end;
end;

function BackupInstalledFiles: Boolean;
var
  Index: Integer;
  Target: String;
begin
  Result := False;
  BackupDirectory := ExpandConstant('{app}\.hqgram-previous-') +
    ExpandConstant('{param:HQWAITPID|0}');
  if not CreateDir(BackupDirectory) then
    Exit;
  BackupCreated := True;
  for Index := 0 to GetArrayLength(ManagedFiles) - 1 do begin
    Target := BackupDirectory + '\' + ManagedFiles[Index];
    if not ForceDirectories(ExtractFileDir(Target)) or
      not FileCopy(ExpandConstant('{app}\') + ManagedFiles[Index], Target, True) then
      Exit;
  end;
  BackupReady := True;
  Result := True;
end;

function RestoreInstalledFiles: Boolean;
var
  Index: Integer;
begin
  Result := True;
  if not InstallationStarted then
    Exit;
  for Index := 0 to GetArrayLength(ManagedFiles) - 1 do begin
    if not FileCopy(BackupDirectory + '\' + ManagedFiles[Index],
      ExpandConstant('{app}\') + ManagedFiles[Index], False) then
      Result := False;
  end;
  if Result then begin
    if not RegWriteDWordValue(HKCU, 'Software\HQGram\Desktop', 'Build', PreviousBuild) then
      Log('Could not restore the HQGram build registry value.');
    if not RegWriteStringValue(HKCU64, UninstallKey, 'DisplayVersion', PreviousVersion) then
      Log('Could not restore the HQGram display version.');
  end;
end;

function StartHQGram: Boolean;
var
  ResultCode: Integer;
  Parameters: String;
begin
  Parameters := '-workdir ' + QuotedArgument(UpdateWorkDir);
  if ExpandConstant('{param:HQMANY|0}') = '1' then
    Parameters := '-many ' + Parameters;
  Result := Exec(ExpandConstant('{app}\HQGram.exe'),
    Parameters,
    ExpandConstant('{app}'), SW_SHOWNORMAL, ewWaitUntilIdle, ResultCode);
end;

function InitializeSetup: Boolean;
begin
  AutomaticUpdate := ExpandConstant('{param:HQRESTART|0}') = '1';
  UpdateWorkDir := ExpandConstant('{param:HQWORKDIR|}');
  SetArrayLength(ManagedFiles, 3);
  ManagedFiles[0] := 'HQGram.exe';
  ManagedFiles[1] := 'modules\x64\TelegramWidgetHelper.exe';
  ManagedFiles[2] := 'modules\x64\d3d\d3dcompiler_47.dll';
  Result := True;
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  Installed: Cardinal;
begin
  Result := '';
  Installed := 0;
  if RegQueryDWordValue(HKCU, 'Software\HQGram\Desktop', 'Build', Installed)
    and (Installed > {#HQBuild}) then begin
    Result := CustomMessage('NewerInstalled');
    Exit;
  end;
  if not AutomaticUpdate then begin
    if not CloseHQGram then
      Result := CustomMessage('CloseFailed');
    Exit;
  end;
  if not RegisteredUpdateDirectory or not DirExists(UpdateWorkDir) or
    (Pos('"', UpdateWorkDir) <> 0) then begin
    Result := CustomMessage('UpdateDirectory');
    Exit;
  end;
  if not OpenParentProcess then begin
    Result := CustomMessage('UpdateBusy');
    Exit;
  end;
  if RunningCopy(ParentProcessId) then begin
    Result := CustomMessage('UpdateBusy');
    Exit;
  end;
  if not SignalReady then begin
    Result := CustomMessage('UpdateBusy');
    Exit;
  end;
  if not WaitForHQGram then begin
    Result := CustomMessage('UpdateBusy');
    Exit;
  end;
  RestartAllowed := not RunningCopy(0);
  if not RestartAllowed or not FilesAvailable then begin
    Result := CustomMessage('UpdateBusy');
    Exit;
  end;
  PreviousBuild := Installed;
  if not RegQueryStringValue(HKCU64, UninstallKey, 'DisplayVersion', PreviousVersion) then
    PreviousVersion := '';
  if not BackupInstalledFiles then
    Result := CustomMessage('UpdateBackup');
end;

procedure CurStepChanged(CurStep: TSetupStep);
begin
  if not AutomaticUpdate then
    Exit;
  if CurStep = ssInstall then
    InstallationStarted := True;
  if CurStep = ssPostInstall then begin
    if not StartHQGram then
      RaiseException(CustomMessage('UpdateStart'));
    UpdateSucceeded := True;
  end;
end;

procedure RemoveBackup;
begin
  if BackupCreated and not DelTree(BackupDirectory, True, True, True) then
    Log('Could not remove the previous HQGram files.');
end;

procedure DeinitializeSetup;
begin
  if ParentProcess <> 0 then begin
    if not CloseHandle(ParentProcess) then
      Log('Could not close the HQGram process handle.');
    ParentProcess := 0;
  end;
  if CancelHandle <> 0 then begin
    if not CloseHandle(CancelHandle) then
      Log('Could not close the HQGram cancellation handle.');
    CancelHandle := 0;
  end;
  if not AutomaticUpdate then
    Exit;
  if UpdateSucceeded then begin
    RemoveBackup;
    Exit;
  end;
  if not ParentExited or not RestartAllowed or RunningCopy(0) then
    Exit;
  if BackupReady then begin
    if not RestoreInstalledFiles then begin
      Log(FmtMessage(CustomMessage('UpdateRestore'), [BackupDirectory]));
      Exit;
    end;
  end;
  if StartHQGram then
    RemoveBackup
  else
    Log('Could not restart the previous HQGram version.');
end;
