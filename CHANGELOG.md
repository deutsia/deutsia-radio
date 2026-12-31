# Changelog

All notable changes to deutsia radio will be documented in this file.

## [1.9.2]

- Alarm clock: wake up to any station. If it doesn't play, your phone's alarm sound does
- Encryption now covers much more, including station pictures and new recordings
- Bug fixes

## [1.9.1]

- Bug fixes and UI improvements
- Android Auto now shows the artist, reconnects automatically, plays more stations and goes on live after a call

## [1.9.0]

- **Export your stations before you update**: Going back to an older version is not supported. An older version may refuse your password, and it can delete a library that the new one has changed

### What moved
- **Player**: tap the bar at the bottom. Pull that bar down to stop and close it. The X and the heart are gone from it
- **Sleep timer, volume, mute and equalizer**: in the player, under Sleep and Sound. The minutes of the timer move in steps of five, it starts at 45 minutes if you never chose a time, and touching a running timer opens it instead of ending it
- **Tor and proxy**: in Settings, Connection. Tor stations now play only through Tor
- **Custom queue** is now "Custom order", under Filter and sort in the library
- **Browse**: tap + to save. Tap the check to like or delete
- **Settings** are sorted into pages. The "Disable" switches turned around: on now means allowed. Your choices were kept
- **"Enable Custom Proxy"** did nothing on its own. To use your proxy for everything, choose it under Settings, Connection

### Changed
- **Route only when it matters**: A line at the top appears if you route everything through Tor or a proxy, if something is blocked, or if your IP address is visible against that choice. Otherwise the player shows how a station connects
- **Introduction**: Three short pages at the first start, which you can skip. Open them again under About
- **Library, Browse and Settings at the bottom**: Now Playing opens from the mini player, and Back closes it. Swiping sideways no longer changes the screen. Touching the current place goes to its top
- **New player**: Now Playing looks like the radio of the app icon. Its aerial says how the station connects, and the dial turns through your library list. Turning to a station that is less protected than the one that plays asks first. Reconnecting, blocked and failed stations say what is wrong and the button in the middle solves it. If you start Tor there, the station plays as soon as Tor runs. The player stops instead of pausing
- **Sleep, Sound and Record sheets**: The sleep timer can be made longer while it runs. The volume of the app and mute stay when the station changes. The equalizer opens without a station too. A recording that waits for its station or for Tor says so, and says how long it was when it is saved
- **New library**: Search it by name, genre or country, and show only Web, Tor or I2P stations, several genres or your liked ones. Every filter has a chip that takes it away again. Previous and Next follow the list you see. "Name" and "Recent" no longer put liked stations first, "Liked" is a tab now, and there is a random order. Change your own order by dragging or with the arrows. Touching the station that already plays opens the player
- **Station menu**: The three dots show the route of a station and let you like, edit, move, select or delete it. Deleting one station can be undone for eight seconds, deleting several asks first
- **Adding and editing stations**: This is a page of its own now. It picks Tor or I2P from the address, says what is missing beside the field, and asks before it throws away your changes, also when you touch the route line above it. Files and the Tor and I2P lists can also be imported from the plus in the library
- **New Browse**: One list instead of ten rows of cards. A tuner chooses the country, or a list of all places with the number of stations in each. Genre, network, language and order change the same list, and it loads on as you scroll. A search looks into your library and both directories. "Surprise me" plays a random station of your choice and asks before it plays a less protected one than now. What you played is under the clock, and Clear removes it. Browse says what is wrong when a directory does not answer, when you are offline and when Tor or your proxy is missing, and shows the last list it kept. Nothing is kept while the library is encrypted. The words of a search are never sent to the Tor and I2P directory
- **Connection**: Settings has one choice of five rules instead of the Force switches: every station its own way, everything through Tor, Tor but I2P stations through I2P, everything through your proxy, or your proxy but Tor and I2P stations through their own networks. Your present choice is kept. The page shows whether Tor, I2P and your proxy are ready, and how many .i2p stations cannot play under a rule. Changing the rule stops playback and recordings and closes old connections, and schedules follow the new rule
- **Your own proxy**: It is set up on a page of its own and can be tested. Its settings stay when you change the rule or turn Tor on or off. A proxy that only knows SOCKS4 does not work, and the page says so. The test waits as long as you set, up to a minute. "None" is no longer offered as a login type, because a login was always sent as Basic with it: the app now says Basic. Your settings keep working. A user name without a password is now sent too
- **Taking a heart away keeps the station**: In Browse and in the player it used to delete stations from the directory. Opening Settings also deleted such stations when they had no heart
- **Mini player**: It shows the song, the route, the recording time and the sleep timer, and stops the radio instead of pausing it. Pull it down to stop and close it
- **Tablets and phones on their side**: The three places stand at the side there. A tablet with enough room keeps the player open beside the list, and a wide list has columns for genre and country. The mini player now grows into the player, and the back gesture lets you look behind it first
- **Library format**: The library gets room for scheduled recordings. All stations are kept, with and without encryption
- **Settings in pages**: Settings is a plain list that shows what is set now. Android Auto has its own place on it. Every setting is still there
- **Privacy and lock**: Its page has the new look. Setting and changing the password and turning encryption on and off are pages of their own. A mistake stands beside its field, and what you typed stays, also when you turn the phone. Before you encrypt, the page says that there is no reset, what stays outside, and offers to export first. The app says what it does while it converts your stations. "Require at launch" and "App lock" are one switch now: if one of them was off, the app did not ask, and it still does not
- **Cream**: The color scheme Greyscale is called Cream in all languages and is what a new installation starts with. If you already have the app, your colors stay as they are, and Greyscale stays without the color of the station. New are a pure black dark mode and a switch for the color that the radio takes from the station
- **Default sleep timer**: The time you set in Settings is only where the timer starts. It is no longer set back when a timer ends or is changed for one evening
- **Export**: The app says before you save that the file is not encrypted and what is not in it
- **Licences**: About shows the licences of the app, its fonts and its libraries
- **Lock**: The lock of the app looks like its radio. The dial unlocks it too, the password can be shown, and a wrong one stays in the field so that you can correct it
- **Notification**: It says the same as the player: song, artist, station and route, or what is wrong. It has a heart, stops a recording, and can start Tor when a station needs it. The button stops instead of pausing. Since Android 13 the system draws its own pause sign there, which also stops
- **Tor notification**: It says in your language how the app stands with Tor. Stopping there also keeps Tor from starting with the app. Under a Force Tor mode it says that playback stops too
- **Short messages**: Switching them off now only hides confirmations. Errors, such as a failed export, recording or password change, are always shown
- **Faster login with an encrypted library**: The app no longer stretches your password three times. Your old password still works. The first login after the update takes about as long as before, all later ones are much faster
- **Safer encryption**: A library that you encrypt from now on has a random key of its own. One from an older version keeps its key until you change the password, which gives it a random one. Every guess at the password needs this phone and a lot of memory, so a copy of the files alone is worth much less. A new password also gives the library a new key, so whatever opened the old one opens nothing any more. A new password for an encrypted library needs at least 8 characters. If yours is shorter when you turn encryption on, the app asks for a new one
- **Recovery code**: If you want one, the app makes a code of 26 characters when you encrypt your stations, or later under Privacy and lock. Write it down: with it you can set a new password if you forget yours or if the phone loses its key. It works once, and a new password ends it. The app tells you at the next login when a code was made, replaced or used. Whoever has the code and your phone, or a copy of the app's files, can read your stations. It does not bring back proxy passwords: if the phone has lost its key, you enter them again
- **Fingerprint or face with an encrypted library**: You can turn this on under Privacy and lock, with your password and then your finger or face. It is off at first, also if you used a finger before. Your password always works. If somebody adds a fingerprint or face to the phone, or if you change the password, it no longer opens your stations until you turn it on again. After an update from 1.8.1 or older, the app asks for the password once more before it opens them. The page says plainly that someone could force you to use it
- **When the library can't be opened**: You can start a new one, and the old one is kept. If only the data of the app lock is lost, you can remove the lock with the screen lock of your phone
- **Leaving during the login**: The library stays locked, and the password is no longer in the field
- **Old copies without encryption**: If an older copy of your library on the phone is not encrypted, the app says so when you turn encryption on or log in, and offers to delete it
- **No stations in the list of recent apps**: If the app asks for your password when you come back, that list no longer shows a picture of your library
- **Password questions in Settings are private**: No screenshot or picture in the list of recent apps shows them, and the fields are empty when you come back to the app

### Added
- **Indonesian**: The app now speaks 18 languages
- **Your recordings**: Settings > Recordings lists what you recorded. Play it in the music app of your phone, share it or delete it. The message after a scheduled recording leads there
- **Remember played stations**: Settings > Privacy and lock can turn this off. It deletes what you played from Browse, when you last played each station, and the lists of the directories that the app kept, and nothing new is written. It is on at first, as before. The player still keeps the last station
- **Names off the lock screen**: Settings > Privacy and lock can hide stations and songs while the phone is locked, also from displays in cars and on headsets. With an encrypted library this is always on. The notification then shows the radio instead of the logo
- **Scheduled recordings**: Record a station once or every week without listening. Open "Schedule" in the menu of a station, in the record sheet or under Settings > Recordings. The app says when the next one starts, how it connects, what Android still has to allow, what runs at the same time, and how the last one went. A recording waits for Tor or your proxy and never connects without them. With an encrypted library the app tells you what is stored outside of it for this
- **Song pictures**: Settings > Privacy and lock has a switch for pictures that a station sends with a song. It is off at first, because the station then sees that you listen and when. The picture takes the route of the station
- **Scheduled recordings**: A station can be recorded at a set time, once or every week, also with the app closed, on a phone that sleeps, and after a restart of the phone. The recording is independent of what is playing. It keeps trying until its end if the station or the connection fails, and a notification says whether it was saved, is incomplete or was missed. #485
- **Scheduled recordings and Tor**: They use the route of their station and the Force rules at that moment. If Tor or the required proxy is missing, they ask InviZible to start Tor and wait, but never connect without it. Switching on a Force rule ends a connection that breaks it. Editing or deleting a station applies to its schedules at once
- **Pictures of songs**: If a station sends pictures inside its stream, Now Playing, the notification and the system media controls show the one of the current song, and the station's logo in between. Many stations send none #495
- **Pictures of songs from the web**: Other stations only name an address. Loading from there is off by default, because the station chooses the address and could use it to track you. There is a switch for it under Privacy and lock, and "Disable cover art" overrides it. The picture takes the station's own route, so it never loads directly for a Tor or I2P station or with a Force Tor mode on. Addresses in your own network are refused, and nothing is saved #495
- **New permissions**: Exact alarms, to start on time (Android 12 and later, you are asked for it), and starting after a restart of the phone

### Fixed
- **Your library is never deleted by itself**: A damaged file, an older app or a problem with the key store of the phone could end in an empty library. The file now stays as it is, and the app says why it can't be opened and lets you try again. With an encrypted library, a problem of the key store no longer looks like a wrong password, and the key that everything depends on is never replaced
- **Stations from an interrupted change**: Older versions could leave a copy of your library behind and go on with an empty one. The app now finds it and offers to add the missing stations, also those that have a proxy, a login or a like only in the copy. If that fails, it says so and keeps the copy
- **Password that did not fit the library**: Older versions could store a new password without encrypting the library with it. The app now says that the earlier password is needed. Older versions could also lose the key for good while changing the password, because they ended before it was saved. Nobody can open such a library, but you can start a new one
- **Backups**: Nothing of the app is copied to a cloud or another phone, also not by a transfer from phone to phone on Android 12 and later
- **Changing the encryption**: If it is interrupted, or the settings of the encryption can't be read or written, the library stays as it was. An unfinished copy can no longer take its place
- **Passwords of proxies**: They only count as saved when they are on the storage. A saved one that can't be read at the moment is no longer replaced by an empty one
- **Password questions in Settings**: With large text the field and the buttons were out of reach, so encryption could not be turned on. Now the whole question scrolls. A mistake, also a wrong password, is shown beside the field, and what you typed stays. A refused password used to be only a toast, which "Disable Toast Messages" hid
- **Last station beside an encrypted library**: The station played last was kept in plain text among the settings, with its address and the user name of its proxy. Now only its number in the library is kept there. If the station is not in your library, the app does not remember it after it was ended
- **Language of the login screen**: It follows the language chosen in the app
- **Crash on Android 7-11**: Playing a station that is not a favorite no longer crashes the app #496 #498
- **Equalizer**: The saved curve is applied again after a station change, reconnect or app restart #484
- **Equalizer rotation crash**: Rotating the screen with the equalizer open closes it instead of crashing
- **Tor and I2P stations never connect directly**: Playback, recording, playlists and Android Auto now share one routing decision. With Tor integration off, Tor stations used to play over a direct connection, and .onion names were sent to normal DNS. They now stop with "Tor is not connected" until a Tor proxy runs (by default on 127.0.0.1:9050). A playlist on a .onion or .i2p site cannot lead out of Tor or I2P either
- **Station proxies**: A station's own proxy is used for its playlist file too, with its own login and never the global one, and SOCKS5 logins now work. A station whose custom proxy has no valid host or port is blocked instead of playing directly
- **Proxy login**: The login of an HTTP proxy is no longer sent on to a radio server when a stream redirects to https
- **Blocked stations**: The previous station no longer keeps playing under the name of a station that was blocked or whose playlist could not be loaded
- **Station editor**: Tor stations are no longer saved with I2P's port 4444, and a custom proxy needs a host and a valid port. Rotating the screen no longer hides the proxy fields or loses a Tor address
- **Force Tor covers searches, station logos and server lookups**: With a Force Tor mode on and the Tor integration switched off, streams were blocked but Browse still connected directly. Everything is blocked now. The Tor sheet says so and links to the rule in Settings, and Browse loads again by itself once Tor connects
- **Logos of Tor and I2P stations**: They load through Tor or not at all, also when the logo is on an ordinary website. They used to load directly and could reveal which hidden services are in your library. The logo of a station with its own proxy goes through that proxy. On a new installation the logos of the first stations wait until you play one or choose how the app connects
- **Android Auto**: The app now loads every picture itself. The car app used to get the address of logos of ordinary stations and of stations with their own proxy, and loaded them directly. Every station has its own connection, so a Tor station can never go on over the route of the next one. Choosing a rule for the whole app, or taking back the consent for Tor and I2P stations, ends playback in the car at once. A station that you move to Tor, I2P or a proxy while the car plays goes on that way, and one that waits in the queue leaves it. An encrypted library that is locked shows empty lists instead of an error. The car says when a station needs Tor. The order is that of your library. Switching Android Auto off and on again while a car is connected no longer crashes the app
- **Tor status from other apps**: A status message from another app can no longer send Tor traffic to a different server. The app only uses a Tor port on this device, after checking that it answers
- **InviZible**: It is found on Android 11 and later. The app uses a Tor proxy that already runs, and opens InviZible only after you tap Start Tor
- **Crash on Android 12+**: The app no longer crashes when it is started in the background with Tor auto-start on
- **SomaFM stations**: SomaFM does not allow apps like this one and refuses them. The app now says so and does not keep asking, instead of "Couldn't read playlist". @PoisonedHive found out that it is a refusal #494 #499
- **Radio Browser outages**: When the station directory is down or sends an error page, Browse says in your language that stations could not be loaded, instead of "No Stations Found" or a technical message. Before that, the app now tries a copy of the whole station list (about 7 MB, at most once a day, the same way as your searches) and says that it is a copy. The copy is the work of @PoisonedHive #499
- **Browse search field**: It stays visible and usable while results load. A slow answer to an earlier Tor or I2P list no longer replaces the results of a newer search
- **Custom proxy login for searches**: Searches use the login type you set, so Digest works, also with a proxy that offers Basic as well, and SOCKS5 logins work too. If your proxy only accepts Basic, choose Basic: searches used to send it whatever was set. The proxy test in Settings uses the same code
- **Last choice wins**: A station whose playlist answers slowly no longer starts after you pressed stop or pause, or chose another station. The previous station falls silent as soon as you choose a new one
- **Resuming stations with their own proxy**: The mini player and Now Playing use the station's proxy type, login and timeout again, and the new settings after you edit a station
- **Editing a station that is playing**: A new address or proxy is used at once, also for its recording. Playback used to go on over the old connection while Now Playing already showed the new proxy. The mini player shows the new proxy too
- **Saved stations in Browse**: Next and previous work, and the proxy you set for the station is used
- **Record all stations**: A slow station change can no longer pair one station's stream with the proxy of another
- **Sleep timer crash**: The app no longer crashes when the timer ends in the background after playback was already stopped
- **Calls and other players**: Playback pauses for a call and goes on afterwards, also when the stream was just reconnecting or when you press play during the call. When another app takes over the audio, the station pauses. Nothing starts again if you stopped or paused in the meantime
- **Play after pause**: A paused live station can be continued from the headset, the lock screen and the notification, which now shows a play button. It used to be stopped, and play did nothing. After five minutes on pause it is stopped as before
- **Unplugging headphones**: This also pauses a station that is still loading or reconnecting, so it no longer starts on the speaker
- **Skip buttons**: They are only shown for stations in your library, where they work
- **Recordings survive a dropped connection**: They go on in the same MP3 or AAC file, other formats continue in a second file. They try again for as long as set in Settings > Playback > Auto-reconnect, also when a stream just falls silent. If Tor or the required proxy is gone, a recording waits for it without connecting
- **Recordings no longer damage each other**: Starting a recording right after stopping one could delete the new file
- **Record button**: It is reset when a recording ends by itself or cannot start, and a message says why
- **Record all stations**: Switching between stations of different formats starts a new file instead of an unplayable mix
- **Reconnecting with the screen off**: The phone stays awake while a dropped stream is being recovered, so the radio comes back by itself #490
- **Silent streams**: A stream that has played and then sends nothing more is connected again after 30 seconds, or 90 through a proxy, and sooner after the network has changed
- **WAV stations**: A live WAV stream that ends is connected again. The app used to stay on "Playing" in silence
- **Long time without a network**: If the reconnect time ran out while the phone was offline, the radio goes on when a network returns within an hour, unless something else is playing by then
- **Tor or I2P not running**: A station that needs one of them says so at once and offers to start Tor. It used to try again for minutes
- **Tor interruptions**: When Tor is gone while a stream reconnects, the app keeps waiting for it for the set reconnect time instead of giving up at once. Nothing connects without Tor meanwhile, and the message is shown once
- **Swiping the app away**: Playback and recordings go on, stop them from the notification. While paused, swiping ends the app's service as before #469
- **Reopening the app**: It shows the station that is really playing after a skip from the notification, and a running recording with its time. A skip also stops or switches the recording as set in Settings while the app is closed
- **Station errors**: A single refused request no longer says that a station does not exist or is blocked in your region. The message comes from the second failed attempt on and is less absolute #483
- **Next and previous after removing a station**: They go on from the station's old place when its heart is removed or it is deleted while it plays, instead of doing nothing #489
- **Song in the notification**: The notification and the system media controls follow the current song, and no longer show the last song of the station before. While a song is known, the notification shows it with the artist and station #488
- **Logo in the media controls**: A logo that loads slowly no longer appears for the wrong station or song, and is not loaded again for every song
- **Mini player over Now Playing**: It stays hidden there when you skip from the notification or headset
- **Importing stations**: Rotating the screen during "Replace existing stations" could lose most of the library. An import now happens completely or not at all, and an address that is twice in the file is added once
- **Custom queue**: New and imported stations come last, not first, and an export keeps your order
- **Edited stations in the library**: A tap on a station uses its new address, proxy port or login at once
- **Recording on Android 7-9**: The app asks for storage access, which recordings in the default folder need there. They used to fail
- **App lock on Android 7**: Setting a password no longer crashes the app. On all versions the screen no longer freezes while a password is checked in Settings
- **Changing the password of an encrypted library**: The library could become unreadable if that failed, for example with full storage, or if the app was closed meanwhile. The password and the library now change together or not at all, also when encryption is switched on or off
- **Rotating the screen with an encrypted library**: The app stays open instead of crashing, also after a change of theme or language. With an app lock and a phone on its side, it no longer asks for the password again and again
- **Encrypted library after leaving the app**: Stations that you like, edit or import after coming back are saved. They used to be lost until the app was started again
- **Encryption prompt**: Cancel closes it, instead of opening another one
- **Crash on Android 7 without Tor**: The app no longer crashes when a logo or station needs a SOCKS proxy such as Tor that does not answer
- **Library search**: A search without a match no longer claims that you have no stations
- **Light and dark mode with app lock**: Changing it, or switching cover art off or on, no longer asks for the password again
- **Digest login in other languages**: The login type of a proxy was saved as a translated word, so in Arabic, Persian, Korean, Turkish, Vietnamese and Chinese Digest was sent as Basic. It works now, also for proxies saved before, and stays right when you change the language
- **Export and import of station proxies**: The protocol, login type and timeout of a station's own proxy are kept, so a SOCKS5 station no longer comes back as HTTP. The user name and password are left out because the file is not encrypted: enter them again after an import. Older files can still be imported
- **Recordings cut off by a crash or force stop**: They become visible when the app starts the next time. On Android 10 and later they stayed hidden, and the system deleted them after a week. Empty leftovers are removed
- **Updates of an encrypted library**: Switching encryption on or off, or changing the password, no longer loses the version number of the library, which an update of the app needs

## [1.8.1]

### Added
- **Library playback queue**: Skip to the next/previous station from the notification, lockscreen, Bluetooth controls, and Android Auto 
- **Custom queue**: New sort with drag-to-reorder (plus Move up/down); next/previous follows your order
- **Genre management**: Rename or delete genres from the filter dialog (delete moves stations to Other), now a scrollable list with multi-select #
- **Configurable auto-reconnect**: Set a reconnect time budget and interval in Settings > Playback; dropped streams also retry immediately when connectivity returns #

### Changed
- **Phone-call handling**: Live streams now reconnect to the live edge after a call instead of replaying a stale buffer 
- **Color scheme**: Purple is the new default, Classic renamed to Greyscale, and the picker is disabled while Material You is on 

### Fixed
- **Sleep timer**: Hour/minute pickers, an app-wide toolbar countdown, and a fix for the timer showing active after it had already fired 
- **Recording**: Now stops when playback stops 
- **Last-played station**: Reappears in Now Playing after launch 
- **Track metadata**: ICY song/artist now shows in the system media panel, lockscreen, and Bluetooth controls 
- **Status bar contrast**: Icons stay legible on light-tinted themes in dark mode 
- **Duplicate stations**: Saving a station already in your library no longer creates a duplicate
- **Long station names**: Library rows wrap to two lines; Now Playing/mini-player titles scroll 

### Localization
- Translated 35 new strings across all 16 locales


## [1.8.0]

### Added
- **Android Auto support**: deutsia radio is now usable from your car's dashboard
- **Quicker stream loading:** the resolver now skips redundant probing and caches results.

### Localization
- Updated all strings across the 16 locales

## [1.7.1]

### Added
- **Copy now playing metadata**: Long-press the now playing info to copy song/station metadata to clipboard, with a confirmation toast
- **URL resolution**: Separated URL resolution from format detection 
### Security
- **Stricter Force Proxy enforcement**: Added fail-closed safeguards so recording and URL resolution never fall back to a direct connection when Force Tor or Force Custom Proxy is enabled
- **Resolver ignoring custom proxy**: URL resolver now honors the custom proxy's protocol (SOCKS4/5, HTTP) and authentication credentials instead of falling back to direct
- **Digest auth hardening**: cnonce is now generated with SecureRandom, and the nonce count (`nc`) is properly incremented per request instead of being hardcoded
- **DASH DoS cap**: Capped SegmentTimeline `repeatCount` values to prevent a malicious manifest from consuming unbounded memory

### Fixed
- **HLS detection**: HLS streams are now detected based on content instead of trusting the URL extension, so streams are identified correctly even when the extension is misleading #442

### Localization
- Translated 15 missing strings across all 16 supported locales



## [1.7.0]

### Added
- **Full HLS stream and recording support**: Full HLS (HTTP Live Streaming) playback and recording support via media3-exoplayer-hls, with recordings saved through MediaStore
- **Full fMP4/CMAF stream and recording support**: Added fMP4/CMAF segment support for both DASH and HLS streams 
- **Tor auto-detection**: The app now automatically detects if a Tor SOCKS5 proxy is already running on port 9050 (e.g. from InviZible Lite or Orbot) and connects through it without needing to manually press connect

### Fixed
- **Metadata delay**: Metadata now sets immediately instead of waiting behind cover art load

### Security
- **Cover art lockscreen leak**: Fixed SecureImageLoader bypassing cover art disabled checks on the lockscreen: album art could still appear on the lock screen when cover art was disabled in settings

### UI/UX Improvements
- Show default radio icon in miniplayer and now playing screen when cover art is disabled instead of blank space
- Cleaned up dead recording code


## [1.6.5]

### Added
- **Custom genre tagging**: You can now type custom genres in the Add/Edit Radio Station dialog instead of being limited to the preset list
- **Clearnet over Tor fallback for Radio Registry API in force Tor mode**: Since Tor uptime is not 100%, added a clearnet-over-tor fallback. This means it will call the .onion, if that fails, it will use the clearnet API, but everything is accessed over Tor. Previously there was no fallback — if the .onion failed to load, no stations loaded

### Fixed
- **Cover art scaling**: Fixed placeholder cover art icon appearing small in mini player and now playing screen
- **Genre display**: Fixed radio registry browse showing network prefix in genre labels

### UI/UX Improvements
- Migrated dialogs, popups, layouts, and widgets from default Android/AppCompat to Material 3 design
- Genre filter dialogs now use radio button selection


## [1.6.4]

### Improved
- **Sleep timer slider UI**: New slider-based sleep timer with preset options (5, 10, 15, 30, 45, 60 minutes) 
### Changed
- **Import stations API**: Import now downloads all stations (including offline/dead) via bulk download endpoint, instead of just online stations
### Fixed
- **Like button race condition**: Fixed sync issues between station list, mini player, and now playing screen where like status could become inconsistent
- **Cover art sizing**: Fixed radio icon shrinking occasionally in now playing screen and miniplayer cover art views

### Localization
- Added sleep timer translations to all 16 languages

## [1.6.3]

### Added
- **Updated Privacy station genre filter**: Genre filtering for Tor/I2P stations now properly uses Radio Registry's genre list
- **Updated Radio Registry-only browse mode**: Full search and filter UI when Radio Browser API is disabled
- **Updated Translations**

### Fixed
- **"All Stations" in privacy mode**: Now correctly loads all privacy stations instead of switching to clearnet
- **Privacy mode refresh**: Refresh action now stays in privacy mode when viewing Tor/I2P stations

### UI/UX Improvements
- Unified search and filter UI across all browse modes for consistent experience
- Added debounced search input with "Searching..." indicator for privacy stations
- Added results count display in privacy station browse mode


## [1.6.2]

### Added
- **Security tests**: Tests verifying privacy and security guarantees
- **API disable options**: Completely disable Radio Browser API + Radio Registry API for maximum privacy
- **Cover art disable option**: Prevent artwork loading to reduce network fingerprinting

### UI/UX Improvements
- Added like option to the Now Playing Screen


## [1.6.1]

### Added
- **Privacy Stations carousel now loads in parallel** Switched from loading Tor stations, then I2p, to both at the same time. 

### Changed
**Radio Registry API URL:** Updated Radio Registry API Url to the current Tor master url. This change exists because the API now utilizes Onionbalance, which is a load-balancing way of hosting Tor services, offering better reliability. 

## [1.6.0]

### Added
- **Dynamic API for I2P/Tor stations**: Privacy station lists now fetch live from Radio Registry API instead of using hardcoded bundled files
- **Online-only station filtering**: Import now only shows currently online stations, eliminating dead/stale streams

### Changed
- **Removed bundled station fallbacks**: Station import no longer falls back to outdated bundled JSON files
- **API-first architecture**: All privacy station imports now use Radio Registry API with proper error handling

### Fixed
- **PLS format detection**: Fixed bug where PLS playlist files were incorrectly identified as JSON format
- **Threading crash**: Fixed crash when loading privacy stations due to incorrect thread context
- **Cover art privacy**: Privacy station cover art now properly routes through Tor proxy when Tor is enabled
- **Station count sync**: Fixed mismatch between settings display and import dialog station counts
- **Import reliability**: Simplified API calls to match documented endpoint format for better stability

### UI/UX Improvements
- Updated playback translations to reflect dynamic API usage
- More accurate station descriptions in import dialog
- Better error messages when API fetch fails

## [1.5.2]

### Fixed
- **Tor/I2P streams loading as clearnet streams:** Fixed a bug where loading I2P/Tor streams in an alternative way (via the browse tab's genre chip list) would load them as clearnet streams. This is not a leak - if you were in Force Tor mode you would actually be able to load the Tor streams, as in Force Tor mode, it routes all streams, including clearnet (which the tor streams were incorrectly labeled as). 

### UI/UX Improvements
- **Improved Toast messages and disable option:** Added debounce for some messages, improved the Toast Diable option
- **Metadata fix:** For the list of Tor/I2P streams via the Browse tab's genre chip list: The stations now have the (genre) · Tor or (genre) · I2P like they do via the import option of Tor/i2p streams when you add them to library


## [1.5.1]

### Fixed
- **Browse tab add/remove buttons not updating after add/delete cycle:** Fixed a bug where the + button and heart icon in the browse tab would stop working correctly after adding and then removing a station. 
- **Browse tab not syncing with library changes:** Fixed another bug where deleting a station from the library tab wouldn't update the browse tab's button states. Now when returning to the browse tab, the saved/liked state is refreshed to reflect any changes made elsewhere.


## [1.5.0]

### Added
- **DNS protection system**: Force Tor and Force Custom Proxy modes now route all DNS queries through the proxy instead of leaking to system/ISP DNS
- **Comprehensive DNS leak tests**: Added 47 unit and integration tests to verify DNS protection and leak prevention across all proxy modes
- **Enhanced toast notifications**: Added informative messages for Force Tor/Proxy blocks, I2P proxy availability, and connection failures
- **SOCKS4 DNS warning**: Added UI warning in proxy configuration explaining SOCKS4 DNS limitations and recommending SOCKS5

### Fixed
- **Cover art privacy leak**: SecureImageLoader now properly blocks image loading from mid-session disconnection clearnet fallback and checks proxy availability before each request to catch mid-session disconnections
- **Playback UI sync**: Play/pause button now syncs when playback stops via headphone disconnect, audio focus loss, or notification actions

### UI/UX Improvements
- Replaced misleading "Leak Warning" with "Tor Required" (orange) when Force Tor mode/Force custom proxy mode blocks streams
- Improved search experience with 800ms debounce, "Searching..." indicator, and instant search on Enter
- Added more user-friendly toast messages
- Added Toast Disable option in Settings (important toast messages still display)

### Localization
- Updated all translation strings
    
    

## [1.4.5]

### Added
- **Auto-pause on Bluetooth disconnect**: Radio now automatically pauses when Bluetooth audio devices disconnect

### Fixed
- **API server resolution**: Fixed intermittent "Unable to resolve host" errors when browsing stations. The app now dynamically discovers available Radio Browser API servers instead of relying on a static list that could become stale.

### Other
- Updated I2P station list with additional station
## [1.4.4]
- **Fix Tor/I2P Loading in forceCustomProxyExceptTorI2P mode**
- **Updated Tor station**: Updated Tor address in bundled Tor radio station list
- **UI/UX Improvements**
## [1.4.3]

### Added
- **Android 7 fallback icons support**: Android 7.x (API 24-25) now uses PNG files from mipmap-{density}/ folders

## [1.4.2]

### Fixed
- **Tor state UI sync**: Auto-enable Tor preference when Tor connectivity is detected
- **Search & browse filtering**: Multiple filters now properly combine in API requests
- **UI layout**: Record and volume buttons no longer cut off in landscape mode

### Other
- Added privacy policy for Play Store compliance
- Updated assets and UI graphics

## [1.4.1] 

### Fixed
- Disable decryption bug

## [1.4.0]

### Added
- Dynamic station counts in import dialog (no more hardcoded values)
- Privacy notice translations for Tor and custom proxy settings
- Import UX improvements for I2P/Tor stations with privacy notices

### Changed
- Switched from Orbot to InviZible Pro for Tor integration as Invizible Pro proxy mode is easier to set up. 
- Simplified now playing loading animations with spinners
- Removed background color from station count bar for cleaner UI
- API now uses hidebroken=true to only show working stations in counts

### Fixed
- InviZible Pro Play Store link and package name
- All stations not showing full list
- Station loading limit (checks API response size before filtering)
- Pause between songs on radio streams

## [1.3.0]

### Added
- Skeleton screen loading animation to browse tab
- Content-Aware Loading design to Now Playing screen
- I2P and Tor genre chips to browse screen
- EDM to hardcoded genre chips
- All Stations category to show all filtered results
- Intelligent filter logic so filters respect each other
- Hero card carousels replacing country/language chips
- Browse tab redesign with discovery/results modes
- Intelligent horizontal swipe for tab navigation
- I2P and Tor tags to curated station cards

### Changed
- Dynamic miniplayer padding across all screens
- Improved horizontal swipe detection with velocity threshold
- Carousel-style touch handling for genre chips

### Fixed
- Metadata and title spacing consistency in Now Playing screen
- Tor status not syncing in settings when returning from other tabs
- Unlike button not working on browse cards
- Unlike button to update UI immediately
- Library station order and filter button visibility
- Hip Hop and other genre chips showing 0 stations
- I2P and Tor chips showing random unrelated stations
- Genre chips touch handling
- Category filter chip showing genre name instead of sort option
- Duplicate genre filter chips in browse results
- Search text display and cutoff in results mode
- Search bar cropping in browse results mode
- Browse screen scroll issues
- Unresolved reference errors in BrowseStationsFragment
- Heart and menu icons centering in library screen

### Localization
- Complete translations across 16 languages
- Localized carousel titles and browse strings
- Localized all hardcoded English text throughout the app

## [1.2.0]

### Added
- JSON import support for various playlist formats

### Fixed
- Signed APK crash by adding SQLCipher ProGuard rules
- App lock requiring re-authentication on UI theme changes
- ANR with database encryption
- Browse search+filter, app lock speed, streaming, and HTTP images
- Listening connection drops when phone is idle

## [1.1.0]

### Added
- Database encryption with SQLCipher (password-derived)
- App lock support with biometric authentication
- Global proxy support with Digest authentication
- Language switcher setting option
- Classic theme matching app icon colors as new default
- 16 language translations:
  - Arabic, Burmese, Chinese (Simplified), Farsi
  - German, Japanese, Korean, Portuguese
  - Russian, Spanish, Turkish, Ukrainian, Vietnamese
  - Hindi, Italian, French

### Changed
- Optimized app lock performance (skip SQLCipher overhead when encryption disabled)

### Fixed
- Database encryption crashes (multiple fixes for Room LiveData queries, SQLCipher)
- Background state loss (persist currently playing station)
- Critical memory leaks and security issues in proxy/database
- Theme color selection (added Classic as default, restored Blue option)
- Tor icon display and Force Tor mode UX
- Genre search translations in Browse and Library tabs
- Equalizer in SettingsFragment
- Tor status translations and contentDescription accessibility
- Nullable String type mismatches

## [1.0.0]

Initial release of deutsia radio.

### Features
- Stream internet radio stations via clearnet, I2P, and Tor networks
- Browse and search thousands of radio stations
- Save favorite stations to library
- Now Playing screen with station artwork and metadata
- Background playback with media controls
- Multiple theme color options
- Proxy configuration for I2P and Tor
