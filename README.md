<div align="center">

**Čeština** · [English](README.en.md) · [Polski](README.pl.md)

<img src="docs/obrazky/ikona.svg" width="112" alt="Ikona Call Recorder">

# Call Recorder

**Nahraje telefonní hovor a udělá z něj přepis, shrnutí a úkoly.**

[![Nejnovější verze](https://img.shields.io/github/v/release/hnizdiljan/call-recorder?label=verze&color=B0400F)](https://github.com/hnizdiljan/call-recorder/releases/latest)
[![Kontrola](https://img.shields.io/github/actions/workflow/status/hnizdiljan/call-recorder/ci.yml?branch=main&label=testy)](https://github.com/hnizdiljan/call-recorder/actions/workflows/ci.yml)
![Android 14 a novější](https://img.shields.io/badge/Android-14%2B-3DDC84)
[![Licence MIT](https://img.shields.io/badge/licence-MIT-555)](LICENSE)

[Stažení](#stažení) · [Co umí](#co-umí) · [Kolik to stojí](#kolik-to-stojí) · [Soukromí](#soukromí) · [Omezení](#omezení)

</div>

| Hovory | Přepis a shrnutí | Nový kontakt z hovoru | Úkoly |
|:---:|:---:|:---:|:---:|
| <img src="docs/obrazky/hovory.png" width="210" alt="Seznam hovorů se shrnutím a počtem úkolů u každého z nich"> | <img src="docs/obrazky/hovor.png" width="210" alt="Hovor s přehrávačem, shrnutím a přepisem"> | <img src="docs/obrazky/kontakt.png" width="210" alt="Karta s údaji volajícího, které aplikace našla v přepisu"> | <img src="docs/obrazky/ukoly.png" width="210" alt="Úkoly a termíny domluvené v hovorech"> |

<sub>Lidé, čísla i hovory na snímcích jsou vymyšlené.</sub>

## Stažení

1. V telefonu s Androidem 14 nebo novějším otevřete **[call-recorder.apk](https://github.com/hnizdiljan/call-recorder/releases/latest/download/call-recorder.apk)**. Odkaz vždy stáhne nejnovější verzi.
2. Stažený soubor otevřete a povolte prohlížeči instalovat aplikace.
3. V aplikaci otevřete **Nastavení → Oprávnění telefonu**. Provede vás vším, co je potřeba povolit.

Novou verzi nainstalujete stejně a data zůstanou. Na Google Play aplikace není.

## Co umí

**Nahrávání**
- Nahraje každý hovor sama, bez klepnutí a bez rootu.
- Nahraje i hovory z aplikací, například Teams, Messenger, WhatsApp nebo Telegram, a ukáže u nich jméno volajícího.
- [Přímý záznam](docs/primy-zaznam.md) zachytí obě strany přímo z hovoru, každou ve vlastní stopě.

**Přepis a shrnutí**
- Přepíše hovor, shrne ho a vypíše úkoly s termíny.
- Jazyk hovoru pozná sám. Shrnutí a úkoly píše ve vašem jazyku, i když se v hovoru mluví jiným.
- Zpracování zvolíte: vlastní účet Azure, Google Gemini či OpenAI, nebo [model přímo v telefonu](docs/modely-v-telefonu.md), zdarma a bez internetu.
- Umí i jen nahrávat, bez přepisu a bez placených služeb.

**Práce s hovory**
- Při přehrávání zvýrazní větu, která právě zní.
- Hledá v přepisech a odpovídá na otázky ze všech hovorů (přes Azure).
- Ráno připomene domluvené úkoly a schůzky a pomůže je přidat do kalendáře.
- U neznámého čísla zjistí z přepisu jméno, firmu a další údaje a navrhne nový kontakt.
- Když vám někdo volá, připomene, o čem jste mluvili naposledy.

Aplikace je v češtině, angličtině a polštině. Jazyk se řídí telefonem a změníte ho v **Nastavení → Jazyk**.

## Kolik to stojí

Aplikace je zdarma. Platí se jen služby, které si sami připojíte, a to přímo jejich provozovateli.

| Kde | Přepis | Shrnutí a úkoly |
|---|---|---|
| V telefonu | zdarma | zdarma |
| Azure | asi 0,10 USD za hodinu hovoru | asi 0,05–0,10 USD za hodinu hovoru |
| Google Gemini | asi 0,19 USD za hodinu hovoru | – |
| OpenAI | – | méně než 0,01 USD za hodinu hovoru |

Když se v přímém záznamu přepisuje každá strana zvlášť, stojí přepis dvojnásobek. Modely v telefonu jsou méně přesné než Azure. Gemini potřebuje i připojený Azure, který přepisuje hovory od 15 minut.

## Soukromí

- Nahrávky i přepisy zůstávají v telefonu. Posílají se jen službám, které si připojíte.
- Hovory se soukromými kontakty aplikace nenahrává, nebo je nechá jen v telefonu.
- Klíče ke službám jsou v telefonu zašifrované a aplikaci zamknete otiskem prstu.
- Staré nahrávky se na přání mažou samy, přepisy zůstanou.
- Zálohu na Google Disk nebo osobní OneDrive zapínáte sami.

> [!IMPORTANT]
> Za to, že smíte hovor nahrát a dál zpracovat, odpovídáte vy. Pravidla se v jednotlivých zemích liší a často je potřeba druhou stranu informovat nebo mít její souhlas.

## Omezení

- Bez přímého záznamu nahrává aplikace mikrofonem a potřebuje k tomu službu usnadnění. Android běžné aplikaci nahrát hovor přímo nedovolí.
- V autě a ve sluchátkách přes Bluetooth zachytí mikrofon jen váš hlas. Přímý záznam tam na skutečném hovoru ještě vyzkoušený není.
- Hovory z Telegramu se nahrají jen s povoleným přístupem k upozorněním.
- Vyzkoušená je na telefonu Pixel 8 Pro.

## Připojení služeb

| Služba | K čemu | Jak |
|---|---|---|
| Azure | přepis, shrnutí a úkoly | prostředky založí [`infra/provision.ps1`](infra/provision.ps1), adresu a klíč zadáte v nastavení aplikace |
| OpenAI | shrnutí a úkoly | klíč zadáte v nastavení aplikace |
| Google Gemini | přepis hovorů do 15 minut, vedle Azure | klíč zadáte v nastavení aplikace |
| Google Disk | záloha | [návod](docs/google-disk.md) |
| Microsoft OneDrive | záloha | [návod](docs/onedrive.md) |

## Další informace

- [Přímý záznam hovoru](docs/primy-zaznam.md)
- [Přepis a shrnutí přímo v telefonu](docs/modely-v-telefonu.md)
- [Sestavení, testy a vydání nové verze](docs/vyvoj.md)
- Přehled verzí je v [Releases](https://github.com/hnizdiljan/call-recorder/releases) a v aplikaci v **Nastavení → O aplikaci**.

Autorem je [Jan Hnízdil](https://github.com/hnizdiljan). Kód je pod licencí [MIT](LICENSE). Ikony jsou ze sady Tabler Icons; licence použitých částí jsou v [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) a modely ke stažení mají vlastní licence, které aplikace ukazuje u výběru.
