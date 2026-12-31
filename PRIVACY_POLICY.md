# Privacy Policy

**Last Updated:** December 31, 2026

**deutsia radio** ("the App") is an open-source, privacy-focused radio streaming application developed by deutsia. This Privacy Policy explains how the App handles your information.

## Summary

The App has no account, no ads and no tracking. Your stations, history and settings stay on your device.

To work, the App contacts servers. Whoever is contacted directly can see your IP address:

- The stations you play or record
- **RadioBrowser**, which sees your searches
- **Radio Registry** (api.deutsia.com), which is run by the developer of this App and sends the list of Tor and I2P stations
- The servers that hold the logos of stations. The logos of Tor and I2P stations are never loaded directly
- If you turn on song pictures (off at first), the addresses that stations name for them
- If you test your proxy, example.com, through that proxy

"Connection" in Settings can send all of this through Tor or your own proxy. You can turn off both directories, logos and song pictures under Settings > Privacy and lock.

## Information We Do NOT Collect

- Personal identification information
- Location data
- Device identifiers or advertising IDs
- Usage analytics or crash reports
- Email addresses or contact information

## Data Stored Locally on Your Device

The App stores the following data **locally on your device only**:

- **Favorite Stations** - Radio stations you mark as favorites
- **Custom Stations** - Stations you manually add to your library
- **Listening History** - Recently played stations and when you last played a station of your library. You can turn this off under Settings > Privacy and lock, which also deletes it. The last station stays in the player
- **App Settings** - Your preferences (theme, proxy settings, etc.)
- **Recorded Audio** - Radio streams you choose to record (saved to your device storage)

This local data is:
- Not sent to us or to anyone else
- Optionally encrypted using SQLCipher, if you enable database encryption: stations, station images, listening history, scheduled recordings and proxy credentials. New recordings are encrypted with AES-256-GCM. Each file has its own key, wrapped with RSA-3072 (OAEP), and the private key is stored in the encrypted library. General settings are stored in plaintext. Encrypted recordings still reveal their count, approximate size (padded to 1 MiB) and when the latest ones were made. For scheduled recordings, which must start without your password, the name, address and proxy settings (with login) of each station, the times and the results are also stored outside the library, encrypted with a key of the device and not with your password. Alarm times are stored in plaintext. For enabled alarms, the stream URL and proxy credentials are stored outside the library, encrypted with a device key instead of your password. Unencrypted older copies of the library, kept by "Start a new library" or an interrupted change of an old version, stay unencrypted until you choose to encrypt or delete them. The app asks. If you make a recovery code, the app stores the key of the library a second time, locked with that code. The code itself is never stored. If you let a fingerprint or face open the encrypted library, the app stores its key once more, locked with a key of the Android Keystore that works only after the phone has recognized you. The app never gets your fingerprint or face, only the answer of the phone
- Protected by app lock (password, fingerprint or face) if enabled
- Completely under your control and can be deleted at any time

## Third-Party Services

### RadioBrowser API

The App connects to [RadioBrowser](https://www.radio-browser.info/) to browse and search for radio stations. RadioBrowser is a free, open-source community database. When you search or browse stations:
- Your search queries are sent to RadioBrowser servers
- RadioBrowser can see your IP address, unless you connect through Tor or a proxy
- RadioBrowser's privacy practices are governed by their own policies
- If the directory is down, the App loads a copy of the whole station list from another server of the same project (backups.radio-browser.info), at most once a day and the same way as your searches. That server sees that you load it, but not what you search for: this happens on your phone

### Radio Registry

The list of Tor and I2P stations comes from https://api.deutsia.com, which is run by the developer of this App. It is asked when you open Browse or add all stations of one of these networks. If api.deutsia.com is unreachable and Tor is running, the App retries over Tor via its .onion address. You can turn it off ("Tor and I2P directory").

### Radio Stream Providers

When you play a radio station, the App connects to that station's streaming server: directly, or through Tor, I2P or a proxy if the station or your settings say so. Each station operator has their own privacy practices. The App does not control or monitor these connections beyond what is necessary for playback.

### Proxy Services (Optional)

The App does **not** include or operate any proxy software. If you configure the App to use Tor, I2P, or custom proxies:

- **Tor**: The App connects to external Tor proxy apps (such as InviZible Pro or Orbot) via localhost SOCKS5 (typically port 9050). You must install and run these apps separately.
- **I2P**: The App connects to the I2P Android app's HTTP proxy (typically port 4444). You must install and run the I2P app separately.
- **Custom Proxies**: You can configure a SOCKS5 or HTTP proxy of your choice. The connection to an HTTP proxy itself is not encrypted. A proxy that only knows SOCKS4 does not work.

The App simply routes traffic through whichever proxy you configure - it does not operate any proxy infrastructure itself. Each proxy service has their own privacy policies.

## Permissions

The App requests the following Android permissions:

| Permission | Purpose |
|------------|---------|
| Internet | Stream radio stations |
| Foreground Service | Continue playback when app is in background |
| Wake Lock | Prevent device from sleeping during playback |
| Notifications | Show playback controls in notification area |
| Storage (Android 7 to 9) | Save recorded audio files to your device |
| Exact alarms | Optional: start alarms and scheduled recordings on time |
| Full-screen intent | Show a ringing alarm over the lock screen |
| Start after a restart | Set alarms and scheduled recordings again after the phone was restarted |
| Network state | Reconnect when a network returns |
| Biometric | Optional: unlock the app, and with encryption the library, with a fingerprint or face |

## Data Security

- **Local Encryption**: Optional SQLCipher database encryption protects stations, station images, listening history, scheduled recordings and proxy credentials at rest. New recordings are encrypted with AES-256-GCM. What it does not cover is listed above under the local data
- **Credential Protection**: Proxy passwords are encrypted using AES-256-GCM via Android Jetpack Security
- **App Lock**: Optional password, fingerprint or face protection
- **No Cloud Sync**: The App does not copy your stations, history or settings anywhere

## Children's Privacy

The App does not knowingly collect any information from children under 13 years of age. The App does not require any personal information to function.

## Open Source

deutsia radio is open-source software. You can review the complete source code at:
https://github.com/deutsia/deutsia-radio

## Changes to This Policy

We may update this Privacy Policy from time to time. Any changes will be reflected in the "Last Updated" date above. Continued use of the App after changes constitutes acceptance of the updated policy.

## Contact

If you have questions about this Privacy Policy, you can:
- Open an issue on GitHub: https://github.com/deutsia/deutsia-radio/issues
- Email: bb7x89uo at anonaddy dot me

## Your Rights

Since we do not collect any personal data, there is no personal data to access, modify, or delete from our systems. All your data is stored locally on your device and can be managed through:
- Clearing app data in Android settings
- Uninstalling the app
- Using the app's built-in data management features

---

*This privacy policy applies to the deutsia radio application.*
