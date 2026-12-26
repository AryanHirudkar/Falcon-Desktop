# Install Falcon V1.0 on Windows

## Requirements

Windows 11 x64, internet access for cloud features, and administrator approval for setup. Eclipse Temurin 25.0.5.1+2 is bundled. Allow disk space for local versions, checkpoints, and restored files as well as the application.

## Verify the download

Use the `v1.0.0` release after publication. Download these files together from [GitHub Releases](https://github.com/AryanHirudkar/Falcon-Desktop/releases):

- `Falcon-V1.0-Windows-x64-Setup-1.0.6.exe`
- `Falcon-V1.0-Windows-x64-Setup-1.0.6.exe.sha256`
- `Falcon-1.0.6-THIRD-PARTY-NOTICES.txt`

From their folder, run:

```powershell
Get-FileHash -Algorithm SHA256 -LiteralPath .\Falcon-V1.0-Windows-x64-Setup-1.0.6.exe
```

The hash must match `EA75510F010276B14FB5C04DCB85AD3238A61512D8ECD9C4B462D8CBDA18ED1B`. The installer is unsigned. A matching checksum verifies the bytes against the published checksum. Windows protection settings should remain enabled.

## Install, upgrade, or remove

1. For an upgrade, exit Falcon from the tray and back up `%LOCALAPPDATA%\Falcon` if you need an independent copy.
2. Run the installer and follow Falcon Setup. Open Falcon from the Start menu or Desktop shortcut.
3. Sign in or create an account and confirm your email. Keep backups of important local files.
4. To uninstall, exit Falcon from the tray and use **Settings → Apps → Installed apps → Falcon → Uninstall**. Setup removes the installed program, shortcuts, and startup entry. It leaves your local data under `%LOCALAPPDATA%\Falcon`. Uninstall does not delete your cloud account or backups.

The exact 1.0.6 EXE upgraded installer 1.0.4. Its registered uninstaller removed the program, shortcuts and startup entry, and the same EXE then installed again without a registered Falcon product. The existing local profile, SQLite and configuration checksums were preserved throughout. The installed app opened after the upgrade and reinstall with fresh isolated local profiles. Installation on a pristine Windows environment and a sign-out/sign-in startup cycle remain unverified.

The [matching Temurin runtime source archive](https://github.com/AryanHirudkar/Falcon-Desktop/releases/download/v1.0.0/OpenJDK25U-jdk-sources_25.0.5.1_2.tar.gz) accompanies the binary. See [third-party notices](../THIRD_PARTY_NOTICES.txt).
