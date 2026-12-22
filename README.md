<p align="center"><img src="assets/logo/rosenweg-geraet-512.png" width="96" alt="Logo"></p>
<h1 align="center">Rosenweg Gerät</h1>
<p align="center">Geräteverwaltung der geteilten Rosenweg-Smartphones: Anmelden per Karte, Rosenweg-Apps, Zugänge der Person – und die Nebenstelle an der Telefonanlage.</p>
<p align="center"><a href="https://www.rosenweg4303.ch/smartphones">Geteilte Telefone</a> · <a href="docs/anleitung.md">Anleitung</a></p>

## Inhalt

- [Überblick](#überblick)
- [Plattformen](#plattformen)
- [Rechte und Gruppen](#rechte-und-gruppen)
- [Bedienung](#bedienung)
- [Zugänge für die Rosenweg-Apps](#zugänge-für-die-rosenweg-apps)
- [Wartung und Updates](#wartung-und-updates)
- [Aufbau](#aufbau)
- [Bauen](#bauen)
- [CI und Release](#ci-und-release)
- [Konfiguration](#konfiguration)
- [Herkunft und Lizenz](#herkunft-und-lizenz)

## Überblick

Rosenweg Gerät ist der Device Owner der geteilten Smartphones im Rosenweg. Es sperrt das Telefon, bis sich eine Person anmeldet, installiert die Rosenweg-Apps aus dem Katalog der Telefonanlage und gibt den Apps die Zugänge der angemeldeten Person. Gleichzeitig ist es die SIP-Nebenstelle des Telefons an der Rosenweg-Telefonanlage. Grundlage ist Android SIP, eine modernisierte Fassung von Sipdroid.

Was die App kann:

- **Anmelden und Abmelden:** Sperrbildschirm mit Anmeldung per NFC-Karte (UniFi Access), QR-Code oder Rosenweg-Konto; persönliche PIN als Bildschirmsperre.
- **Abmelden-Benachrichtigung:** Solange jemand angemeldet ist, steht zuoberst eine eigene, rote Dauerbenachrichtigung „Angemeldet: Name“ mit Knopf „Abmelden“ (Kanal „Abmelden“, ohne Ton). Sie steht auch auf dem Android-Sperrbildschirm, und dort geht Abmelden ohne PIN. Andere Benachrichtigungen zeigt der Sperrbildschirm nur ohne Inhalt.
- **Neustart aus der Ferne:** /smartphones „Neu starten“ legt auf der Anlage einen Auftrag an (gilt 30 Minuten) und weckt das Telefon mit einem Anruf von 2098. Rosenweg Gerät startet dann selbst neu (Device Owner, ab Android 7). Läuft ein Gespräch, versucht es das Telefon beim nächsten Status wieder. Gedacht für Android 9, wo nach einem Neustart adb nur per USB geht. Jede Anfrage meldet dazu die Android-Version (`X-Rosenweg-Android`).
- **Altes Browserfenster:** Ist das System-WebView älter als Chrome 80 (Android 9 ab Werk: Chrome 74), zeigt „Mit Rosenweg-Konto anmelden“ einen Hinweis auf Karte oder QR-Code statt einer leeren Seite. Die Anmeldemaske von Authentik braucht Chrome 80 oder neuer. Chrome aktualisiert Technik im Play Store.
- **App-Symbol „Abmelden“:** Solange jemand angemeldet ist, gibt es ein rotes App-Symbol „Abmelden“. Der Rosenweg Launcher legt es ins Dock, ist das voll, auf die erste Seite neben die Uhr. Es fragt wie der rote Knopf in der App: zuerst alles hochgeladen, dann „Abmelden?“. Abgemeldet ist es weg.
- **Sauber abmelden:** Daten persönlicher Apps und Web-Sitzungen werden gelöscht – erst, wenn alle Apps ihre Dateien hochgeladen haben.
- **App-Katalog:** installiert die freigegebenen Apps still von der Telefonanlage, blendet sie ohne Anmeldung aus, entfernt verschwundene; andere Installationen sind gesperrt.
- **Zugänge für die Apps:** Nextcloud, persönliche Telefonnummer, Messenger, Einstellungen und Startseite pro Person.
- **Telefon:** Nebenstelle des Geräts, Telefonbuch der Siedlung im Android-Adressbuch, „Telefon suchen“ (klingelt laut, auch stumm oder bei „Nicht stören“).
- **Startansicht:** Kacheln für die Rosenweg-Web-Apps und die installierten Apps; Sperrbild mit dem Logo der Gruppe oder des Hauses.
- **WLAN:** richtet das Rosenweg-WLAN mit persönlichem Schlüssel ein.
- **Play Store nur für Technik/Präsident:** In deren Sitzung ist der Play Store eingeblendet und das Installieren erlaubt (z. B. um die Google Play-Dienste alter Telefone zu aktualisieren). Für alle anderen und abgemeldet bleibt er ausgeblendet und das Installieren gesperrt.
- **Gerätename** (Android 11 und neuer): Das Telefon setzt seinen Gerätenamen auf den Namen seiner Nebenstelle aus der Anlage, z. B. «Rosenweg Smartphone 3». Ab Werk heissen alle gleich («Galaxy A15 5G»); auf dem Router und in UniFi war sonst nicht zu sehen, welches Telefon welches ist. Auf Android 9 (XCover 4) fehlt der eigene adb-Zugang, dort setzt man den Namen einmal von Hand: `adb shell settings put global device_name '…'`.
- **Web-App «Router»**: Hängt das Telefon an einem Rosenweg-Access-Point ausser Haus (Testrouter; erkannt am reservierten Netz 100.65.‹VLAN›.0/24 mit dem Access Point als Gateway und Namensdienst), erscheint bei den Apps eine Kachel «Router». Sie öffnet genau `https://router.rosenweg/`. Hat der Access Point keinen Uplink, geht dieselbe Seite auf dem Sperrbildschirm von selbst auf (einmal je Ausfall), denn ohne Uplink kann sich niemand anmelden. Das selbst ausgestellte Zertifikat des Access Points wird nur in diesem Fenster, nur für diesen Namen und nur an einem solchen Access Point angenommen; angemeldet wird dort mit dem Passwort des Routers.
- **Läuft abgemeldet weiter** (Katalog-Schalter `weiterlaufen`, Android 7 und neuer): Die App wird beim Abmelden nicht ausgeblendet, sondern angehalten. Sie läuft im Hintergrund, lässt sich aber von niemandem öffnen, der sie nicht nutzen darf, zeigt keine Benachrichtigungen und fehlt im Launcher. Ihre Daten bleiben. Gedacht für WhatsApp Business auf dem Haupttelefon, das sonst nach rund 14 Tagen ohne Verbindung das Gateway verliert.
- **WLAN ausser Haus:** Geteilte Telefone haben keine SIM. Abgemeldet und ausser Haus (kein Netz oder nicht im Hausnetz) zeigt der Sperrbildschirm «WLAN wählen»: eigene Liste der gefundenen WLANs, Passwort-Eingabe, bei Bedarf ein Fenster für die Anmeldeseite des WLANs (ohne Adresszeile, ohne Herunterladen, schliesst sich, sobald das Internet frei ist). Nach der Anmeldung über dieses WLAN gehört es der Person: Die Anlage merkt es sich, beim Abmelden geht es vom Telefon, bei der nächsten Anmeldung an irgendeinem geteilten Telefon kommt es wieder.

## Plattformen

| Plattform | Stand |
|---|---|
| Geteilte Rosenweg-Telefone, Android 5 und neuer (API 21–35; im Einsatz auf Samsung Galaxy A15) | ja, als Device Owner auf einem frisch zurückgesetzten Telefon; Einrichtung durch die Technik |
| Eigenes Handy | nein – dort genügen die einzelnen Rosenweg-Apps von [rosenweg4303.ch/apps](https://www.rosenweg4303.ch/apps) |
| /apps | nein, Rosenweg Gerät kommt nur über den App-Katalog der Telefonanlage |

## Rechte und Gruppen

Die Rechte vergibt die Anlage nach den Gruppen der angemeldeten Person (live aus Authentik).

| Wer | darf |
|---|---|
| alle mit Rosenweg-Karte oder -Konto | sich an einem geteilten Telefon anmelden; eigene Sitzungen und Anmelde-QR auf [/smartphones](https://www.rosenweg4303.ch/smartphones) |
| Gruppen je Katalog-Eintrag | die freigegebenen Apps sehen (z. B. Rosenweg Karten nur `technik`, `präsident`) |
| Technik, Präsident | Karten nachschlagen, zuordnen, entziehen (über [Rosenweg Karten](https://github.com/Rosenweg/rosenweg-karten)); geteilte Telefone, App-Katalog, Ausblendlisten, Wartung und adb-Updater auf /smartphones bzw. im PBX-Admin |
| Rosenweg-signierte Apps | den Provider von Rosenweg Gerät nutzen (`ch.rosenweg4303.permission.ANLAGE`) |

## Bedienung

| Schritt | So geht’s |
|---|---|
| Anmelden | Rosenweg-Karte hinten ans Telefon halten, QR-Code scannen oder Rosenweg-Konto. Die persönliche PIN dient danach als Bildschirmsperre. |
| Schritt für Schritt | Ein eigener Bildschirm zeigt die Schritte (Anlage, WLAN, Apps und Rechte, Telefonkonto, Nextcloud, PIN, Startseite) mit Stand; bei einem Fehler: Nochmals versuchen / Abbrechen. |
| Angemeldet | Startansicht mit Kacheln; angezeigt werden die interne Telefonnummer der Person und die Nebenstelle des Geräts. |
| Telefon suchen | über die Anlage; das Telefon klingelt laut. |
| Abmelden | Rosenweg Gerät wartet auf das Hochladen, löscht dann persönliche Daten, Web-Sitzungen und die Daten fremder Browser (Chrome, Samsung Internet, Firefox und der Standardbrowser). Rosenweg Browser löscht seine Sitzung selbst und bestätigt es (`call("gewischt")`); seine Lesezeichen liegen im Rosenweg-Konto. |
| Standardbrowser | Rosenweg Browser, wenn installiert, sonst Chrome (`Sperre.BROWSER_RANG`); nach jeder Installation neu festgelegt. |

Mehr zur Nutzung: [rosenweg4303.ch/smartphones](https://www.rosenweg4303.ch/smartphones). Ausführlich: [docs/anleitung.md](docs/anleitung.md).

## Zugänge für die Rosenweg-Apps

Alles läuft über einen Provider (`AnlageProvider`), den nur Rosenweg-signierte Apps erreichen.

| Zugang | für |
|---|---|
| Nextcloud | Kamera, Galerie, Dateien … |
| persönliche Telefonnummer (`sip_person`) | Rosenweg Telefon – zweites SIP-Konto neben der Nebenstelle |
| Messenger-Zugang | Rosenweg Messenger |
| Einstellungen und Startseite pro Person | alle Apps |
| `portal_anfrage` (ab v236) | Flutter-Apps: Anfragen an die Rosenweg-API im Namen der Person über die Anlage; die App bekommt kein Token. Mit Grössen- und Mengengrenzen. |
| `passwort_token` (ab .105) | nur Rosenweg Passwort: kurzes Token der Anlage (300 s, PBX-API `POST /api/telefon/passwort-token`) für den Passwortmanager im Namen der angemeldeten Person; öffnet allein keinen Tresor (PIN der Person und Keystore) |
| `karten_*` | Rosenweg Karten (nur Technik, Präsident) |

Beim An- und Abmelden schickt Rosenweg Gerät `ch.rosenweg4303.ANGEMELDET` bzw. `ABGEMELDET`; Apps wie der Messenger löschen dann selbst und behalten ihre Sonderrechte. Selbst löschen darf der Messenger `ch.rosenweg4303.messages` (alte und neue Flutter-App, gleiche applicationId; `Katalog.LOESCHT_SELBST`), wenn er den Bestätigungs-Provider `ch.rosenweg4303.messages.rosenweg.loeschen` (Methode `gewischt`) anbietet; ohne ihn löscht Gerät sofort komplett. Als Bestätigung gilt nur ein Löschen nach dem eigenen Abmelde-Zeitpunkt (`Katalog.bestaetigt`).

## Wartung und Updates

| Weg | Was |
|---|---|
| Eigener Abgleich | Katalog beim Start, bei der Anmeldung, sonst höchstens alle 6 Stunden; still installiert als Device Owner (Prüfsumme kontrolliert) |
| Wartung per USB | `ADB_ABGLEICH`, `ADB_INSTALLATION`, `ADB_INSTALLATION_ENDE` per `adb shell am broadcast` |
| Wartung übers Netz (ab v217) | adb auf Port 5555, zentral auf /smartphones ein- und ausschaltbar; nach einem Neustart stellt Gerät den Port selbst wieder her (ab v224) |
| adb-Updater der Anlage (ab v237) | spielt neue Versionen selbst ein, nur bei abgemeldetem Telefon; der adb-Schlüssel der Anlage wird je Telefon einmal zugelassen (nur genau dieser Fingerabdruck), danach ist das Installationsverbot sofort wieder gesetzt |

Geräte nicht per `adb reboot` neu starten, solange jemand daran arbeitet. Einzelheiten: Rosenweg/Website, `pbx/GETEILTE-TELEFONE.md`.

## Aufbau

| Teil | Inhalt |
|---|---|
| `app/src/main/java/org/sipdroid/`, `org/zoolu/`, `com/jstun/` | SIP-Kern aus Sipdroid / Android SIP (mjsip, STUN, Codecs) |
| `…/sipua/rosenweg/SperrActivity.java`, `Sperre.java`, `NfcKarte.java`, `AnmeldeDienst.java` | Sperrbildschirm, Kartenleser, An- und Abmelden |
| `…/rosenweg/Katalog.java`, `Ausblenden.java`, `InstallEmpfaenger.java` | App-Katalog, Ausblendlisten, stille Installation |
| `…/rosenweg/AnlageProvider.java`, `Anlage.java`, `KontoDienst.java` | Provider für die Apps, Verbindung zur Anlage |
| `…/rosenweg/Kontakte.java`, `Suchen.java` | Telefonbuch, Telefon suchen |
| `…/rosenweg/Wlan.java`, `AdbFreigabe.java`, `AdbSelbst.java`, `Nachlauf.java` | WLAN, Wartung, Aufräumen nach dem Abmelden |
| `…/rosenweg/RosenwegActivity.java`, `WebAppActivity.java`, `Sperrbild.java` | Startansicht, Web-Apps, Sperrbild |
| `…/rosenweg/Fernwartung.java`, `FernwartungDienst.java`, `FernwartungBand.java` | Fernwartung: dauerhafter adb-Tunnel zur adb-zentrale, Band „Fernwartung aktiv“, Not-Aus |
| `…/rosenweg/WlanPerson.java`, `WlanAuswahlActivity.java`, `WlanPortalActivity.java` | WLAN ausser Haus: Auswahl am Sperrbildschirm, Anmeldeseite fremder WLANs, WLANs der Person (`/api/telefon/wlan/person`) |
| `…/rosenweg/Vpn.java` | VPN ins Haus für geteilte Telefone ausser Haus (Mobilfunk, fremdes WLAN): WireGuard-Tunnel zu wg-control über die Bibliothek `com.wireguard.android:tunnel` (Apache-2.0), nur das Hausnetz läuft hindurch; im Hausnetz bleibt er zu (erkannt wie bei den Laptops am TXT-Eintrag der lokalen TLD `location.` = „Rosenweg GBT“, den nur der Namensdienst im Haus kennt). Zugang von der Anlage (`POST /api/telefon/vpn`), sperrbar auf /smartphones |
| `app/src/main/jniLibs/*/librwtunnel_jni.so`, `…/ch/rosenweg4303/rwtunnel/` | Telefonseite des Tunnels (rwtunnel aus Rosenweg/rosenweg-vm, WireGuard im Prozess); Herkunft in `jniLibs/RWTUNNEL.txt`, erneuern mit `werkzeuge/rwtunnel-holen.sh` |
| `app/src/main/jni` (NDK) | native Codecs |
| `assets/logo/` | Logo aus dem Baukasten von rosenweg-basis: Turm, Weg und Rose mit Telefon-Schloss-Plakette, dazu ein monochromes Designsymbol (Android 13+) |

Paketname `ch.rosenweg4303.telefon` (Sipdroid verlangt einen eigenen Paketnamen).

## Bauen

```bash
./gradlew assembleRelease
```

Braucht das Android NDK (native Codecs über `ndkBuild`). Signiert wird in Actions mit den Org-Secrets, lokal mit `keystore.properties` (nicht im Repo). Der Schlüssel muss derselbe sein wie bei den übrigen Rosenweg-Apps, weil diese nur Rosenweg-signierten Apps Zugang geben. Logo neu erzeugen (rosenweg-basis daneben): `sh assets/logo/erzeugen.sh`.

Mehr: [docs/entwickeln.md](docs/entwickeln.md).

## CI und Release

| Workflow | Auslöser | Ergebnis |
|---|---|---|
| `release.yml` | Push auf `main` (neuer `versionName` in `app/build.gradle`) | baut, signiert in Actions mit den Org-Secrets, legt Tag und Release `v<versionName>` an, startet `apps.yml` |
| `apps.yml` | GitHub-Release veröffentlicht, oder von Hand `gh workflow run apps.yml --ref <tag>` | APK geht in den App-Katalog der Telefonanlage und von dort auf die geteilten Telefone – nicht auf /apps |

Ablauf einer neuen Version:

1. `versionName` und `versionCode` in `app/build.gradle` hochzählen, PR, Merge auf `main`.
2. `release.yml` baut die APK in Actions, signiert sie mit dem Rosenweg-Schlüssel (Org-Secrets), prüft Signatur und Paketnamen, legt `v<versionName>` an und startet `apps.yml`. Kein Handbau.
3. `apps.yml` ruft `apps-release.yml` aus Rosenweg/Website auf. Anmeldung per GitHub-OIDC, kein gespeichertes Geheimnis; die Anlage prüft Tag, Prüfsumme, Rosenweg-Signatur und Paketnamen.

## Konfiguration

| Wo | Name | Wozu |
|---|---|---|
| Repo-Wurzel (nicht im Repo) | `keystore.properties` | Rosenweg-Signierschlüssel |
| `app/build.gradle` | `applicationId`, `versionCode`, `versionName` | Paketname und Version |
| Anlage (Rosenweg/Website, pbx-api) | `PBX_SIP_TRANSPORT`, `PBX_ADB_NETZE`, `PBX_ADB_NACHT` | SIP-Transport der geteilten Telefone; Netze und Nachtfenster des adb-Updaters |

Für `apps.yml` braucht es kein GitHub-Secret (OIDC).

## Herkunft und Lizenz

Fork von [Android SIP](https://github.com/hell3lazer/Android-SIP), einer modernisierten Fassung von [Sipdroid](https://github.com/i-p-tel/sipdroid). Die Rosenweg-Anpassungen sind in `main` gemergt; `main` ist der Hauptzweig. Herzlichen Dank an die Sipdroid-Entwickler (Sipdroid Open Source Project, Hughes Systique, mjsip/Luca Veltri, Android Open Source Project) und an den Autor von Android SIP.

Lizenz: GNU General Public License v3.0, siehe [LICENSE.TXT](LICENSE.TXT), mit den zusätzlichen Bedingungen von Sipdroid in [ADDITIONAL_TERMS.txt](ADDITIONAL_TERMS.txt). „Über Rosenweg Gerät“ zeigt zuerst, was die App heute tut, und Angaben zum Telefon; der Knopf „Herkunft und Lizenz“ öffnet den Info-Text mit den Sipdroid-Hinweisen. Dieser bleibt unverändert, die Rosenweg-Angaben stehen an seinem Ende.
