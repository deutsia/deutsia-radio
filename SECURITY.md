# Security Policy

## Supported Versions

| Version | Supported          |
| ------- | ------------------ |
| 1.9.x   | :white_check_mark: |
| < 1.9   | :x:                |

## Reporting a Vulnerability

**Please do not report security vulnerabilities through public GitHub issues.**

Instead, please report them via GitHub's private vulnerability reporting:

1. Go to the [Security tab](https://github.com/deutsia/deutsia-radio/security)
2. Click "Report a vulnerability"
3. Fill out the form with details

You should receive a response within 72 hours. If the issue is confirmed, we will release a patch as soon as possible.

## Security Features

This app implements several security measures:

- **DNS Leak Prevention**: Under a Tor or proxy rule names are looked up through the proxy, and tests check it
- **Database Encryption**: Optional SQLCipher encryption of the library. Its key is closed with the password (Argon2id) and a key of the Android Keystore. The key is random, except in a library that comes from version 1.8.1 or older: there it is still the one made from the password at that time, until the password is changed
- **Credential Protection**: AES-256-GCM encryption via Android Jetpack Security
- **Proxy Enforcement**: If Tor or the proxy stops, nothing connects without it

## Scope

Security issues we're interested in:

- DNS/traffic leaks bypassing proxy settings
- Credential exposure or encryption weaknesses
- Authentication bypass for app lock
- Remote code execution
- Data exfiltration

Out of scope:

- Issues requiring physical device access with debugging enabled
- Social engineering attacks
- Issues in dependencies (report upstream)
- Hardware based attacks (report upstream)
