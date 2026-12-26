# Security policy

## Reporting a vulnerability

Send a private vulnerability report through [GitHub Security Advisories](https://github.com/AryanHirudkar/Falcon-Desktop/security/advisories/new) when private reporting is available. If private reporting is unavailable, use the repository owner's published private contact channel and share details only after a private channel is agreed. Keep vulnerabilities and sensitive evidence out of public issues.

Include the Falcon version, Windows version, reproduction steps, and impact. Use a disposable account and harmless files in an authorized environment. Remove passwords, OTPs, session tokens, API credentials, UTRs, share tokens, private filenames, and database or log dumps from the initial report.

## Release and data handling

Falcon V1.0 is the release in scope. Review [the installation guide](docs/INSTALLATION.md) for checksum verification and unsigned installer status. The desktop app uses Supabase Auth and a private bucket with server-side authorization. Falcon does not provide end-to-end encryption. Uninstalling Falcon leaves its user data directory in place.

Never put administrative or payment approval credentials in desktop configuration. Report accidental credential disclosure privately so the responsible operator can investigate and rotate affected credentials.
