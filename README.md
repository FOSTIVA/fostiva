# Fostiva

Fostiva is a free and open-source Android music player for the music already on your phone. It has no account, no advertising and no analytics, and by design the app itself does not connect to servers on the Internet.

- **Play your own music**: library, playback in the background, notification controls, Android Auto.
- **Control speakers on your Wi-Fi** (UPnP, including some Sonos speakers), with no cloud.
- **AI DJ**: analyses your tracks on the phone (danceability, genres, mood, instruments) to suggest smooth sequences. Nothing leaves the device.
- **Share music with a nearby phone**, over a local network or a hotspot.

Website and download: <https://fostiva.com> · How to verify a download: <https://fostiva.com/verify/> · What the app does on the network, permission by permission: <https://fostiva.com/transparency/>

## Building

You need Android Studio (or a JDK 17 or newer plus the Android SDK, API 35).

```
./gradlew assembleDebug        # Windows: gradlew.bat assembleDebug
```

The debug build installs next to the release build (`com.fostiva.app.debug`).

### Release build

```
./gradlew assembleRelease
```

If a file named `keystore.properties` exists at the root of the repository (never commit it) with the keys `storeFile`, `storePassword`, `keyAlias` and `keyPassword`, the APK is signed with that key. Otherwise the release APK is built unsigned. The official APK is signed with the project key: the website shows its certificate fingerprint.

### AI DJ models

The repository contains only dummy placeholders in `app/src/main/assets/models/`. The real models come from the Essentia project (Music Technology Group, Universitat Pompeu Fabra) under a non-commercial licence, and are not included. See the README in that folder. Without them, the AI DJ does not work; the rest of the app does.

### Licences of dependencies

`./gradlew :app:licenseeRelease` checks the licence of every dependency and writes a report. The list is also on <https://fostiva.com/licenses/>.

## Licence

The source code is released under the **GNU General Public License v3** (see `LICENSE`). Third-party components and their licences are listed in `NOTICE`. The AI models keep their own licence (CC BY-NC-SA 4.0) and are not covered by the GPL. The name and logo are not covered by the GPL: see `TRADEMARK.md`.

## Security and community

Report a vulnerability privately: see `SECURITY.md`. Questions, ideas and help: <https://github.com/orgs/fostiva/discussions>

## En français

Fostiva est un lecteur de musique Android libre et gratuit pour la musique déjà présente sur votre téléphone : sans compte, sans publicité, sans mesure d'audience. Le code est sous licence GPL v3. Les modèles d'IA ne sont pas inclus (voir `app/src/main/assets/models/README.md`). Le nom et le logo ne sont pas couverts par la GPL (voir `TRADEMARK.md`). Site : <https://fostiva.com/fr/>
