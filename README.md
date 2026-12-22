# Call Recorder

Aplikace pro Android, která nahraje telefonní hovor a připraví z něj přepis, shrnutí a úkoly. Nahrávky
zůstávají v telefonu a posílají se jen službám, které si sami připojíte.

*An Android app that records phone calls and turns them into transcripts, summaries and tasks. The app and its documentation are in Czech.*

## Stažení

1. V telefonu s Androidem 14 nebo novějším otevřete **[call-recorder.apk](https://github.com/hnizdiljan/call-recorder/releases/latest/download/call-recorder.apk)**.
2. Stažený soubor otevřete a povolte prohlížeči instalovat aplikace.
3. Aplikace vás pak v **Nastavení → Oprávnění telefonu** provede vším, co je potřeba povolit.

Novou verzi nainstalujete stejně, data zůstanou. Všechny verze jsou v [Releases](https://github.com/hnizdiljan/call-recorder/releases).

## Co umí

- Nahraje každý hovor sama, bez klepnutí a bez rootu. Nepřijaté hovory neukládá.
- Nahraje i hovory z aplikací jako Teams, Messenger nebo WhatsApp. Pozná je podle jejich upozornění na hovor: ukáže ikonu aplikace a jméno volajícího nebo název schůzky. Jiná upozornění nečte.
- Upraví zvuk, aby bylo lépe rozumět, a nechá ho přepsat službou Azure Speech nebo Google Gemini.
- Umí přepisovat i přímo v telefonu, zdarma a bez internetu: v nastavení si stáhnete model (Parakeet Ultra, Whisper turbo, Orukeet nebo Parakeet v3, každý kolem 0,7–1,1 GB). Je méně přesný než Azure a shrnutí bez Azure nepřipraví.
- Umí i jen nahrávat, bez přepisu a bez placených služeb. Hovor pak ukáže svůj průběh; v přímém záznamu má každá strana vlastní stopu a jde pustit samotná.
- Přes model v Azure připraví shrnutí, hlavní body a úkoly.
- Hledá v přepisech a odpovídá na otázky ze všech hovorů (přes model v Azure).
- Ráno připomene úkoly a schůzky, které jste si v hovorech domluvili, a pomůže je přidat do kalendáře.
- Ukáže historii s jedním člověkem, a když vám volá, o čem jste mluvili naposledy.
- Hovory se soukromými kontakty nenahrává, nebo je nechá jen v telefonu.
- Umí se zamykat otiskem a mazat staré nahrávky; přepisy zůstanou.
- Když to zapnete, zálohuje nahrávky a přepisy na váš Google Disk a na novém telefonu je z něj obnoví.

## Omezení

- Pro nahrávání mikrofonem je potřeba služba usnadnění. Běžné telefonní hovory lze na podporovaných telefonech nahrávat také pomocí přímého záznamu bez usnadnění.
- V autě a ve sluchátkách přes Bluetooth zachytí mikrofon jen váš hlas. Druhou stranu tam má nahrát přímý záznam (níže); v autě i se sluchátky ještě čeká na ostrou zkoušku.
- Vyzkoušená je na telefonu Pixel 8 Pro. Na Google Play není.

## Přímý záznam hovoru

Volitelně umí aplikace nahrát obě strany přímo z hovoru, každou zvlášť. Zapíná se v **Nastavení → Nahrávání →
Přímý záznam hovoru**, kde je i návod. Nepotřebuje root, počítač ani další aplikaci:

- Aplikace se jednou spáruje s bezdrátovým laděním vašeho telefonu a spustí přes něj malého pomocníka, který smí hovor nahrávat.
- Pomocník poslouchá jen uvnitř telefonu, zvuk vydá jen této aplikaci (obě strany se prokazují tajným klíčem) a sám nic neukládá.
- Každá strana se přepisuje zvlášť. Je to přesnější, ale přepis stojí dvojnásobek; vypnout to jde v **Nastavení → Přepis a shrnutí**.
- Po spuštění bezdrátové ladění zase vypněte. Ladění přes USB musí zůstat zapnuté, jinak Android pomocníka ukončí.
- Po restartu telefonu a po přepnutí režimu USB (Android Auto přes kabel, spacedesk) se pomocník spouští znovu a aplikace na to upozorní. Na přání to na známé Wi-Fi udělá sama: dostane právo měnit nastavení telefonu a bezdrátové ladění zapne jen na dobu spouštění. Android ale párování po 7 dnech zapomene; kdo nechce kód zadávat znovu, zapne ve vývojářských možnostech **Vypnout časový limit autorizací adb**. Záložní nahrávání mikrofonem funguje jen se zapnutou službou usnadnění.

### Přímý záznam bez služby usnadnění

Při zapnuté Pokročilé ochraně nechte službu usnadnění vypnutou. Při párování zadejte kód do upozornění aplikace.
Po spuštění pomocníka a povolení přístupu ke stavu telefonu se při zapnutém nahrávání zobrazí trvalé upozornění.
V **Oprávnění telefonu** ověřte, že přímý záznam běží. Aplikace sleduje stav telefonního hovoru a ukládá obě strany
do samostatných kanálů. Pokud mluví jen jedna strana, nahrávku ponechá. Bez pomocníka se v tomto režimu hovory
nenahrají. Po restartu nebo při změně USB zkontrolujte stav v aplikaci a případně pomocníka znovu spusťte.

## Než začnete nahrávat

Za to, že smíte hovor nahrát a dál zpracovat, odpovídáte vy. Pravidla se v jednotlivých zemích liší a často je
potřeba druhou stranu informovat nebo mít její souhlas.

## Sestavení

Potřebujete Android Studio (nebo JDK 17 a novější a Android SDK 36) a telefon s Androidem 14 nebo novějším.

```
./gradlew assembleDebug
```

Hotová aplikace je v `app/build/outputs/apk/debug/app-debug.apk`. Má jiný podpis než verze ke stažení, proto ji přes
tu staženou nainstalovat nejde.

Testy a kontrola kódu:

```
./gradlew testDebugUnitTest lintDebug
```

## Vydání nové verze

Podpisový klíč založí jednou `infra/release-key.ps1` a uloží ho do tajných hodnot repozitáře. Pak už stačí:

1. Zvýšit `versionCode` a `versionName` v `app/build.gradle.kts`, popsat novinky v `ReleaseNotes.kt` a změny nahrát do `main`.
2. Nahrát značku se stejným číslem, třeba `git tag v0.8.1` a `git push origin v0.8.1`.

GitHub spustí testy, sestaví a podepíše APK a přiloží ho k novému vydání i s popisem novinek.

## Připojení služeb

| Služba | K čemu | Jak |
|--------|--------|-----|
| Azure | přepis, shrnutí a úkoly | prostředky založí `infra/provision.ps1`, adresu a klíč zadáte v nastavení aplikace |
| Google Gemini | přepis místo Azure | klíč zadáte v nastavení aplikace |
| Google Disk | záloha | [docs/google-disk.md](docs/google-disk.md) |
| Hugging Face | stažení modelu pro přepis v telefonu | nic, model si stáhnete v nastavení aplikace |

Klíče jsou v telefonu zašifrované a do repozitáře nepatří.

## Novinky

Přehled verzí je v aplikaci v **Nastavení → O aplikaci**, jeho zdroj je
[ReleaseNotes.kt](app/src/main/java/cz/hnizdil/callrecorder/ui/settings/ReleaseNotes.kt).

## Autor a licence

Autorem je [Jan Hnízdil](https://github.com/hnizdiljan). Kód je pod licencí [MIT](LICENSE).

## Použité části

Ikony jsou ze sady Tabler Icons. Přepis v telefonu používá ONNX Runtime a převod zvuku z projektu onnx-asr.
Licence všech jsou v [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md); modely ke stažení mají vlastní licence, aplikace je ukazuje u výběru.
