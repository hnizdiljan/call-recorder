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
- Upraví zvuk, aby bylo lépe rozumět, a nechá ho přepsat v telefonu přes Parakeet, CzechSpeech nebo Whisper, případně službou Azure Speech či Google Gemini.
- V telefonu přes Gemmu nebo v cloudu přes Azure či OpenAI GPT-6 Luna připraví shrnutí, hlavní body a úkoly.
- Umí i jen nahrávat, bez přepisu a bez placených služeb. Hovor pak ukáže svůj průběh; v přímém záznamu má každá strana vlastní stopu a jde pustit samotná.
- Hledá v přepisech a odpovídá na otázky ze všech hovorů (přes model v Azure).
- Ráno připomene úkoly a schůzky, které jste si v hovorech domluvili, a pomůže je přidat do kalendáře.
- Ukáže historii s jedním člověkem, a když vám volá, o čem jste mluvili naposledy.
- Hovory se soukromými kontakty nenahrává, nebo je nechá jen v telefonu.
- Umí se zamykat otiskem a mazat staré nahrávky; přepisy zůstanou.
- Když to zapnete, zálohuje nahrávky a přepisy na váš Google Disk a na novém telefonu je z něj obnoví.

## Omezení

- Android běžné aplikaci nedovolí nahrávat hovor přímo. Aplikace proto nahrává mikrofonem a používá k tomu službu usnadnění.
- V autě a ve sluchátkách přes Bluetooth zachytí mikrofon jen váš hlas. Druhou stranu tam má nahrát přímý záznam (níže); v autě i se sluchátky ještě čeká na ostrou zkoušku.
- Vyzkoušená je na telefonu Pixel 8 Pro. Na Google Play není.

## Přímý záznam hovoru

Volitelně umí aplikace nahrát obě strany přímo z hovoru, každou zvlášť. Zapíná se v **Nastavení → Nahrávání →
Přímý záznam hovoru**, kde je i návod. Nepotřebuje root, počítač ani další aplikaci:

- Aplikace se jednou spáruje s bezdrátovým laděním vašeho telefonu a spustí přes něj malého pomocníka, který smí hovor nahrávat.
- Pomocník poslouchá jen uvnitř telefonu, zvuk vydá jen této aplikaci (obě strany se prokazují tajným klíčem) a sám nic neukládá.
- Každá strana se přepisuje zvlášť. Je to přesnější, ale u placených služeb přepis stojí dvojnásobek; vypnout to jde v **Nastavení → Přepis a shrnutí**.
- Po spuštění bezdrátové ladění zase vypněte. Ladění přes USB musí zůstat zapnuté, jinak Android pomocníka ukončí.
- Po restartu telefonu a po přepnutí režimu USB (Android Auto přes kabel, spacedesk) se pomocník spouští znovu a aplikace na to upozorní. Na přání to na známé Wi-Fi udělá sama: dostane právo měnit nastavení telefonu a bezdrátové ladění zapne jen na dobu spouštění. Android ale párování po 7 dnech zapomene; kdo nechce kód zadávat znovu, zapne ve vývojářských možnostech **Vypnout časový limit autorizací adb**. Když pomocník neběží, nahrává se mikrofonem.

## Než začnete nahrávat

Za to, že smíte hovor nahrát a dál zpracovat, odpovídáte vy. Pravidla se v jednotlivých zemích liší a často je
potřeba druhou stranu informovat nebo mít její souhlas.

## Sestavení

Potřebujete Android Studio (nebo JDK 17 a novější a Android SDK 36) a telefon ARM64 s Androidem 14 nebo novějším. Pro nativní část použijte NDK 28.2.13676358 a CMake 3.22.1. První sestavení stáhne zdrojový archiv whisper.cpp s kontrolou SHA-256.

```
./gradlew assembleDebug
```

Hotová aplikace je v `app/build/outputs/apk/debug/app-debug.apk`. Má jiný podpis než verze ke stažení, proto ji přes
tu staženou nainstalovat nejde.

Testy a kontrola kódu:

```
./gradlew testDebugUnitTest lintDebug
```

## Zpracování v telefonu

V **Nastavení → Přepis a shrnutí** vyberte zvlášť pro každý krok **V telefonu**, **Cloud** nebo **Vypnuto**.
V detailu hovoru klepněte na **Přepsat hovor** a po dokončení na **Vytvořit shrnutí**.
Automatický přepis po hovoru i shrnutí po přepisu můžete zapnout nezávisle.
Při nové instalaci nebo přechodu ze starého společného přepínače jsou obě automatiky vypnuté.
Změna režimu vypne automatiku daného kroku. Uložené klíče zůstanou v telefonu.

V **Místních modelech** potvrďte stažení konkrétního modelu z Hugging Face.
Parakeet, Orukeet a Whisper ONNX sdílejí ONNX Runtime z Maven Central (14 MB ke stažení, 36 MB na disku).
Obě Gemmy sdílejí LiteRT a LiteRT-LM z Google Maven (8 MB ke stažení, 19 MB na disku).
Pokud už v telefonu máte váhy ze staršího APK, zvolte **Doplnit**. Stáhne se pouze chybějící knihovna.
Při smazání posledního modelu se smaže i jeho knihovna. Rozpracované stažení jiného modelu ji zachová.
Výchozí volba vyžaduje Wi-Fi bez datového limitu. Přerušené stahování můžete obnovit nebo smazat.
Aplikace ověří délku i SHA-256 ještě před zpřístupněním souboru v privátním úložišti mimo zálohy.
Váhy se do APK nebalí. Jiný stažený model aktivujete tlačítkem **Použít**.
Při smazání modelu se odstraní i jeho pracovní mezipaměť. Přepisy a shrnutí zůstanou.

| Model | Stažení | Disk po prvním použití | Odhad volné RAM pro start |
| --- | ---: | ---: | ---: |
| Parakeet Ultra | 681 MB | 704 MB | 1,5 GB |
| CzechSpeech Q4 | 474 MB | 474 MB | 1,5 GB |
| Whisper Large v3 Turbo | 574 MB | 574 MB | 1,5 GB |
| Gemma 4 E2B | 2,49 GB | cca 3,29 GB | 3 GB |
| Gemma 4 E4B | 3,49 GB | cca 5,71 GB | 4,3 GB |

Tabulka počítá s prvním stažením včetně knihoven. Druhá Gemma zabere jen místo pro vlastní váhy a mezipaměť.
Zůstávají dostupné i Orukeet, Parakeet v3 a Whisper turbo ve formátu ONNX z verze 0.9.0.
Jejich soubory i volbu modelu aplikace převezme. Whisper Large v3 Turbo přes whisper.cpp používá jiný formát.
Doporučení zohledňuje dostupnou RAM, rezervu pro systém (nejméně 512 MB), místo na disku a mezipaměť.
Samo nezmění výběr ani nespustí stahování. Spotřeba záleží na zařízení a obsahu hovoru.
Modely běží postupně v samostatném procesu. Při nahlášení nového hovoru nahrávací službou se místní výpočet
přeruší a po skončení hovoru naváže na uložené části.

Při oddělených stopách se nejdřív přepíše jedna strana a potom druhá. Pro spojení se použijí časy
promluv v původní nahrávce (16 kHz). U Parakeetu a CzechSpeech jsou časy orientační.
[CzechSpeech od Moravian AI](https://huggingface.co/moravianai/CzechSpeech) je experimentální volba
pro nekomerční použití podle CC BY-NC 4.0. Whisper ve výchozím stavu očekává češtinu,
v nastavení lze zapnout rozpoznání jazyka.

Gemma průběžně aktualizuje zápis podle dalších částí dlouhého přepisu. Návrhy úkolů aplikace
porovnává s formulacemi slibů v češtině. Může vynechat platný úkol nebo zaměnit údaje.
Částky, termíny a odpovědné osoby vždy ověřte v nahrávce.

Oba místní kroky fungují bez připojení a klíčů. Pokud model chybí nebo selže, aplikace
jej nenahradí cloudem. U čekající úlohy změna cíle vyžaduje nové spuštění.
Vzdálený přepis dostane zvuk a vzdálené shrnutí dostane text. Záloha na Disk a dotazy
nad archivem fungují samostatně. U soukromých kontaktů se vzdálené kroky vynechají.
Pro soukromý hovor lze při nastaveném cloudu použít stažený model jednorázově.

### Doručení knihoven pro samostatné APK

Tato varianta je určená pro přímou instalaci APK na arm64. Pro Google Play je potřeba doručit
spustitelné knihovny přes [Play Feature Delivery](https://developer.android.com/guide/playcore/feature-delivery/on-demand)
v souladu s [pravidly obchodu](https://support.google.com/googleplay/android-developer/answer/16559646).
Při prvním stažení musí síť umožnit HTTPS požadavky s hlavičkou Range na repo.maven.apache.org
a dl.google.com podle vybraného modelu. Po stažení již připojení není potřeba.

V souboru `NativeRuntime.kt` jsou pevně určené rozsahy položek arm64 v oficiálních archivech AAR.
Aplikace přijímá jen přesný rozsah, ověří SHA-256 komprimovaných dat, rozbalí je s limitem délky
a ověří SHA-256 knihovny před atomickým přejmenováním a znovu před načtením.
Kontrolní součty jsou součástí APK. Při změně verzí v Gradlu aktualizujte také rozsahy, délky a oba
kontrolní součty z důvěryhodných AAR a ověřte načtení knihoven na arm64.
Změněná data se nespustí. Samostatný proces AI sdílí oprávnění aplikace a není bezpečnostním sandboxem.

## Vydání nové verze

Podpisový klíč založí jednou `infra/release-key.ps1` a uloží ho do tajných hodnot repozitáře. Pak už stačí:

1. Zvýšit `versionCode` a `versionName` v `app/build.gradle.kts`, popsat novinky v `ReleaseNotes.kt` a změny nahrát do `main`.
2. Nahrát značku se stejným číslem, třeba `git tag v0.8.1` a `git push origin v0.8.1`.

GitHub spustí testy, sestaví a podepíše APK a přiloží ho k novému vydání i s popisem novinek.

## Připojení služeb

| Služba | K čemu | Jak |
|--------|--------|-----|
| Azure | přepis, shrnutí a úkoly | prostředky založí `infra/provision.ps1`, adresu a klíč zadáte v nastavení aplikace |
| OpenAI GPT-6 Luna | shrnutí a úkoly z textu | Přepis a shrnutí → Shrnutí a úkoly → GPT-6 Luna → Připojit. Zadejte vlastní klíč OpenAI API, po ověření vyberte Lunu. Pro zvuk ponechte přepis v telefonu. |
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
