# Offline Talk

**Walkie-talkie, chat & find friends without internet.**

Offline Talk is a push-to-talk walkie-talkie for Android that works without mobile network, internet or SIM card. Phones talk to each other directly over Wi-Fi: one phone starts a hotspot, the others scan its QR code, and everyone holds the big button to talk. For people close together there is also a **group video call**, and for crowds (a fun fair, a festival, a trek) a **people finder** with an offline map and a **group chat** with voice messages, all still without internet.

## Features

- **Hold to talk**, like a real walkie-talkie. Everyone else on the channel hears you through the loudspeaker (or headphones); music is turned down meanwhile.
- **No internet needed**: tap **Hotspot** on one phone. It makes its own Wi-Fi network and shows an invite QR code. Other phones tap **Scan** and join the hotspot and channel in one step. A shared Wi-Fi (camp, home, office) works too, and so does a phone's normal hotspot: **Scan** also reads the standard Wi-Fi QR code from the hotspot settings.
- **16 channels.** The channel list shows how many people are on each one.
- **Private channels**: enter or generate a code like `K7QM-4XHT-PR9W`. Only phones with the same code hear you, and everything is encrypted. Share the code by reading it out or with **Invite**.
- See who is on your channel and who is talking. When someone talks, the channel is busy until they release the button, just like a radio.
- **Roger beep** at the end of each message, and a short tone when you start talking (can be turned off).
- Keeps listening with the screen off or in another app. The notification shows who is talking and has **Turn off**.
- A wired headset's button works as the talk button. Optionally the volume keys too (**⋮ → Volume keys talk**).
- Messages stop after 2 minutes, so a button pressed in a pocket can't block the channel.
- **Group call** on the channel: tap **Start call** (or **Join call** when someone already started one). Up to 6 people talk at once, like a phone call, with echo cancellation and video. Buttons to mute, turn the camera off, switch cameras, choose loudspeaker or earpiece, and leave. Without a camera permission you join with sound only.

The app has three tabs: **Radio** (the walkie-talkie and the call), **People** and **Chat**.

### People: finding each other in a crowd

- Everyone on the channel shares their **GPS position** (menu **⋮ → Share my location**). GPS needs no internet or mobile network; without internet the first position can take a minute or two outdoors.
- The **List** shows each person with an **arrow that points the way**, turned by the phone's compass, and the distance ("45 m NE"), how accurate and how old the position is, and their battery.
- The **Map** shows everyone's dot and name on an offline map (OpenStreetMap). While you have internet, move the map to your area and tap **Download this area** (up to a city). Only one person needs to: the others tap **Get map from …** and copy it over the hotspot.
- **Ring**: makes someone's phone ring loudly as an alarm, vibrate and flash its torch for 30 seconds, for the last few metres in a crowd. Their notification says who is looking for them.
- **Beyond the Wi-Fi**: phones pass positions and ring requests to each other over **Bluetooth**, up to 3 steps, so people out of the hotspot's range still show up (marked "via Bluetooth"). People heard earlier but out of reach now show their last position and when it was.
- **How close**: hearing someone's phone directly over Bluetooth shows "Very close", "Close by" or "In Bluetooth range", which helps indoors where GPS is poor.
- **Precise distance**: phones that support Wi-Fi RTT (Wi-Fi Aware with round-trip timing, for example many Pixels) measure the distance between them to about 1 to 2 m, without GPS. Other phones fall back to GPS and Bluetooth.

### Chat: an offline group chat

- Text and **voice messages** (hold the microphone button, up to 2 minutes) to everyone on the channel, with history kept for a week.
- People who are out of range get the messages when they come back. Phones compare short summaries of their messages and send each other what is missing, so a message also travels with people who walk between groups.
- A notification shows new messages while the chat isn't open.

## Range

Each phone must be within Wi-Fi range of the hotspot phone: about **30 to 100 m in the open**, less through walls and trees. Keep the hotspot phone in the middle of the group, and hold phones up rather than in a pocket. Voice is not passed on from phone to phone, so the walkie-talkie's range can't be extended by adding phones; Android phones generally can't host a hotspot and join another one at the same time. Positions and ring requests do go further: over Bluetooth, each step reaches about 10 to 50 m (less in a dense crowd), up to 3 steps.

Calls need a much stronger signal than the walkie-talkie: video works best within about 10 to 40 m of the hotspot phone. Farther away the picture gets blurry and then stops, while the walkie-talkie still works.

## How it works

Phones send small UDP packets on port 47474. Every phone says "hello" every two seconds (its name and channel) by broadcast and directly to the phones it knows, and passes on the addresses it knows. When a network blocks broadcasts, it also asks every address nearby directly, so everyone is found. Voice is sent directly to each phone on the same channel, because Wi-Fi retries direct packets but not broadcasts.

Speech is recorded at 16 kHz with Android's voice processing (noise suppression), sent in 40 ms frames using G.711 μ-law (about 130 kbit/s per listener), and put back in order with a short jitter buffer on the receiving phone.

On a phone that joined a Wi-Fi without internet, the radio, chat and map sharing are tied to that Wi-Fi, because Android would otherwise send through mobile data (during a call, the whole app is).

**Positions** travel in the hello: person ID (random, kept across restarts), latitude and longitude, accuracy, age, chat summary and battery, about 40 bytes. **Bluetooth relay** messages fit an ordinary 24-byte advertisement: channel, person, a 16-bit time (from GPS time), position, and on private channels a 4-byte check, with the rest encrypted (AES-CTR). Each phone takes turns advertising its own position, the positions it knows from Wi-Fi and those it heard over Bluetooth, and raises the hop count when passing one on. **Chat** messages and summaries of message IDs go over TCP like the call set-up; voice messages are AAC at 24 kbit/s. Maps are MapLibre's offline database, copied between phones on TCP port 47475.

**Group calls** use [WebRTC](https://webrtc.org), the open-source engine behind most video calling. Every two phones in the call are connected directly (the one with the lower random ID calls the other), so with 6 people each phone sends 5 streams. The hello message says who is in the call and whose camera is on. The call set-up (WebRTC offer and answer, a few kilobytes) goes over a short TCP connection on the same port 47474, and only once all of the phone's local addresses are in it, so no internet or STUN server is needed. Video is 640×480 at 15 frames per second, with less data per person as more people join (900 down to 300 kbit/s), and WebRTC lowers the quality further when the signal is weak. The camera only runs while the app is on screen; in the background the call goes on with sound.

## Privacy and security

No ads, no analytics, no tracking and no logging. The app never contacts any server; it only talks to phones on the same local network or hotspot.

- The microphone is only on while the talk button is held, while recording a voice message, or while you are in a call.
- **Public channels are not encrypted**: anyone on the same Wi-Fi with this app (or a network sniffer) can listen, read the chat and see shared positions, and anyone nearby with a Bluetooth scanner can read the positions passed on over Bluetooth. Use a private channel for anything personal, and when sharing your location.
- **Private channels**: the code is stretched with PBKDF2-HMAC-SHA256 (100,000 rounds) into a key. Every packet after the header is encrypted with AES-256-GCM; the header (channel and sender) is authenticated, so packets can't be read, changed or faked without the code, and repeated copies are dropped. Phones on other channels only see that someone is on some private channel, not their name. Chat messages, positions and Bluetooth relay messages are encrypted too (Bluetooth with AES-CTR and a short 4-byte check, as an advertisement has little room). A generated code has 60 bits of randomness; a short typed code can be guessed by someone who recorded the traffic, so prefer **New code**.
- **Calls** are always encrypted by WebRTC (DTLS-SRTP), with keys made for each call. On a private channel the call set-up is encrypted with the channel's code too, so only phones with the code can join and nobody can sit in between. On a public channel anyone on the same Wi-Fi with this app can join the call, and someone controlling the network could intercept it.
- Your position is only shared while **Share my location** is on, and only with phones on your channel (and the Bluetooth relay). It is never stored on other phones beyond 6 hours, nor sent to any server.
- Names, positions and chat are only sent to the local network and nearby phones.
- Android backup and device-to-device transfer are turned off, so private channel codes and the chat never leave the phone.

Permissions: microphone (talking, voice messages and calls), camera (scanning an invite QR code, and video in calls while the app is on screen), location (sharing your position with the group; also required by Android for hotspots and Wi-Fi joining), nearby Wi-Fi devices (hotspot, joining a Wi-Fi, precise distance on Android 13+), Bluetooth scan, advertise and connect (relay and closeness; scans are never used for location), vibration (ringing), changing audio settings (call audio and loudspeaker), network access, Wi-Fi state and multicast (to find other phones), notifications and a foreground service (to keep listening and sharing with the screen off).

## Limitations

- Android only, on phones with ARM processors (nearly all phones). iPhones can't join this kind of group.
- One person talks at a time. If two start at the very same moment, the others hear whoever was first, and the two talking don't hear each other.
- Calls: at most 6 people, and best close to the hotspot phone. Each phone sends its video to everyone else, so calls use a lot of battery and the phones get warm. Walkie-talkie messages from people not in the call aren't heard during a call.
- GPS is accurate to about 3 to 10 m outdoors, worse next to tall rides and buildings, and poor indoors. Indoors, use Bluetooth closeness, precise distance (on supporting phones) and **Ring**.
- The compass needs the phone held flat-ish and away from metal; if the arrow seems wrong, move the phone in a figure-eight to calibrate it.
- Precise distance only works when both phones support Wi-Fi Aware RTT, and may pause while a phone hosts the hotspot. It gives distance, not direction.
- Bluetooth relay carries positions and rings only, not names (a person first heard over Bluetooth shows as "Someone" until their phone is on the same Wi-Fi), and not voice or chat. Bluetooth advertising isn't supported on some older phones.
- Chat history is kept for 7 days, and only the last 2 days are kept in step between phones. Voice messages are up to 2 minutes.
- Map downloads need internet, and come from OpenFreeMap's free servers. A whole city at street level can be a few hundred MB.
- Sharing your position and Bluetooth keep running with the screen off (as long as the radio is on), which uses more battery. Turn either off in the menu.
- The APK is about 20 MB, mostly WebRTC (calls) and MapLibre (maps), for ARM phones only.
- The hotspot needs Android 8 or newer and has no internet; some phones drop their own Wi-Fi connection while it is on. If the phone's normal hotspot is on, let the others join that instead.
- The hotspot phone uses the most battery, and keeping Wi-Fi awake for listening uses more battery than usual. Use **Turn off** when you don't need it.
- Joining a Wi-Fi from a QR code asks for confirmation on Android 10 and newer, and the connection lasts while the radio is on. If it fails, join the Wi-Fi in Settings and scan again.
- Some Wi-Fi networks isolate devices from each other (guest networks, "AP isolation"). Then phones can't hear each other; use a phone's hotspot instead.
- While a VPN covers Offline Talk, Android may block what other phones send. The app shows a warning; exclude Offline Talk in the VPN app (in PrivacyShield or Rethink: **Apps → Offline Talk → Exclude**).
- No Bluetooth headset microphone for the walkie-talkie yet, and no talking from the notification or lock screen.

## Download / build

The app is built by GitHub Actions ([`.github/workflows/android.yml`](.github/workflows/android.yml)) on every push to `main`, or manually from the **Actions** tab (**Android Build** → **Run workflow**).
Only a signed release build is made: minified, without logging, and not debuggable. No debug or unsigned APK is ever built; the build fails if the key is missing.
It is signed with the Offline Talk release key, stored only as GitHub Actions secrets (`OFFLINETALK_KEYSTORE_BASE64`, `OFFLINETALK_KEYSTORE_PASSWORD`, `OFFLINETALK_KEY_ALIAS`), so every new build installs as an update.
Download the newest signed APK from [OfflineTalk.apk](https://github.com/jayveerraj/OfflineTalk/releases/latest/download/OfflineTalk.apk).

## Credits

- [WebRTC](https://webrtc.org) by the WebRTC project authors (BSD-3-Clause), in the Android build by [webrtc-sdk](https://github.com/webrtc-sdk/android), for group calls.
- [MapLibre Native](https://github.com/maplibre/maplibre-native) (BSD-2-Clause) for the offline map; map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors (ODbL), tiles and style by [OpenFreeMap](https://openfreemap.org) and [OpenMapTiles](https://openmaptiles.org).
- [ZXing](https://github.com/zxing/zxing) (Apache-2.0) for making QR codes, and [ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded) by JourneyApps (Apache-2.0) for scanning them.
- [Material icons](https://github.com/google/material-design-icons) by Google (Apache-2.0) for the icons inside the app.

## License

GPL-3.0, see [LICENSE](LICENSE).
