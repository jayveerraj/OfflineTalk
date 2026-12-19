# WalkieTalkie

A push-to-talk walkie-talkie for Android that works without mobile network, internet or SIM card. Phones talk to each other directly over Wi-Fi: one phone starts a hotspot, the others scan its QR code, and everyone holds the big button to talk. For people close together there is also a **group video call**, still without internet.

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

## Range

Each phone must be within Wi-Fi range of the hotspot phone: about **30 to 100 m in the open**, less through walls and trees. Keep the hotspot phone in the middle of the group, and hold phones up rather than in a pocket. Messages are not passed on from phone to phone, so the range can't be extended by adding phones; Android phones generally can't host a hotspot and join another one at the same time.

Calls need a much stronger signal than the walkie-talkie: video works best within about 10 to 40 m of the hotspot phone. Farther away the picture gets blurry and then stops, while the walkie-talkie still works.

## How it works

Phones send small UDP packets on port 47474. Every phone says "hello" every two seconds (its name and channel) by broadcast and directly to the phones it knows, and passes on the addresses it knows. When a network blocks broadcasts, it also asks every address nearby directly, so everyone is found. Voice is sent directly to each phone on the same channel, because Wi-Fi retries direct packets but not broadcasts.

Speech is recorded at 16 kHz with Android's voice processing (noise suppression), sent in 40 ms frames using G.711 μ-law (about 130 kbit/s per listener), and put back in order with a short jitter buffer on the receiving phone.

On a phone that joined a Wi-Fi without internet, the app is tied to that Wi-Fi, because Android would otherwise send through mobile data.

**Group calls** use [WebRTC](https://webrtc.org), the open-source engine behind most video calling. Every two phones in the call are connected directly (the one with the lower random ID calls the other), so with 6 people each phone sends 5 streams. The hello message says who is in the call and whose camera is on. The call set-up (WebRTC offer and answer, a few kilobytes) goes over a short TCP connection on the same port 47474, and only once all of the phone's local addresses are in it, so no internet or STUN server is needed. Video is 640×480 at 15 frames per second, with less data per person as more people join (900 down to 300 kbit/s), and WebRTC lowers the quality further when the signal is weak. The camera only runs while the app is on screen; in the background the call goes on with sound.

## Privacy and security

No ads, no analytics, no tracking and no logging. The app never contacts any server; it only talks to phones on the same local network or hotspot.

- The microphone is only on while the talk button is held, or while you are in a call.
- **Public channels are not encrypted**: anyone on the same Wi-Fi with this app (or a network sniffer) can listen. Use a private channel for anything personal.
- **Private channels**: the code is stretched with PBKDF2-HMAC-SHA256 (100,000 rounds) into a key. Every packet after the header is encrypted with AES-256-GCM; the header (channel and sender) is authenticated, so packets can't be read, changed or faked without the code, and repeated copies are dropped. Phones on other channels only see that someone is on some private channel, not their name. A generated code has 60 bits of randomness; a short typed code can be guessed by someone who recorded the traffic, so prefer **New code**.
- **Calls** are always encrypted by WebRTC (DTLS-SRTP), with keys made for each call. On a private channel the call set-up is encrypted with the channel's code too, so only phones with the code can join and nobody can sit in between. On a public channel anyone on the same Wi-Fi with this app can join the call, and someone controlling the network could intercept it.
- Names are only sent to the local network.
- Android backup and device-to-device transfer are turned off, so private channel codes never leave the phone.

Permissions: microphone (only while talking or in a call), camera (for scanning an invite QR code, and for video in calls while the app is on screen), changing audio settings (call audio and loudspeaker), network access, Wi-Fi state and multicast (to find other phones), notifications and a foreground service (to keep listening with the screen off), and nearby Wi-Fi devices (Android 13+) or location (Android 8–12, which ties hotspots and Wi-Fi joining to it; never used for location) only when you start a hotspot or join a Wi-Fi from a QR code.

## Limitations

- Android only, on phones with ARM processors (nearly all phones). iPhones can't join this kind of group.
- One person talks at a time. If two start at the very same moment, the others hear whoever was first, and the two talking don't hear each other.
- Calls: at most 6 people, and best close to the hotspot phone. Each phone sends its video to everyone else, so calls use a lot of battery and the phones get warm. Walkie-talkie messages from people not in the call aren't heard during a call.
- The APK is about 11 MB, nearly all of it WebRTC for calls.
- The hotspot needs Android 8 or newer and has no internet; some phones drop their own Wi-Fi connection while it is on. If the phone's normal hotspot is on, let the others join that instead.
- The hotspot phone uses the most battery, and keeping Wi-Fi awake for listening uses more battery than usual. Use **Turn off** when you don't need it.
- Joining a Wi-Fi from a QR code asks for confirmation on Android 10 and newer, and the connection lasts while the radio is on. If it fails, join the Wi-Fi in Settings and scan again.
- Some Wi-Fi networks isolate devices from each other (guest networks, "AP isolation"). Then phones can't hear each other; use a phone's hotspot instead.
- While a VPN covers WalkieTalkie, Android may block what other phones send. The app shows a warning; exclude WalkieTalkie in the VPN app (in PrivacyShield or Rethink: **Apps → WalkieTalkie → Exclude**).
- No Bluetooth headset microphone for the walkie-talkie yet, and no talking from the notification or lock screen.

## Download / build

The app is built by GitHub Actions ([`.github/workflows/android.yml`](.github/workflows/android.yml)) on every push to `main`, or manually from the **Actions** tab (**Android Build** → **Run workflow**).
Only a signed release build is made: minified, without logging, and not debuggable. No debug or unsigned APK is ever built; the build fails if the key is missing.
It is signed with the WalkieTalkie release key, stored only as GitHub Actions secrets (`WALKIETALKIE_KEYSTORE_BASE64`, `WALKIETALKIE_KEYSTORE_PASSWORD`, `WALKIETALKIE_KEY_ALIAS`), so every new build installs as an update.
Download the newest signed APK from [WalkieTalkie.apk](https://github.com/jayveerraj/WalkieTalkie/releases/latest/download/WalkieTalkie.apk).

## Credits

- [WebRTC](https://webrtc.org) by the WebRTC project authors (BSD-3-Clause), in the Android build by [webrtc-sdk](https://github.com/webrtc-sdk/android), for group calls.
- [ZXing](https://github.com/zxing/zxing) (Apache-2.0) for making QR codes, and [ZXing Android Embedded](https://github.com/journeyapps/zxing-android-embedded) by JourneyApps (Apache-2.0) for scanning them.
- [Material icons](https://github.com/google/material-design-icons) by Google (Apache-2.0) for the icons inside the app.

## License

GPL-3.0, see [LICENSE](LICENSE).
