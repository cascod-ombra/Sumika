; pack.sh supplies SourceFolder, AppVersion, FileVersion and ReleaseName.
[Setup]
AppId=Sumika.Windows
AppName=Sumika
AppPublisher=Sumika
AppVersion={#AppVersion}
VersionInfoVersion={#FileVersion}
VersionInfoProductTextVersion={#AppVersion}
DefaultDirName={localappdata}\Programs\Sumika
UsePreviousAppDir=no
PrivilegesRequired=lowest
SetupArchitecture=x64
ArchitecturesAllowed=x64os
ArchitecturesInstallIn64BitMode=x64os
MinVersion=10.0
SetupIconFile=..\app\assets\icon.ico
UninstallDisplayIcon={app}\Sumika.exe
OutputDir=..\dist
OutputBaseFilename=Sumika-{#ReleaseName}-setup
Compression=lzma2
SolidCompression=yes
DisableStartupPrompt=yes
DisableWelcomePage=yes
DisableDirPage=yes
DisableProgramGroupPage=yes
DisableReadyPage=yes
DisableFinishedPage=yes
CloseApplications=yes
CloseApplicationsFilter=Sumika.exe
; [Run] opens exactly one copy, even on a silent first install.
RestartApplications=no

[InstallDelete]
; Java loads every jar in this folder, including obsolete dependencies.
Type: files; Name: "{app}\host\*.jar"

[Files]
Source: "{#SourceFolder}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{userprograms}\Sumika"; Filename: "{app}\Sumika.exe"; WorkingDir: "{app}"
Name: "{userdesktop}\Sumika"; Filename: "{app}\Sumika.exe"; WorkingDir: "{app}"; Check: WantDesktop

[Run]
Filename: "{app}\Sumika.exe"; WorkingDir: "{app}"; Flags: nowait

[UninstallDelete]
; Only there if an update was cut short.
Type: filesandordirs; Name: "{app}.previous"
Type: filesandordirs; Name: "{app}.unfinished"

[Code]
var
  Stray, Home: String;
  FirstInstall, Repair, Update, Kept, Done: Boolean;

function PublicCopy: Boolean;
var
  Hash: String;
  Info: TFindRec;
begin
  Result := False;
  if not FindFirst(Stray, Info) then exit;
  try
    if (Info.Attributes and FILE_ATTRIBUTE_DIRECTORY <> 0) or
       (Info.SizeHigh <> 0) or (Info.SizeLow <> 42888704) then exit;
  finally
    FindClose(Info);
  end;
  try
    Hash := Lowercase(GetSHA256OfFile(Stray));
    { Sumika/Sumika.exe in Sumika-0.01-alpha-windows.zip }
    Result := Hash = '047be700b156d4b387c2f0110ca7a77d4a9aa2c46bd8408d9763aa523c851bd4';
  except
    Log('Could not check the desktop file. Leaving it alone.');
  end;
end;

{ The version in place is kept beside it until the new one is complete: Setup alone cannot bring back files it replaced. }
function Previous: String;
begin
  Result := Home + '.previous';
end;

{ Only a whole copy is called .previous, also after a power cut: it is made, and deleted, under this name. }
function Unfinished: String;
begin
  Result := Home + '.unfinished';
end;

{ Its Sumika.exe goes first: without it, what cannot be deleted now is never taken for a version to bring back. }
procedure DropPrevious;
begin
  DeleteFile(Previous + '\Sumika.exe');
  if DirExists(Unfinished) then DelTree(Unfinished, True, True, True);
  if RenameFile(Previous, Unfinished) then DelTree(Unfinished, True, True, True);
end;

{ A file in use cannot be written over, but it may never have changed. }
function Same(One, Other: String): Boolean;
begin
  try
    Result := GetSHA256OfFile(One) = GetSHA256OfFile(Other);
  except
    Result := False;
  end;
end;

{ It goes on after a file it cannot copy: bringing back most of them is better than none. }
function CopyTree(Source, Dest: String): Boolean;
var
  Info: TFindRec;
  One: Boolean;
begin
  { Even an empty folder lists itself: nothing found means that it cannot be read. }
  Result := ForceDirectories(Dest);
  if Result then Result := FindFirst(Source + '\*', Info);
  if not Result then exit;
  try
    repeat
      if (Info.Name <> '.') and (Info.Name <> '..') and (Info.Attributes and FILE_ATTRIBUTE_REPARSE_POINT = 0) then begin
        if Info.Attributes and FILE_ATTRIBUTE_DIRECTORY <> 0 then
          One := CopyTree(Source + '\' + Info.Name, Dest + '\' + Info.Name)
        else
          One := CopyFile(Source + '\' + Info.Name, Dest + '\' + Info.Name, False) or Same(Source + '\' + Info.Name, Dest + '\' + Info.Name);
        Result := Result and One;
      end;
    until not FindNext(Info);
  finally
    FindClose(Info);
  end;
end;

{ Nothing has been closed or changed yet: without room for both versions, the one in place stays. }
function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  Home := ExpandConstant('{app}');
  if not FileExists(Home + '\Sumika.exe') then exit;
  { Left by a setup that could not bring it back, or was cut short: what is in place may be half of one and half of the other. }
  Kept := FileExists(Previous + '\Sumika.exe');
  if Kept then exit;
  DropPrevious;
  Kept := not DirExists(Unfinished) and not DirExists(Previous) and CopyTree(Home, Unfinished) and RenameFile(Unfinished, Previous);
  if not Kept then begin
    DelTree(Unfinished, True, True, True);
    Result := 'Sumika could not set aside the version you have before updating it. Check that there is enough free space and try again. The version you have still works.';
  end;
end;

procedure DeinitializeSetup;
var
  Code, Wait: Integer;
  Found: TFindRec;
  Host: String;
  Back: Boolean;
begin
  if Kept and not Done then begin
    Back := True;
    Host := Home + '\host\';
    if FindFirst(Host + '*.jar', Found) then
      try
        repeat
          if not FileExists(Previous + '\host\' + Found.Name) then
            if not DeleteFile(Host + Found.Name) then Back := False;
        until not FindNext(Found);
      finally
        FindClose(Found);
      end;
    if CopyTree(Previous, Home) and Back then Log('The version that was in place is back.')
    else begin
      Log('Could not bring back everything. It is still in ' + Previous);
      Kept := False;
    end;
  end;
  if (Kept or Done) and (Home <> '') then DropPrevious;
  { The app closed itself for this update. It says what happened. Never a second one beside it. }
  Wait := 0;
  while Update and not Done and (Wait < 50) and CheckForMutexes('Sumika.Windows.Open') do begin
    Sleep(200);
    Wait := Wait + 1;
  end;
  if Update and (Wait < 50) and not Done and (Home <> '') and FileExists(Home + '\Sumika.exe') then
    Exec(Home + '\Sumika.exe', '', Home, SW_SHOWNORMAL, ewNoWait, Code);
end;

function InitializeUninstall: Boolean;
begin
  Result := True;
  while Result and CheckForMutexes('Sumika.Windows.Open') do
    Result := SuppressibleMsgBox('Sumika is open. Close it, then choose OK.', mbInformation, MB_OKCANCEL, IDCANCEL) = IDOK;
end;

procedure InitializeWizard;
begin
  Update := WizardSilent;
  FirstInstall := not RegKeyExists(HKCU, 'Software\Microsoft\Windows\CurrentVersion\Uninstall\Sumika.Windows_is1');
  Stray := ExpandConstant('{userdesktop}\Sumika.exe');
  Repair := PublicCopy;
end;

procedure RegisterExtraCloseApplicationsResources;
begin
  if Repair then RegisterExtraCloseApplicationsResource(Stray);
end;

procedure CurPageChanged(Page: Integer);
begin
  { Only accept the list from Restart Manager, never a setup error or a reboot. }
  if (Page = wpPreparing) and not WizardSilent and WizardForm.PreparingMemo.Visible then begin
    WizardForm.PreparingYesRadio.Checked := True;
    PostMessage(WizardForm.NextButton.Handle, $00F5, 0, 0); { BM_CLICK }
  end;
end;

function WantDesktop: Boolean;
begin
  Result := FirstInstall or Repair or FileExists(ExpandConstant('{userdesktop}\Sumika.lnk'));
end;

procedure CurStepChanged(Step: TSetupStep);
begin
  { Check again after closing the old copy, and only remove it once the new one is in place. }
  if Step = ssPostInstall then begin
    Done := True;
    if Repair and PublicCopy then
      if not DeleteFile(Stray) then Log('Could not remove the old desktop copy.');
  end;
end;
