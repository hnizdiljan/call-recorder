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
- Nahraje i hovory z aplikací jako Teams, Messenger, WhatsApp nebo Telegram. Pozná je podle jejich upozornění na hovor: ukáže ikonu aplikace a jméno volajícího nebo název schůzky. Spolehlivě to funguje s povoleným přístupem k upozorněním (Nastavení, Oprávnění telefonu); Telegram hovor telefonu nehlásí, takže se bez něj nenahraje vůbec. Upozornění, která nejsou o hovoru, aplikace hned zahodí.
- Upraví zvuk, aby bylo lépe rozumět, a nechá ho přepsat službou Azure Speech nebo Google Gemini.
- Umí přepisovat i přímo v telefonu, zdarma a bez internetu: v nastavení si stáhnete model (Parakeet, Whisper, CzechSpeech a další, 0,5–1,1 GB). Je méně přesný než Azure. Na zkoušku jde v telefonu přepsat i jednotlivý hovor, když jinak přepisuje jiná služba.
- Umí i jen nahrávat, bez přepisu a bez placených služeb. Hovor pak ukáže svůj průběh; v přímém záznamu má každá strana vlastní stopu a jde pustit samotná.
- Připraví shrnutí, hlavní body a úkoly: přes model v Azure, přes OpenAI (GPT-6 Luna) s vlastním klíčem, nebo přímo v telefonu modelem Gemma 4 (2,5 nebo 3,5 GB), zdarma a i pro soukromé hovory.
- Při přehrávání zvýrazní větu, která právě zní, a posouvá přepis s ní.
- Hledá v přepisech a odpovídá na otázky ze všech hovorů (přes model v Azure).
- Ráno připomene úkoly a schůzky, které jste si v hovorech domluvili, a pomůže je přidat do kalendáře.
- Ukáže historii s jedním člověkem, a když vám volá, o čem jste mluvili naposledy.
- Když volá číslo, které nemáte v kontaktech, zjistí z přepisu jméno, firmu a další údaje a navrhne nový kontakt. Uložíte ho až vy a návrhy jdou vypnout.
- Hovory se soukromými kontakty nenahrává, nebo je nechá jen v telefonu.
- Umí se zamykat otiskem a mazat staré nahrávky; přepisy zůstanou.
- Důležité hovory si označíte záložkou a najdete je pod štítkem Oblíbené.
- Když to zapnete, zálohuje nahrávky a přepisy na Google Disk nebo osobní OneDrive a na novém telefonu je obnoví.

## Omezení

- Android běžné aplikaci nedovolí nahrávat hovor přímo. Aplikace proto nahrává mikrofonem a používá k tomu službu usnadnění. Běžné hovory umí nahrát i bez ní, přímým záznamem (níže).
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

Hodí se, když službu usnadnění zapnout nejde, třeba kvůli Pokročilé ochraně. Párovací kód se pak píše do upozornění
aplikace a po spuštění pomocníka zůstává v telefonu trvalé upozornění, že přímý záznam čeká na hovor.

- Nahrávají se jen běžné hovory, ne hovory z aplikací jako WhatsApp.
- Mikrofon přímý záznam nezastoupí: když pomocník neběží, hovory se nenahrají a aplikace na to upozorní.

## Než začnete nahrávat

Za to, že smíte hovor nahrát a dál zpracovat, odpovídáte vy. Pravidla se v jednotlivých zemích liší a často je
potřeba druhou stranu informovat nebo mít její souhlas.

## Sestavení

Potřebujete Android Studio (nebo JDK 17 a novější a Android SDK 36) a telefon ARM64 s Androidem 14 nebo novějším. Gradle si při prvním sestavení
stáhne NDK 28.2, CMake a zdrojové kódy whisper.cpp (s kontrolou SHA-256).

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

V **Nastavení → Přepis a shrnutí** zvolíte zvlášť, kdo hovory přepisuje a kdo je shrnuje. U volby **V telefonu** vyberete
a stáhnete model. Stahuje se z Hugging Face jen přes Wi-Fi, přerušené stahování naváže a každý soubor se před použitím
ověří součtem SHA-256.

- Modely běží v samostatném procesu, takže jejich pád nepřeruší nahrávání. Při dalším hovoru se výpočet zastaví a potom
  naváže tam, kde skončil.
- Velké knihovny pro modely v APK nejsou, stáhnou se s prvním modelem: ONNX Runtime z Maven Central (14 MB) pro Parakeet,
  Orukeet a Whisper ONNX, LiteRT z Google Maven (8 MB) pro Gemmu. Aplikace vezme z oficiálního archivu jen přesně daný úsek
  a součet SHA-256 ověří před rozbalením, po něm i před každým načtením. S posledním modelem se smažou. Kdo měl model
  stažený dřív, tomu se knihovna doplní sama přes Wi-Fi.
- Aplikace hlídá volnou paměť, vždy pracuje jen jeden model a podle nastavení čeká na nabíječku.
- Když model chybí, hovor počká. Do služby se místo toho sám nikdy neodešle.
- Shrnutí v telefonu je slabší než od Azure: může vynechat úkol nebo zaměnit údaje. Úkol uloží, jen když v hovoru zazněl
  odpovídající slib. Částky a termíny si ověřte v nahrávce.
- Soukromý hovor jde v telefonu přepsat i shrnout bez odeslání, i když jinak používáte služby.
- [CzechSpeech](https://huggingface.co/moravianai/CzechSpeech) od Moravian AI je jen pro nekomerční použití (CC BY-NC 4.0).

## Vydání nové verze

Při změně verze ONNX Runtime nebo LiteRT-LM upravte i úseky, délky a součty v `NativeRuntime.kt`, hlídá to test.

Podpisový klíč založí jednou `infra/release-key.ps1` a uloží ho do tajných hodnot repozitáře. Pak už stačí:

1. Zvýšit `versionCode` a `versionName` v `app/build.gradle.kts`, popsat novinky v `ReleaseNotes.kt` a změny nahrát do `main`.
2. Nahrát značku se stejným číslem, třeba `git tag v0.8.1` a `git push origin v0.8.1`.

GitHub spustí testy, sestaví a podepíše APK a přiloží ho k novému vydání i s popisem novinek.

## Připojení služeb

| Služba | K čemu | Jak |
|--------|--------|-----|
| Azure | přepis, shrnutí a úkoly | prostředky založí `infra/provision.ps1`, adresu a klíč zadáte v nastavení aplikace |
| OpenAI | shrnutí a úkoly místo Azure | klíč zadáte v nastavení aplikace |
| Google Gemini | přepis místo Azure | klíč zadáte v nastavení aplikace |
| Google Disk | záloha | [docs/google-disk.md](docs/google-disk.md) |
| Hugging Face | stažení modelu pro přepis v telefonu | nic, model si stáhnete v nastavení aplikace |
| Microsoft OneDrive | záloha | [docs/onedrive.md](docs/onedrive.md) |

Klíče jsou v telefonu zašifrované a do repozitáře nepatří.

## Novinky

Přehled verzí je v aplikaci v **Nastavení → O aplikaci**, jeho zdroj je
[ReleaseNotes.kt](app/src/main/java/cz/hnizdil/callrecorder/ui/settings/ReleaseNotes.kt).

## Autor a licence

Autorem je [Jan Hnízdil](https://github.com/hnizdiljan). Kód je pod licencí [MIT](LICENSE).

## Použité části

Ikony jsou ze sady Tabler Icons. Přepis v telefonu používá ONNX Runtime a převod zvuku z projektu onnx-asr.
Licence všech jsou v [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md); modely ke stažení mají vlastní licence, aplikace je ukazuje u výběru.
