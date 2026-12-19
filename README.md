# Call Recorder

Aplikace pro Android, která nahraje telefonní hovor a připraví z něj přepis, shrnutí a úkoly. Nahrávky
zůstávají v telefonu a posílají se jen službám, které si sami připojíte.

*An Android app that records phone calls and turns them into transcripts, summaries and tasks. The app and its documentation are in Czech.*

## Co umí

- Nahraje každý hovor sama, bez klepnutí a bez rootu. Nepřijaté hovory neukládá.
- Upraví zvuk, aby bylo lépe rozumět, a nechá ho přepsat službou Azure Speech nebo Google Gemini.
- Přes model v Azure připraví shrnutí, hlavní body a úkoly.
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
- Každá strana se přepisuje zvlášť. Je to přesnější, ale přepis stojí dvojnásobek; vypnout to jde v **Nastavení → Přepis a shrnutí**.
- Po spuštění bezdrátové ladění zase vypněte. Ladění přes USB musí zůstat zapnuté, jinak Android pomocníka ukončí.
- Po restartu telefonu se pomocník spouští znovu a aplikace na to upozorní. Na přání to na známé Wi-Fi udělá sama: dostane právo měnit nastavení telefonu a bezdrátové ladění zapne jen na dobu spouštění. Android ale párování po 7 dnech zapomene; kdo nechce kód zadávat znovu, zapne ve vývojářských možnostech **Vypnout časový limit autorizací adb**. Když pomocník neběží, nahrává se mikrofonem.

## Než začnete nahrávat

Za to, že smíte hovor nahrát a dál zpracovat, odpovídáte vy. Pravidla se v jednotlivých zemích liší a často je
potřeba druhou stranu informovat nebo mít její souhlas.

## Sestavení

Potřebujete Android Studio (nebo JDK 17 a novější a Android SDK 36) a telefon s Androidem 14 nebo novějším.

```
./gradlew assembleDebug
```

Hotová aplikace je v `app/build/outputs/apk/debug/app-debug.apk`. Po instalaci vás **Nastavení → Oprávnění telefonu**
provede vším, co je potřeba povolit.

Testy a kontrola kódu:

```
./gradlew testDebugUnitTest lintDebug
```

## Připojení služeb

| Služba | K čemu | Jak |
|--------|--------|-----|
| Azure | přepis, shrnutí a úkoly | prostředky založí `infra/provision.ps1`, adresu a klíč zadáte v nastavení aplikace |
| Google Gemini | přepis místo Azure | klíč zadáte v nastavení aplikace |
| Google Disk | záloha | [docs/google-disk.md](docs/google-disk.md) |

Klíče jsou v telefonu zašifrované a do repozitáře nepatří.

## Novinky

Přehled verzí je v aplikaci v **Nastavení → O aplikaci**, jeho zdroj je
[ReleaseNotes.kt](app/src/main/java/cz/hnizdil/callrecorder/ui/settings/ReleaseNotes.kt).

## Licence

Kód je pod licencí [MIT](LICENSE).

## Použité části

Ikony jsou ze sady Tabler Icons, licence je v [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
