# Falcon: Smart Backup, Version Control and Sharing System

Falcon is a Windows desktop app for monitoring folders, keeping file versions, restoring earlier copies, and sharing selected files or folders. It is a capstone project by [Aryan Hirudkar](https://github.com/AryanHirudkar).

## What Falcon does

- Recursively watches selected folders and groups rapid saves into file versions. Falcon can keep monitoring from the Windows system tray.
- Shows version history, compares supported text files side by side, restores a selected version, and supports workspace checkpoints.
- Backs up files to a private cloud bucket. Sign in with the same account on another device to find your cloud versions.
- Shares files and folders privately with a recipient or through a public share token. Public file and folder downloads require Premium.
- Shares the selected backup's stored contents, including when the working file has since changed. Falcon checks backup integrity with SHA-256.

## Screenshots

These are the actual V1.0 screens rendered from the release build with blank fields.

| Welcome | Sign in | Create account |
| --- | --- | --- |
| ![Falcon welcome screen](docs/screenshots/falcon-v1-welcome.png) | ![Falcon sign-in screen](docs/screenshots/falcon-v1-sign-in.png) | ![Falcon account creation screen](docs/screenshots/falcon-v1-sign-up.png) |

## Install and use

Falcon V1.0 targets **Windows 11 x64**. Installation requires normal Windows administrator approval. Eclipse Temurin 25.0.5.1+2 is bundled. Internet access is required for account verification and cloud features. Allow disk space for the app, its local database, and any versions and restores you keep locally.

Once released, download `Falcon-V1.0-Windows-x64-Setup-1.0.6.exe` and its checksum from [GitHub Releases](https://github.com/AryanHirudkar/Falcon-Desktop/releases). The installer is **unsigned**. Check the SHA-256 against the release checksum before running setup. See [installation, upgrade, and uninstall instructions](docs/INSTALLATION.md).

1. Open Falcon, create an account, and enter the six-digit confirmation code sent by email. Existing users can sign in.
2. Add a folder to monitor. After a file is saved, open its version history to inspect, restore, or share a version.
3. Use Sharing to send a selected file or folder. Treat public share tokens as sensitive and share them only with the intended audience.
4. Use the tray menu to reopen Falcon or exit it.

## Falcon Free and Lifetime Premium

These are Falcon application limits. Infrastructure limits apply separately to both plans.

| Plan limit or feature | Free | Lifetime Premium |
| --- | ---: | ---: |
| Repositories | 3 | 7 |
| Recent activity entries shown | 10 | 25 |
| Previously monitored entries shown | 3 | 10 |
| Checkpoints | 5 | 15 |
| Automatic retention target per file | 10 versions | 20 versions |
| Private recipient downloads | Included | Included |
| Public file and folder downloads | Premium required | Included |
| Download history panel | Premium required | Included |
| Price | ₹0 | ₹49 INR once |

Pinned versions are protected from automatic pruning. If cloud deletion fails, retention may temporarily exceed its target. See [the implemented plan values](src/main/java/com/falcon/models/PlanLimits.java).

To upgrade, open Premium in Falcon, scan the PhonePe UPI QR, confirm the payee and the prefilled **₹49.00**, and submit the **12-digit UTR** in Falcon after payment. The request stays pending until an administrator checks the payment against the actual transaction and approves it. Scanning the QR or submitting a UTR does not unlock Premium.

## Shared Supabase Free plan quotas

| Service | Published Free plan limit |
| --- | --- |
| PostgreSQL database | 500 MB per project |
| File storage | 1 GB included |
| Egress | 5 GB uncached and 5 GB cached, with distinct allowances |
| Monthly active users | 50,000 included |
| Maximum upload size | Up to 50 MB per file. Bucket configuration can be lower. |
| Projects | Up to two active Free projects. Free projects can pause after one week of inactivity. |

The storage, egress, and active-user allowances are shared across the Supabase organization. Premium does not increase Supabase quotas. Lifetime Premium is a one-time Falcon entitlement. Continued cloud hosting depends on service availability and is not guaranteed for life. Backups, restores, and shares compete for that capacity. The built-in Auth mail service is restricted to team addresses and two emails per hour. Public signup uses custom SMTP, with separate Supabase and email-provider rate limits. [Supabase pricing](https://supabase.com/pricing) · [Billing and quota scope](https://supabase.com/docs/guides/platform/billing-on-supabase) · [Egress](https://supabase.com/docs/guides/storage/serving/bandwidth) · [Upload limits](https://supabase.com/docs/guides/storage/uploads/file-limits) · [Auth email](https://supabase.com/docs/guides/auth/auth-smtp)

## Architecture and privacy

| Component | Implementation |
| --- | --- |
| Desktop UI | Java 25, Swing, FlatLaf, and JNA for Windows integration |
| Local data | SQLite caches cloud state and stores local monitoring and checkpoint data under `%LOCALAPPDATA%\Falcon` |
| Cloud data | Supabase Auth, PostgreSQL with row-level security, and a private Storage bucket for versioned backup files |
| Build and setup | Maven, Java `jpackage`, and WiX |

Supabase is authoritative for account authentication, cloud repositories and versions, cloud sharing, and entitlement status. The service processes your account email, file and share metadata, uploaded file contents, and payment references you submit. Local app data can include session credentials. Protect it like the rest of your Windows profile.

The desktop client uses HTTPS with a publishable client key. Cloud access depends on authorization controls in Supabase. Falcon does not provide client-side end-to-end encryption. Keep an independent copy of important files. See [security reporting](SECURITY.md).

## Known limitations and future work

Registration passwords are limited to 6–12 characters using letters, digits or @. The standard confirmation-code resend countdown is 60 seconds, with server-side rate limits also applied. The V1.0 binary is unsigned. Upgrade, registered uninstall and clean reinstall passed on the Windows test device. A pristine-machine installation and actual Windows sign-in startup still need qualification. Hosted Phase 5, physical two-machine testing, expired OTP recovery, and end-to-end real-money payments remain outstanding. Premium approval is manual. Windows x64 is the release target.

Possible follow-ups include code signing, broader Windows and multi-device qualification, clearer cloud quota feedback, and longer password support.

## Build from source

Use JDK 25 and Maven, then run `mvn verify` from the repository root. Use [the example client config](config/supabase.properties.example) as a template. The V1 client enforces its configured release project allowlist. A separate deployment needs an explicitly reviewed endpoint policy and schema setup. Keep administrative credentials outside the desktop app.

[Falcon V1.0 release notes](docs/RELEASE_V1.0.md) · [Changelog](CHANGELOG.md)

## License

Falcon is licensed under the [MIT License](LICENSE). The bundled runtime and dependencies retain their own terms. See [Third-party notices](THIRD_PARTY_NOTICES.txt).
