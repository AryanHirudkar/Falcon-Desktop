# Falcon V1.0

Falcon brings folder monitoring, file version history, previous-version restoration, checkpoints, and file and folder sharing to Windows. The first release includes Supabase email confirmation, cloud backup discovery, and the fix that prevents a restored working file from changing the contents of a historical share.

The app version is **1.0.0**. This package uses installer revision **1.0.6**, includes **Eclipse Temurin 25.0.5.1+2**, and contains the corrected multi-resolution Falcon icon. It targets **Windows 11 x64**.

## Downloads

| Release asset | Details |
| --- | --- |
| `Falcon-V1.0-Windows-x64-Setup-1.0.6.exe` | 71,469,568 bytes. Unsigned. |
| `Falcon-V1.0-Windows-x64-Setup-1.0.6.exe.sha256` | SHA-256 checksum for the installer |
| `Falcon-1.0.6-THIRD-PARTY-NOTICES.txt` and `Falcon-MIT-LICENSE.txt` | Runtime, dependency and Falcon terms |
| `OpenJDK25U-jdk-sources_25.0.5.1_2.tar.gz` | Matching Temurin source. SHA-256 `3FB4AF3A690F6C0F47462F3F813A8F09DC4A237F0C6AB462A764F15BC15313A7`. |

```text
EA75510F010276B14FB5C04DCB85AD3238A61512D8ECD9C4B462D8CBDA18ED1B
```

[Verify, install, upgrade, or uninstall](INSTALLATION.md).

## Qualification

The exact 1.0.6 EXE upgraded installer 1.0.4, passed registered uninstall and installed again from an unregistered state on the test device. Personal data was preserved throughout. The installed Temurin app opened with an isolated profile and initialized SQLite. Both shortcuts, the startup registry entry and the original seven-size icon were verified. A pristine Windows installation and a real Windows sign-in startup cycle remain unverified.

Full hosted Phase 5 is deferred. Physical two-machine testing, expired OTP testing, and real-money UPI testing are unverified.

Lifetime Premium is an optional ₹49 INR one-time upgrade. Submit the 12-digit UTR only after paying through the in-app QR. An administrator checks the actual receipt before approving activation. Supabase Free plan quotas are shared across Falcon plans. Lifetime Premium is a one-time application entitlement. It does not guarantee lifetime cloud hosting.
