# SoYes for Android · 3.6.0

**[Download SoYes 3.6.0 for Android](https://github.com/smartdevuk/Wave/releases/download/v3.6.0/SoYes-3.6.0.apk)** · [Checksums](downloads/SHA256SUMS) · [Back to the project](README.md)

[First listen](#first-listen) · [Rooms and scenes](#rooms-and-scenes) · [Video sync](#video-sync) · [YouTube](#watch-youtube-in-soyes) · [Android media controls](#android-media-controls) · [Stream phone audio](#stream-phone-audio) · [Sonos](#sonos) · [Podcasts](#podcasts) · [Music](#music) · [Plex](#using-plex) · [Troubleshooting](#testing-on-your-phone)

## Install or update

**Already on 3.1 through 3.5.1?** Open the signed 3.6.0 APK and choose **Update**. It keeps your settings, playlists, podcasts and history. On 3.0.0, keep your original installation. SoYes 3.6.0 uses a different app ID and signing key and runs alongside 3.0.0 with separate data. To tell the two icons apart, open **Settings & help → About SoYes** and check the version. Both apps control the same speakers, so a change to a real group or queue is shared. Close the other app before starting a stream.

Download the APK on a phone or tablet running Android 10 or later. Open it in your browser’s downloads or the Files app. On a first install, choose **Install**. If Android asks, allow the app you used to open the APK to install it. You can turn that permission off again afterwards.

When updating within the same edition, open the new APK and choose **Update**. Leave the existing app installed to keep your playlists, play counts, subscriptions, downloads and Plex preferences.

If the update fails, check the APK against the published [SHA-256 checksums](downloads/SHA256SUMS). An independently signed build cannot update a release signed with a different key. Keep the existing app and its data until you have a compatible update. OPML exports preserve subscriptions only.

The distribution keeps the Android ID `uk.smartdev.wave.preview` and its own signing certificate. Its SHA-256 fingerprint is `8129720606ad3adf8c6747a578176a51712c6c31c7def5d59c63a8a5380e628c`. The file checksum is different and is published with each build.

## First listen

SoYes controls an existing Sonos system. Use the official Sonos app to set up new speakers, manage services and install firmware updates.

1. Connect your phone to the same trusted home Wi-Fi as your speakers. SoYes discovers rooms automatically. If discovery fails, choose **Enter speaker IP** and supply the private IPv4 address of one player.
2. Open **Sonos**. If music is already playing, tap the room name and use **Choose group** to select the room you want to control. Start at a low volume.
3. To start something new, open **Music**, check the destination at the top and tap a genre under **Quick Play** or search for a song. SoYes uses your Sonos music library by default. You can also open **Podcasts** and select a room under an episode.
4. When playback starts, SoYes opens **Sonos**. Tap the room name to bring in another room or change just its volume. Drag the waveform to seek. Hold a library song in the queue to save it to a playlist.

[See the player](media/sonos.png) · [Group rooms](media/rooms.png) · [Save a song](#playlists) · [Set up waveforms](#sonos-waveforms) · [Browse with Plex](#using-plex)

## Rooms and scenes

On a phone, open the room name on **Sonos** for the mixer. On **Stream**, scroll to the rooms. At 740 dp of window width or more the mixer stays visible beside the current tab. Rotate a tablet or widen a split window to make space.

- **Choose group** opens **Around the house**. Tap a group to control it, or use the button beside it to play or pause without changing your selection. **Pause all** asks before acting. Radio can stop. A room changing source or group during the action may be skipped. Some TV and live sources have limited controls.
- **Quiet for a moment** lowers each audible room in the selected group to roughly a third of its own level. **Restore volume** leaves changed, moved and muted rooms alone. The temporary settings last while this copy of SoYes is running.
- **Scenes → Save current group as a scene** remembers rooms and levels on this device. Optionally choose a Sonos favourite, adjust bass and treble or set a sleep timer. Pick a name and save. Open it again for a summary, then choose **Run scene** or **Edit**. Review the levels first. Applying a scene can raise levels, move rooms, separate extra rooms and change playback. Existing mutes stay in place. If a speaker drops out, check the group before retrying.
- A **room preset** is still available under the bookmark. Use a preset when only membership matters.

## Android media controls

Start playback in SoYes, then swipe down from the top of your screen. Look for **SoYes** in notifications or the media panel near Quick Settings. Expand the card for more controls. Android decides which buttons fit in the compact view and which details appear on your lock screen.

* **Sonos and Plex music** — Tap previous, play or pause, or next. Drag the progress bar to seek when the song has a known duration. The card shows the room, group size, volume and cover when available. Tap the card to return to the **Sonos** tab.
* **Sonos volume** — Use the speaker − and + buttons to change the whole playing group in steps of two. Android can also send the phone’s physical volume keys to this player. Check the room name and percentage for feedback. To change a single speaker in a group, tap the card and open **Rooms**.
* **Podcasts** — Play or pause and move between episodes. If there’s no previous episode, the left button jumps back 15 seconds. If there’s no next episode, the right button jumps forward 30 seconds. For a podcast on Sonos, expand the playing card for speaker volume and pause to reveal Stop. Podcasts playing locally use phone media volume.
* **Radio** — Pause stops the station and Play reconnects. A live station has no track list or seek bar.
* **Live phone sharing** — Use the original player’s notification for play, pause and track changes. Expand SoYes’s sharing notification for Sonos volume, phone mute and Stop. Enable SoYes notifications in Android settings to see this separate sharing notification.

SoYes follows the last group you started controlling through its player. Switching to a new source such as TV releases the old controls. On a long pause or network interruption the music card may disappear. Resume the queue from SoYes to bring it back. The media card works with listening history turned off.

## Stream phone audio

For audio from another Android app, open **Stream**. Music from your library and podcasts sent directly to Sonos work without starting a phone stream.

1. Check that your phone and speakers are on the same trusted Wi-Fi and start with the room volume low.
2. Tap the destination below **Phone audio** to choose a room or an existing Sonos group. **Main** is the room that receives the stream. Tap **+** to add a room or the tick to remove one. Grouping takes effect immediately, including in the Sonos app. Groups stay together when you stop.
3. Choose **Start streaming**. This replaces playback on the selected group. Approve Android audio and sharing prompts. Choose the entire screen if offered. Notification permission gives you a Stop control while another app is open.
4. Open your usual player and press play. Wait a few seconds. If the phone also plays, tap **Mute phone** beside the destination or in the stream notification. Check the SoYes meter. This changes phone media volume independently of the room. Tap **Unmute phone** to restore. Automatic phone muting is off by default.
5. Change room levels with their sliders. **Group volume** appears for two or more rooms. Tap **Stop streaming** or use the notification to end capture. Stop first to switch the main room. Only the non-main rooms can be removed while live.

A stereo pair or a Beam with bonded surrounds is a single Sonos room. SoYes leaves those bonds intact. If another room leads a different multi-room group, select that group and remove its other rooms before adding its main room here. Speakers must be in the same household and compatible Sonos system to group together.

### Stream shortcuts

* Tap the bookmark beside **Rooms** to save the current group with a name, apply a preset, or restore a previous selection when available. Presets store the main room and membership only. SoYes checks availability first. If a room goes offline during a change, refresh and check membership.
* Tap a room’s speaker icon to mute it. During a stream the phone volume keys control the selected group with SoYes open. You can also control a podcast sent directly to a room. Android may give the keys to another app in the background. A short message names the target and its percentage when SoYes handles the buttons. The active notification shows the level even when Android limits pop-ups. Allow notifications for SoYes.
* Tap the graph to switch between the waveform and frequency spectrum. Tap the signal bars for the speaker response time. This measures control requests. Audio buffering adds a separate delay.
* The sliders icon opens **Settings & help**. **Auto-mute phone** waits for a live stream with an audio signal, then tries to mute phone media. SoYes releases that mute on stop or if capture immediately goes silent. Check this behaviour on your device. **Add Quick Settings tile** adds a shortcut to start and stop a stream. Allow sharing when Android asks.
* The clock offers 15, 30, 45 or 60 minutes. Check the target at the top of the dialog. The timer can end a phone stream, pause SoYes’s podcast player or set a timer on the speaker. A separate source app may keep playing on the phone after streaming stops.

## Check for updates

Open **Settings & help → Updates → Check for updates**. The app checks GitHub for the latest published Android version. Enable **Check daily while SoYes is open** for optional automatic checks. The setting starts off. A mint Settings icon and **Update available** in the menu indicate a newer version.

Choose **View release on GitHub** to review the notes and download the signed APK. Nothing installs automatically. Checks use a public HTTPS request to GitHub, which receives your IP address. No room details, playlists, listening history or account credentials are required.

## Video sync

Tap **Video → Try the 20s clip** to check timing with the bundled sample. Choose **Open video** to select your own file.

Sonos buffers live sound. For a local video, SoYes sends the audio first and presents the frames on Android when their sound is due. The estimate is saved for the main room. A group or Wi-Fi change may call for another check.

1. Stop phone streaming, choose a room or group and check the volume. Tap **Video → Open video**. The Stream page also has a shortcut. The file picker grants access to the one video you choose. Try a local MP4 with H.264 video and mono or stereo AAC sound. Support depends on Android’s decoders. Protected video, multichannel audio and other apps’ pictures are outside this player.
2. Opening the file replaces playback on the chosen group. Keep this screen open. **Measure → Play first cue** sends a soft double note. Tap **I hear it** at the first note each time. SoYes uses the middle of three tap times, with a rough 180 ms reaction allowance. If two readings do not agree, repeat the test.
3. Tap **Check timing**. The button should light up with the first note. If the light comes first, tap **Later**. If the sound comes first, tap **Earlier**. Check again and choose **Use**. Tap **Play** to start.
4. Tap the picture to hide or show the controls. The − and + buttons move the picture by 50 ms. Tap the delay number for a 0–8 second slider. Drag the timeline for keyframe previews. Release to jump precisely and hold the new frame while the old sound finishes. A pause follows the sound already on its way to the speakers.

**Syncing with Sonos** counts down in seconds and milliseconds when you play, resume or jump during playback. The ring empties as the picture gets ready to move. Connecting to a room or finding a video frame can take extra time. While paused, you can jump to a new frame and stay there until you choose **Play**.

<img src="media/countdown.png" alt="Android player counting down before the picture starts, with Measure and a 5400 ms picture delay" width="320">

Double-tap the left or right edge to skip 10 seconds. Tap the full-screen icon or double-tap the centre to hide system bars. Back or Escape leaves full screen before closing the player. During playback, hardware volume keys adjust the Sonos group. With a keyboard, use **J**, **K** and **L** to skip back, pause or skip forward, **F** for full screen and **0–9** to jump by tenths.

### Watch YouTube in SoYes

1. Stop phone streaming. Choose your Sonos room or group and check the volume. Open **Video**, type a title and choose **Search YouTube**. Pick a result by thumbnail, channel and duration. You can also paste a YouTube link and choose **Open video**. Links with a start time, such as `?t=1m30s`, start there. **Share → SoYes** from YouTube or ADiOS fills in the link for you.
2. Check the room on the confirmation screen. Browsing leaves the music alone. **Play on** or **Measure** replaces the selected room’s current source with the temporary soundtrack.
3. For a first listen, choose **Measure → Play first cue**. Tap **I hear it** on the first note of each of the three double chimes. Use **Check timing** to compare the flash and the note. Choose **Later** if the flash comes first, **Earlier** if you hear the note first. Apply the result and press **Play**.
4. You can also choose **Measure** during playback. The video pauses for the test. SoYes saves the picture delay separately for YouTube in the main room, up to **7 seconds**. If you reached the previous limit, measure again or tap the picture delay number and set the slider to your reading. For example, 5.4 seconds is **5400 ms**.
5. Drag the timeline to jump or skip ten seconds at a time. After a jump the player waits for the new picture before sending more sound. Audio already buffered by the speakers can take a moment to finish. Use Back to leave full screen or return to your results.

If a public result opens but YouTube refuses the picture or sound, SoYes now checks for fresh streams once. Both tracks must work before you can choose **Play on** or **Measure**. If the service asks for sign-in or pauses requests, the player stops. You don't need to restart SoYes to try another recording.

YouTube receives submitted searches and video IDs. Thumbnails and streams load from Google’s servers. SoYes uses an unofficial, signed-out interface that can change. It needs a recorded public video with a compatible H.264 picture and AAC soundtrack. Live streams, protected videos and videos that require signing in are unavailable. Some public videos can also be unavailable on a particular connection. If a stream fails to open, tap **Try again** when offered or go back to your results. Keep the player visible. This uses the same Android video player as your local files and needs no microphone or screen recording permission.

The picture stays on the device. A temporary local MP3 stream serves the soundtrack to the chosen speaker. Leaving the player closes the relay and stops playback if the speaker still has this stream selected. The previous source does not restart automatically. Use a trusted private network. Local streaming uses HTTP.

**When sharing phone audio instead**, the video button becomes **Measure speaker delay** once streaming starts. Pause the other app’s sound, measure the delay and use the estimate in a player that supports advancing its audio or delaying its picture. The last estimate appears under the signal bars. Android playback capture cannot move another app’s picture. Both timing tests use taps and never open the microphone.

## Sonos

Starting a song, quick mix, playlist or direct Sonos podcast opens **Sonos** after the speaker accepts playback. Android Back returns you to where you started. Adding to the queue leaves the screen in place.

Tap the **room name** above the artwork or the **speaker icon** next to the volume slider to open the mixer. Add or remove rooms, adjust individual levels or use **Choose group** to switch destinations. The slider below the playback buttons controls the selected room or group.

**Save a song while listening.** Hold a library track in either queue, or hold the current album cover. Choose an existing SoYes playlist or **New playlist**. A tick shows playlists that already contain the song. You can also open **View all** and choose **Add to playlist** from the song’s menu. Playback, queue order and your place in the list stay unchanged. This shortcut needs a library track with a file reference in the Sonos queue.

The player shows up to ten songs in the queue, highlighting the current one. Usually you see one previous track and eight following. At either end SoYes shifts the preview to fill the space. Shorter queues appear in full. Tap a track to jump, use the previous or next button, or open **View all**. For a long queue, tap the page range to jump to a particular number. You can move and remove tracks. Clearing the queue requires confirmation. SoYes rechecks the queue before edits.

Tap **Shuffle queue** on the Sonos player to switch shuffle on or off without restarting playback. It affects the entire speaker queue, including any older songs. The list stays in its saved order. Previous and next follow the speaker’s playback order. SoYes preserves the speaker’s repeat setting. **Check shuffle** retries if the speaker has yet to report its mode.

When you send a podcast to Sonos, the episode controls use the podcast queue on your phone. Sonos plays one episode URL at a time. Advance manually to avoid taking the speaker back if the source changes.

**Favourites** and **Radio stations** show saved entries that the system exposes locally. Podcast favourites open the list of episodes with the room selected. SoYes first checks your subscriptions, then the feed saved on the speaker. If neither is available it can search Apple Podcasts UK by show name. Multiple matches give you a choice. A shortcut with incomplete information has a **Find episodes** option in its menu. Private catalogues, account checks and service-exclusive shows can still require the original app. **Sound settings** provides per-room bass, treble and loudness. A compatible Beam can also offer **Night mode**, **Speech enhancement** and **Switch to TV**. Availability depends on the model and firmware.

### Sonos waveforms

Tap the wave to jump or drag and release to seek. The playhead marks the current position. SoYes draws the shape of the audio when it can measure it. Downloaded and locally relayed podcast episodes can work automatically. For other sources, including directly streamed episodes without a local copy, a repeating pattern shows progress. Live streams and TV have no seek bar.

For songs, open **Settings & help → Sonos waveforms** and choose either method below. Playback works without either setup.

* **Music folder** lets you select the root of your Sonos share if it appears in Android’s file picker, or a copy with the same folders and filenames. SoYes reads only the playing track and keeps recent measurements in memory. A network provider may transfer the whole song. To revoke access, open **Music folder → Unlink**.
* **Import file** lets a computer measure your music once. This is useful for large libraries and shares that Android cannot open. SoYes checks the imported measurements first, then tries the linked folder if needed.

#### Making a waveform file

1. Save [build_waveforms.py](https://github.com/smartdevuk/Wave/raw/refs/heads/main/tools/build_waveforms.py) on a computer with Python 3.9 or later and FFmpeg available on the command line.
2. In that folder, run the appropriate command below, replacing the example path with your music share. Use the share root. If your files are under `\\server\media\Music` and you scan only the Music subfolder, add `--prefix Music` so the paths match Sonos.
3. Copy just `SoYes.waveforms` to your phone. In **Settings & help → Sonos waveforms → Import file**, tap **Choose file**. A successful import replaces previous measurements. Reopen **Import file** to remove or replace them.

On Windows, run

```powershell
py build_waveforms.py "\\server\Music" -o SoYes.waveforms
```

On Linux or macOS, run

```sh
python3 build_waveforms.py "/mnt/music" -o SoYes.waveforms
```

The first pass reads every supported song and may take hours. Keep the adjacent `.cache` file on the computer and run the same command to resume or pick up changes. Use `--jobs 2` to reduce the load. The import file stores hashed relative paths, durations and loudness measurements. It contains no audio. A 50,000-song file is about 14.6 MB. Keep it private. Matching requires the same folders below the share and a track duration within two seconds.

## Podcasts

Search by show name, paste an RSS or Atom feed link, or choose **Import subscriptions**. The menu offers OPML import and export. The suggested export name is `SoYes-subscriptions.opml`. OPML transfers subscriptions only. Listening history, bookmarks and downloads stay on the device. Keep exported files private if feeds use access tokens.

Each episode can have its own cover. The episode list, Up next, Downloads, details and player use publisher images with the show cover or an icon as fallback. Tap a thumbnail to play and the title for notes. Refresh a show to pick up new artwork from the publisher. Thumbnails load as you scroll and are cached in memory.

Tap an episode cover to open **Now playing** immediately, even while the audio is loading. On the phone you’ll see the seek bar, skip, previous, next and playback speed controls. For a Sonos room, SoYes switches to the room player once the speaker confirms playback. Tap **Back** to browse the show without stopping playback. Use **Open player** beneath the show name to return to the controls. Tap **Up next** to choose a queued episode or **Recent** to go back to one you played this session. Previous puts the interrupted episode back in the queue. Android Back returns to browsing. The media notification reopens the player.

### Pick up where you left off

<p>
  <img src="media/podcasts.png" width="31%" alt="Jump to between the elapsed time and episode length in Now playing">
  <img src="media/podcast-jump.png" width="31%" alt="The Halfway button fills in 24 minutes for a 48-minute episode">
</p>

* **Before playing**, open the episode’s **…** menu, choose **Start at**, enter a time and tap **Play from here**. You can also use **Start at** in the episode notes.
* **While listening**, tap **Jump to** in the podcast player or on the Sonos tab for the room playing the episode. Enter the time and tap **Jump**. A paused episode stays paused. The phone player briefly offers **Undo**.
* **For a long episode**, enter 75 in Minutes and 20 in Seconds to reach 1:15:20. Leave unused boxes blank. **Halfway** uses the length in the feed until the player measures the audio, which can differ if a publisher inserts adverts. Check the time and adjust it before confirming.
* Drag the position bar or waveform to skim, or use the 15-second back and 30-second forward controls. If SoYes has no duration yet, you can still enter a time. If the stream rejects a jump, try downloading the episode and playing the saved copy.

### Choose an output

Tap the output name under an episode to choose how to listen.

* **This phone** uses SoYes’s player with background playback, speed control, bookmarks, skip buttons, chapters when supplied and a play queue. **Up next** takes priority over automatic continuation. The podcast options menu includes Wi-Fi-only downloads, automatic continuation to a newer episode and stop after this episode.
* **A Sonos room** asks the speaker to fetch a single episode directly at normal speed. This works without Android audio sharing. SoYes follows up to 20 redirects and supplies the resolved address. A remote control notification shows the room and level. Position is synced when the speaker reports progress. Some feeds do not support seeking.
* **Play via local relay** in the episode menu uses a saved download or prepares a temporary copy of up to 768 MB. SoYes also tries this automatically when a direct link fails to open. It serves just this episode to the selected speaker through a random local HTTP endpoint. This can take longer to start. Keep the phone connected to the same Wi-Fi. The original audio format must still be playable on the speaker. There is no phone audio output or screen capture in this mode. The service removes the temporary copy and closes the endpoint on stop. Use Stop in the notification to end playback.
* **Through SoYes** uses the phone player and streams its output. Start sharing on Stream before choosing this option. Use it for speed adjustment or for formats that the phone can decode but Sonos cannot. This mode can also play locally. Tap **Mute phone** on Stream if required.

A direct transfer shares the resolved episode URL, including any embedded tokens, with the speaker. For a private feed, select the local relay in the episode menu to keep the original link on your phone. Show searches contact Apple Podcasts UK. Feeds, media and artwork come from their publishers or services. The local podcast database holds subscriptions, history and bookmarks. Downloads are stored in app storage and are deleted when you uninstall SoYes.

## Music

SoYes uses **Sonos music library** by default. If that library is empty, configure or update your music share in Sonos. No Plex account is required. SoYes never asks for your NAS password.

### Using Plex

If your server is at another house, skip to [Remote Plex playback](#remote-plex-playback).

**For direct playback at home**, use Plex to browse more files than the speakers have indexed. You need a local Plex Media Server with a music library, a Sonos room and a network share that the speakers already have permission to read. Your phone needs access to the server on your home network.

1. Tap the sliders at the top right. Choose **Settings & help → Music source → Plex Media Server**.
2. Tap **Sign in**. Approve SoYes in your browser, return to SoYes and tap **Continue**. Select your profile and enter its Plex Home PIN if prompted. Pick your local server and, if prompted, a music library. For a choice of connections, use **Local · Shared music folder**. Alternatively, **Manual** accepts a local IPv4 address, an optional port (default 32400) and a Plex token if the server requires one. Enter the address of the Plex server here, which may be a different computer from the NAS.
3. Match each **Plex folder** to its **Sonos folder**. SoYes suggests the network path if Plex already uses it or a recent Sonos scan has a matching folder. Check each suggestion, including capitalisation and subfolders. For example, if Plex sees `/media/Music/Artist/Album/Song.flac` and Sonos sees `//NAS/Music/Artist/Album/Song.flac`, match `/media/Music` to `//NAS/Music`.
4. Choose **Check tracks**. SoYes reads a sample and shows the reported track count and an example path. Confirm that the sample is correct before tapping **Use Plex**. This checks path conversion without asking the speaker to play anything.
5. Open **Music**. The Plex label shows indexing progress. You can search, play and use other tabs during the scan. Try a song that was missing from the Sonos library. A large collection may take several minutes to index.

**Playback.** SoYes uses Plex for the catalogue, including artists, albums, tracks, genres, artwork and audio playlists. Quick Play, search, Album picks and UK hits follow the selected source. Music still enters the normal Sonos queue as network file paths. The speakers read those files directly, so queued music can continue after you close SoYes. Allow large selections to finish queuing first. Room grouping, volume, shuffle and podcast playback work as before. SoYes playlists and listening history stay on the phone across both sources. SoYes reads Plex playlists without editing them or writing play counts back to Plex.

**Limits.** The Plex option does not increase the speakers’ own index or queue capacity. A file beyond the speaker index still needs a readable path and an audio format that Sonos supports. Local playback uses the original files on your share. The sample cannot prove that every speaker has access. If a track appears but won’t play, compare the displayed path with the Sonos share, confirm the speaker can read that share, then try a known working song. A track with no usable Plex file path is marked unavailable. Check the folder mapping and profile permissions.

**Switch or disconnect.** Select **Sonos music library** to switch back and keep the Plex connection for later. Local playback keeps going. Switching away from a remote library ends its phone relay. Each source has its own search cache. Tap the Plex label on the Music screen or open **Music source → Manage Plex** to change folders, refresh the Plex index, change servers or forget the connection. Forgetting removes the saved connection and its index from SoYes. Any tracks already saved to a SoYes playlist or listening history retain their paths or track IDs. Remote tracks require their original profile, server and library.

#### Remote Plex playback

Use this when the Sonos speakers live on a different network from the music server. The server owner should check [Plex Remote Access](https://support.plex.tv/articles/200289506-remote-access/) and give the listener’s Plex profile access to the music library. The speakers need no access to the remote NAS. Keep the file share private.

1. On the listener’s phone, connect to the Wi-Fi used by their Sonos speakers. Open **Settings & help → Music source → Plex Media Server → Sign in**.
2. Approve SoYes in the browser and return to SoYes. Tap **Continue**. Choose the listener under **Who’s listening?** and enter their Plex Home PIN if requested.
3. If SoYes offers multiple connections, choose the right server and **Remote · Through this phone**. A single remote server opens automatically. Select the music library if asked. Check the profile, server and library, then tap **Use Plex**. There are no folders to enter.
4. Open **Music** and play an album. You can use the normal Sonos player, queue and room controls as soon as it starts. Leave the phone on the speakers’ Wi-Fi with internet access. You can lock the screen. No audio capture or **Stream** session is needed.

Check **Automatic renewal on** under **Music source** after setup.

**How quickly will music start?** SoYes estimates how many bytes cover the opening three seconds of audio and fetches them as fast as the connection allows. That can take a fraction of a second. Plex connection time, Sonos queue commands and the speakers’ own buffering also affect when sound starts. Remote Plex playback sends the track to Sonos without playing a second copy on your phone. **Stream** captures live phone audio.

SoYes uses the file size and song duration to choose an initial buffer between 64 and 512 KiB. If the duration is missing it aims for 192 KiB. Very short tracks or files without an HTTP content length finish downloading before playback, so Sonos gets accurate seek information. You can seek within the downloaded audio straight away. Seeking further ahead may pause playback until the required bytes arrive. SoYes draws a measured waveform once the file is complete and analysis succeeds.

**While listening**, SoYes runs a foreground service called **Remote Plex music**. It fetches the original audio over HTTPS and serves it over local HTTP to the selected Sonos coordinator. Each track gets a random address. Plex credentials and server paths stay out of the speaker queue. Use trusted Wi-Fi. The phone needs enough free space for temporary audio. SoYes keeps up to six completed files within 350 MiB, with a 200 MiB limit per song. Audio must be in a format the speakers can play.

**During a restart**, Sonos can keep playing from the audio already on the phone. SoYes prioritises finishing the current track, then tries to preload the next two songs in queue order. If a transfer breaks midway, SoYes retries from the start and checks the existing audio before appending more. A very early outage, a skip, shuffle or a slow connection can exhaust the buffer. If the speaker stops, start the music again from **Music** once Plex returns.

**Ending a session.** Use **End relay** in the notification to stop serving music. A network change, force stop, switching libraries or about 35 minutes without speaker requests can also end a session or invalidate old queue links. Start from **Music** to create fresh links. Saved SoYes playlists use track IDs that survive a reboot.

#### Automatic Plex reconnection

**For a new phone**, choose **Sign in** during setup. SoYes remembers the profile, server identity, library and chosen playback method. Ordinary reboots do not require selecting a server or entering a PIN again. **Manual** setup is local only and lacks account-based renewal.

To enable automatic renewal for an existing connection, select Plex as the music source, open **Settings & help → Music source → Manage Plex → Enable automatic renewal**, approve in the browser and tap **Continue**. SoYes checks the same server, music library and folders before saving the change. You can cancel without losing the old connection.

* **Server restarting.** If SoYes can’t reach Plex, leave Music open. The Plex label shows **Retrying…**. Retries start after five seconds and back off to about 20 seconds for remote libraries or two minutes for local libraries. Library checks resume when you return to Music. Active remote playback has its own background retries. SoYes retries reads and resumes indexing without repeating queue or play commands. Direct playback still needs the local share.
* **Address changed or server access expired.** Browser setup lets SoYes ask Plex for fresh access and the current address of the same server. This step needs internet access. SoYes first tries the saved address. Local playback can continue without internet access. A secure connection stays secure.
* **Manual setup.** SoYes retries the saved address. For automatic discovery and renewal, use **Enable automatic renewal** with a profile that can access the same library. A manually supplied token stays local. If you prefer manual setup, reserve the server’s address in your router.
* **Sign in.** If Plex withdraws permission or the phone loses its saved key, open **Manage Plex → Sign in again**. A replaced server or changed music folders may require **Reconnect or change server** or **Library and folders**.

**Connection and privacy.** Browser setup uses the [Plex authentication and discovery APIs](https://developer.plex.tv/pms/). SoYes encrypts the server token and device signing key using Android Keystore. If Plex only supports traditional browser approval, SoYes protects that account token instead of a device key and can refresh server access while the approval remains valid. For a switched Plex Home profile, SoYes keeps only that profile’s encrypted authorisation. It never saves your Plex password or Home PIN. **Forget server** removes the saved connection, including renewal details, from SoYes. You can also revoke the device in Plex.

SoYes checks the server’s identity before using saved access. If you approve local HTTP, the server token travels unencrypted on your network. Use it only on trusted Wi-Fi. Credentials stay out of artwork references, playback links and Sonos metadata. The online cover setting still applies to missing images.

### Search and large libraries

Tap the magnifier and type a few letters. **All** looks across artists, tracks and albums. A query can combine part of a title and an artist. Narrow the results with a filter, or swipe the filter row for more categories. Hold a track or album, or tap **+**, to add it to a playlist.

The first visit starts a background index of tracks, artists and albums. The first scan of a large collection can take several minutes. Continue listening or switch tabs while results fill in. On later launches SoYes checks the selected source and can resume at the last saved page. Indexing can pause if Android stops the app. The index stays in SoYes’s private storage and contains metadata, paths and artwork references. It does not copy the music itself.

Search uses this index on the phone. While it is incomplete, SoYes may also send the query directly to the selected library. Extra categories such as genres and imported playlists use that source. Chart comparisons stay on the phone. No library search text, file paths or listening history go to a chart provider.

**Album picks** randomly selects up to eight matching albums from a [snapshot of the 100 most-streamed Spotify releases worldwide](app/src/main/assets/charts/ALBUMS.md). SoYes uses the artist and album tags and groups alternate editions. If your collection has fewer than eight matches, the shelf is shorter. Use shuffle beside that heading for a fresh selection. The complete library stays available under **Browse library**.

### Album artwork

SoYes tries the cover supplied by the selected library first. If it is missing or fails to load, SoYes checks the local index for the same file, album and other tracks with matching artist and album tags. The library, playlists, rankings and Sonos player all use this fallback.

**Album picks** has built-in covers for all 100 chart entries. A tile can show its backup thumbnail while the library responds. A usable library cover replaces it. Your library determines which albums appear. With three matches you see three albums. With 20 matches you see eight at a time. Shuffle the shelf to change the selection, or tap **Global top 100 → Sources** for the original listings.

**Online album artwork** is on by default, including upgrades with no saved preference. An explicit off setting is preserved. To use only local and built-in images, open **Settings & help → Online album artwork → Turn off**. The chart covers still work.

When online artwork is on, SoYes only searches for missing covers on screen. If a build lacks a packaged chart thumbnail, SoYes can request it from Deezer or Spotify by image ID. This identifies the cover to the provider. No library path, speaker address or listening history is included.

For other albums and unavailable thumbnails, SoYes sends artist and album names to [MusicBrainz](https://musicbrainz.org/doc/MusicBrainz_API/Search) and requests matching covers by release group ID from the [Cover Art Archive](https://musicbrainz.org/doc/Cover_Art_Archive/API). SoYes uses matching artist and title credits and leaves a graphic in place when it cannot find a match. A cover may differ from your particular pressing. Your files and tags are never edited.

MusicBrainz searches run one at a time. Chart thumbnails load separately. SoYes keeps up to 128 results and 24 MiB of online artwork in the app cache. Covers expire after 30 days and confirmed misses after one day. Turning the setting off stops further searches and hides online matches. Android’s **Clear cache** removes the cached images.

To fix missing artwork at the source, check the [Sonos artwork requirements](https://support.sonos.com/en-gb/article/missing-music-library-album-art-in-the-sonos-app). For example, keep one album per folder with a single **folder.jpg** or embed a compatible image up to 1024 × 1024 in the tracks. [Refresh the Sonos index](https://support.sonos.com/en-gb/article/update-your-sonos-music-library) after changing the files.

### Quick Play

**Fit to time** is the timer beside Quick Play. Pick 10 to 60 minutes, then choose a mix. SoYes fits whole songs from the shuffled selection using their listed lengths. It skips unknown lengths and duplicate artist/title pairs. If listening history is on, it favours songs outside the most played set for the last week when they give a close fit. Review the total before starting. Crossfade, repeats, short libraries and inaccurate tags can affect the finish time.

Tap **Indie**, **Rock**, **Pop**, **Classical** or **UK indie** for a shuffled selection of up to 24 songs. Choose **All songs** to sample the full library. **Christmas** appears in December and **Summer** from June through August, using the phone’s date. When a seasonal mix takes the sixth tile, use **Any genre** beside the heading for the full library. Hold any of these controls to see the selection first. Use **+** on that screen to save all the tracks.

SoYes samples the selected library index and rotates artists. It uses genre tags, artist names and seasonal words in track or album titles. UK indie includes a built-in selection of British indie artists. Inconsistent tags and very large libraries can lead to a short mix or missing songs.

### Playlists

* The first two playlists appear near the top. Select **Show all** for more. Tap the play triangle for the original order, shuffle for a fresh order, or the name to open it. Tap a song in a SoYes playlist to play from that point.
* Hold a track or album in the library to add it. You can also use the track menu or the **+** on an album. Create a playlist from the chooser or with **+** next to Playlists. Open a playlist and use **+** to browse, tap several songs and finish with **Done**. Adding the same file twice leaves one copy.
* In a SoYes playlist, use **…** beside a song to move it, copy it to another playlist or remove it. The top menu lets you rename or delete the list. SoYes stores these playlists on this phone. Uninstalling SoYes or clearing its data removes them.
* Playlists from the selected source are labelled **Sonos playlist** or **Plex playlist**. Open one and tap a song to play from there, or hold its shortcut to copy its tracks into a SoYes playlist. Editing a copy leaves the original intact.
* Mixes and SoYes playlists append the requested tracks to the current Sonos queue and jump to the first new track. SoYes sets normal play mode and shuffles a copy of the list when requested. Older items remain in the queue. If interrupted, check the queue before trying again, as a speaker may have accepted some tracks already.

### Most played and UK hits

Each ranking shows the first five songs on Music. Tap **Play all** to start every available match in ranked order, up to 100 tracks. During indexing this uses the results found so far. A single tap on a preview track still plays that song.

**View all** opens the complete selection on a separate page. Tap a song to play from that point, **+** to save the selection or **Shuffle** to randomise only these songs. Back returns to the same place in Music. To shuffle the whole queue during playback use **Shuffle queue** on Sonos.

**Most played** is a personal ranking for the last 30 days, last 365 days or all time since tracking started. History is enabled by default. SoYes monitors one room or group at a time, starting with the latest library queue launched through SoYes. It counts a local Sonos file after 30 seconds of observed playback or halfway through a shorter track. Podcasts, TV, app mirroring and streaming services are excluded. Songs played before tracking began cannot be counted retrospectively. Loss of Wi-Fi, phone power saving or an extended pause can interrupt counting.

Tap the period beside **Most played** and choose **History** to turn counting off or erase plays. Turning off history leaves the music and Android media controls running. The listening history stays on the phone. The optional cover search uses only the artist and album names.

**UK hits** looks for playable copies in the selected library. Choose a decade from the 1950s to the 2020s, all eras, or the current UK chart. SoYes compares artists and titles locally, allowing for common credit and remaster variations. You may see fewer results where tags or versions differ. Results appear progressively. Cancel stops the current comparison and lets the shared library index keep working. Tap the period beside **UK hits** and choose **How it works → Refresh matches**. This forces a full rebuild if a normal refresh misses recent edits.

* Decades use the first UK Top 10 appearance, which may differ from the original release date. SoYes scores each hit by peak position and weeks in the Top 10. The offline catalogue covers 9,189 entries from November 1952 to 3 December 2026, with partial coverage for 2026. See the [method, sources and CC BY-SA 4.0 data attribution](app/src/main/assets/charts/SOURCES.md) and [rebuild script](tools/build_hits.py).
* **UK now** fetches the public [Apple Music UK Top 100](https://rss.marketingtools.apple.com/api/v2/gb/music/most-played/100/songs.json) when requested. The one-year and five-year options filter this list by reported release date. SoYes reuses the response for up to four hours. If the feed is unavailable it can show a dated copy less than seven days old. SoYes sends no library data or history to Apple. No account is required.

### Browse

Swipe across **Album picks**, refresh the selection with the shuffle icon or search a category. Both sources offer artists, albums, tracks, genres and playlists. Album artists and folder browsing are available in Sonos mode. Saved Sonos playlists remain accessible with either source. Tap the page range to jump through a long list. An album track’s menu can start the album from there. **Add to queue** leaves the current track playing. The room picker and **Now playing** open the same controls used elsewhere in SoYes.

## Testing on your phone

* With a stream running, pause the player and tap the sliders icon at top right, then **Play test chime**. Listen for three quiet notes. This uses normal, capturable Android media playback and exercises the same path as music. It does not bypass capture permissions.
* **Live** means the speaker is receiving stream bytes. It cannot confirm audible playback. The moving bars measure captured PCM. The static ribbon while idle is decorative. A flat meter while playing may mean that the source app blocks capture, is in another user profile, or uses an ineligible audio type. Try the chime or another app.
* A moving meter but no speaker audio suggests a network, buffering or Sonos issue. Check **Connection details** for sent bytes, room addresses and status. Check the room is unmuted. Test a single speaker before grouping. If discovery fails, verify the private speaker IP, the Wi-Fi network, any guest isolation, VPN routing and the Sonos UPnP setting under Account → Privacy & Security → Connection Security. No internet port forwarding is needed.
* Test switching to a different app, locking the phone and resuming. If HyperOS stops SoYes in the background, review SoYes's battery restrictions. If Android revokes sharing, approve another session. A change to a different phone IP requires a fresh start. The app cannot silently reuse capture permission.
* If the Beam switches to TV, SoYes checks for the changed source and ends the stream. Stopping does not restore the previous queue or TV input. Use SoYes's Stop control to end the session intentionally. An interruption with the same stream address may trigger a retry.

## Data and device access

Android requires RECORD_AUDIO and a MediaProjection grant for playback capture. SoYes uses AudioPlaybackCaptureConfiguration for media, games and eligible unclassified playback in your profile. All eligible apps may be mixed together. It never opens the physical microphone or creates a screen recording or virtual display. The foreground service uses a notification, CPU wake lock and Wi-Fi lock during sharing. Android and device-specific policies can interrupt a session.

SoYes encodes stereo PCM at 44.1 kHz into a continuous 192 kbps MP3 stream. The phone serves it via local HTTP with a fresh random endpoint per session, restricted to the main speaker IP. A bounded memory buffer keeps approximately two seconds, with about half a second of recent frames available to a reconnecting client. Speakers may add their own buffering. SoYes saves no recordings of phone audio and uses no analytics. Phone audio stays on the local network. [Remote Plex playback](#remote-plex-playback) uses a separate connection to Plex. Local HTTP and UPnP are unencrypted. Use a trusted network. The last speaker address, destination ID and permission hints are kept locally.

The app uses Wi-Fi or Ethernet with a private IPv4 address. Discovery sends SSDP requests and uses the first working Sonos household's topology. The app polls while visible and validates the destination again at playback. A stream monitor attempts up to three resumes over roughly 48 seconds of disconnection, only while the current source still matches the session. A brief drop may also recover via a fresh HTTP request. Reconnection is not guaranteed. Android does not grant an ordinary app exclusive access to output or access to protected media.

## Building

On Linux, use JDK 21, Android SDK Platform 35, Build Tools 35.0.0, Python 3 and zip. Set `ANDROID_HOME` to the SDK directory or provide `ANDROID_JAR` and `BUILD_TOOLS` directly. The command-line build uses the included encoder.

The 100 fallback album thumbnails are optional. For the same covers as the published APK, run the first command below. It verifies their SHA-256 hashes and tries the existing APK in `downloads` first. It uses curl and internet access only for missing images. For a build with the encoder compiled from source and no fallback thumbnails, use the [standalone route](#standalone-source-build).

```sh
python3 tools/fetch_covers.py
./build-local.sh
```

The result is `out/SoYes.apk`. For an aligned unsigned build, run `./build-local.sh unsigned` and use `out/aligned.apk`.

* The default build creates a personal test key at `~/.android/wave-test.p12` if missing. Test keys use the standard Android test password. Keep signing keys private and outside the repository.
* To use your own existing key, set `WAVE_KEY` to its absolute path and supply `SOYES_STORE_PASS` through your environment if needed. The variable and default path keep their original names so previous local build setups keep working.
* An in-place update needs the same signing key as the installed app. Use a separate emulator or device to test builds signed with a different key. Uninstalling the previous app removes local data.
* For a new release, update the version name and code in both `app/build.gradle` and `build-local.sh`. SoYes 3.6.0 uses version code 22. Increment it for every new APK.

For the side-by-side ID, run `SOYES_DISTRIBUTION=1 ./build-local.sh unsigned` or `gradle -PsoyesDistribution :app:assembleRelease`. Leave the flag out to build the original ID. Use your own signing credentials for private builds.

The project includes Android Studio files for AGP 8.7.3 and Gradle 8.9. Use a local Gradle installation. Android Studio’s debug key is independent of the published APK signature.

### Standalone source build

Use Python 3.9 or later with `javac` and `jar` from JDK 17 or 21 on PATH. The helper checks the supplied Jump3r source archive, compiles the 71 Java files used by the app and writes a fresh project. Run these commands in a checkout or an extracted source archive with Gradle 8.9 and the Android SDK described above.

```sh
python3 tools/prepare_source.py out/source
cd out/source
gradle -PsoyesDistribution :app:assembleRelease
```

The result is `app/build/outputs/apk/release/app-release-unsigned.apk` inside the new directory. Sign it with your own Android key for a test device. A self-signed build cannot update the published release. Choose a different output directory each time. The helper refuses to overwrite an existing one. To modify or relink the encoder yourself, see the [library instructions](third-party/README.md).

This route uses no prior APK, precompiled encoder or downloaded album thumbnails. The app can still use artwork from your own library and the optional online lookup. Turn off **Online album artwork** if you want local artwork only. A first Gradle build needs its dependencies. Add `--offline` if they are cached, or run `SOYES_DISTRIBUTION=1 bash build-local.sh unsigned` on Linux with JDK 21 and the SDK tools. Fonts, artwork and chart data retain their separate terms.

## Verification

```sh
./tests/test-all.sh
python3 tools/fetch_covers.py --check
python3 tests/test_waveforms.py
gradle :app:testDebugUnitTest :app:lintDebug
```

The first command needs JDK 17 or 21, Python 3 and FFmpeg. It runs local tests for Sonos requests and responses, discovery, malformed XML, grouping, mixes, batch queuing, MP3 decoding and HTTP streaming. The relay tests check byte ranges, concurrent requests, reconnects, speaker isolation and a paced transfer. Skip the thumbnail check in a standalone copy.

The Android 15 Robolectric tests use simulated Wi-Fi, services and HTTP responses. Each test class runs separately because some install a process-wide URL handler. Coverage includes the following areas.

* **Room and playback controls** — Android media actions, notifications, volume feedback, artwork, changing rooms, delayed radio starts, phone mute recovery, TV takeover, Wi-Fi loss, stream retries, queue edits, EQ and timers.
* **Library and playlists** — A synthetic 50,000-song Sonos index and an 85,000-track Plex index, live search, queue paging, playlist storage and editing, chart matching, history, shuffle, offline artwork and all 100 thumbnail references.
* **Podcasts and waveforms** — Episode navigation, redirects, playback failure and relay handoff, progress, bookmarks, file import, seeking and cancellation.
* **Plex** — Source switching, folder mapping, browser approval, Home profile selection, PIN handling, renewal, permission loss and restart recovery. Renewal tests use simulated services, real signing and an in-memory test key in place of device key storage.
* **Progressive playback** — One test holds a 4 MiB download at 512 KiB to check early playback and concurrent seeks. Another serves three buffered tracks with Plex offline, then checks that a fourth downloads when the server returns. Recovery checks reject changed audio after a retry.

The screenshots use simulated rooms and listening data. Live Plex sign-in, device key storage, NAS access, Android capture, firmware compatibility, audible output, latency and long listening sessions still need testing on real equipment.

### Check the video player

The optional [MovieSmoke test](app/src/androidTest/java/uk/smartdev/wave/MovieSmoke.java) runs only on a disposable Android Studio emulator with its own Wi-Fi IP of `10.0.2.16`. Use an empty emulator. It writes test preferences, serves a simulated speaker inside the emulator, imports and removes generated media, and checks the displayed frame timestamps against the delayed audio clock. This measures player timing. Real speaker buffering still needs a listening check.

```sh
mkdir -p out/test-media
ffmpeg -v error -f lavfi -i testsrc2=size=480x270:rate=25 -f lavfi -i sine=frequency=480:sample_rate=48000 -t 12 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -g 25 -c:a aac -ac 2 out/test-media/sample.mp4
gradle :app:assembleDebug :app:assembleDebugAndroidTest
adb -e install -r app/build/outputs/apk/debug/app-debug.apk
adb -e install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -e shell am instrument -w -r uk.smartdev.wave.test/uk.smartdev.wave.MovieSmoke
```

Look for `stream=PASS`. Add `-e landscape true` or `-e builtIn true` before the instrument name to test rotation or the bundled timing clip. The generated sample belongs only in the test package.

Add `-e online true` to opt in to a public Blender Foundation test film with the simulated speaker. This checks a timestamped link, room confirmation, pause, seeking while playing and paused, full screen and three simulated Measure taps. It decodes the received MP3 to check for a signal. Add `-e search true` to use the app’s search and select the film instead of starting from a timestamp. Results depend on network and video availability. The automated builds run offline fixtures for the catalogue and seekable inputs.

### Recreate the screenshots

[ShowcaseTest](app/src/test/java/uk/smartdev/wave/ShowcaseTest.java) uses the bundled cover artwork and a fictional household. From the repository root, run the following command to write the Android screens to a separate output folder.

```sh
SOYES_SCREENSHOTS="$PWD/out/screens" \
SOYES_SLEEVES="$PWD/app/src/main/assets/sleeves.webp" \
gradle :app:testDebugUnitTest --tests '*ShowcaseTest' --rerun-tasks
```

## Implementation references

* [Android playback capture](https://developer.android.com/media/platform/av-capture) and [media projection](https://developer.android.com/media/grow/media-projection)
* [Sonos supported audio formats](https://docs.sonos.com/docs/supported-audio-formats) and [Sonos connection security](https://support.sonos.com/en-us/article/adjust-connection-security-settings). Sonos describes UPnP as an unsupported integration, so firmware compatibility can change.
* [SoCo transport and grouping](https://soco.readthedocs.io/en/latest/_modules/soco/core.html) and [group levels](https://soco.readthedocs.io/en/latest/_modules/soco/groups.html)
* [Sonos UPnP service documentation](https://sonos.svrooij.io/services/zone-group-topology) and [group volume actions](https://sonos.svrooij.io/services/group-rendering-control)
* [Sonos music library access](https://soco.readthedocs.io/en/v0.21/_modules/soco/music_library.html)
* [Android foreground services](https://developer.android.com/develop/background-work/services/fgs/service-types) and [background toast limits](https://developer.android.com/reference/android/widget/Toast.html)
* [Quick Settings tiles](https://developer.android.com/develop/ui/views/quicksettings-tiles)
* [Transport actions](https://sonos.svrooij.io/services/av-transport) and [room sound controls](https://sonos.svrooij.io/services/rendering-control)
* [Podcast player feature reference](https://github.com/smartdevuk/android-podcast-player)

SoYes uses [Space Grotesk under the SIL Open Font License](app/src/main/assets/licenses/SpaceGrotesk-OFL.txt) and includes the Java LAME port Jump3r 1.0.5 under LGPL 2.1 or later. See [the source and relinking notes](third-party/README.md). Keep the matching source archive with any distributed APK. SoYes is independent of Sonos and Plex.
