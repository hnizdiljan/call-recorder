package cz.hnizdil.callrecorder.ui.settings

import java.time.LocalDate

/** Vydaná verze a co v ní přibylo pro uživatele. */
data class Release(val version: String, val date: LocalDate, val news: List<String>)

/** Novinky od nejnovější verze. S každým zvýšením `versionName` sem patří nová položka, hlídá to test. */
val RELEASES = listOf(
    Release(
        "0.11.0", LocalDate.of(2026, 12, 30),
        listOf(
            "Přímý záznam se umí spustit i bez Wi-Fi, třeba v autě s Android Auto přes kabel. Zapnete to v Nastavení, Nahrávání, Přímý záznam hovoru; přečtěte si tam i o rizicích.",
            "Přepis v telefonu modelem Parakeet dává přednost jménům a pojmům z vašeho slovníku, i v jiných pádech.",
            "Přepis v telefonu modelem Parakeet začne i s menší volnou pamětí. Kolik jí má zůstat ostatním aplikacím, zvolíte v Nastavení, Přepis a shrnutí.",
            "Oznámení mají ikonu aplikace, při nahrávání s bodem a u problému s vykřičníkem.",
            "Dlouhý přepis se při posouvání už necuká.",
        ),
    ),
    Release(
        "0.10.0", LocalDate.of(2026, 12, 22),
        listOf(
            "Aplikace je i v angličtině a polštině. Jazyk se řídí telefonem a změníte ho v Nastavení, Jazyk; při aktualizaci zůstane čeština.",
            "Azure i Gemini poznají jazyk hovoru samy. Přepis zůstane v jazyku, kterým se mluvilo.",
            "Shrnutí, úkoly, odpovědi a návrhy kontaktů jsou v jazyku aplikace, i když se v hovoru mluví jiným.",
        ),
    ),
    Release(
        "0.9.0", LocalDate.of(2026, 12, 22),
        listOf(
            "Přepis přímo v telefonu, zdarma a bez internetu. V Nastavení, Přepis a shrnutí si u volby „V telefonu“ stáhnete model.",
            "I shrnutí a úkoly umí připravit telefon sám, zdarma a bez odeslání textu. Model Gemma vyberete v Nastavení, Přepis a shrnutí.",
            "Shrnutí umí i OpenAI (GPT-6 Luna) s vaším klíčem, za méně než 0,01 USD za hodinu hovoru. Jméno a číslo z kontaktů nedostane.",
            "Model v telefonu běží odděleně od nahrávání: při dalším hovoru se zastaví a potom naváže, kde skončil.",
            "Aplikace je o 22 MB menší. Knihovna pro model v telefonu se stáhne s ním; komu chybí, tomu se doplní přes Wi-Fi.",
            "Nový vzhled Studio: přehrávač s průběhem hlasitosti, iniciály lidí a časy u vět přepisu. Světlý i tmavý podle telefonu.",
            "Nová ikona: sluchátko se zvukovou vlnou místo mikrofonu. V oznámeních má při nahrávání sluchátko navíc bod.",
            "Když volá neznámé číslo, aplikace zjistí z přepisu jméno, firmu a další údaje a navrhne nový kontakt. Vypnete to v Nastavení, Přepis a shrnutí.",
            "Hovor si označíte záložkou a najdete ho pod štítkem Oblíbené.",
            "Zálohovat a obnovit hovory jde i přes osobní OneDrive. Zálohu po připojení účtu zapnete přepínačem.",
            "Mikrofon nahoře v Hovorech ukazuje, jestli se nahrává, a otevře nastavení, kde nahrávání zapnete nebo vypnete.",
            "Se zapnutým zámkem aplikace nejde udělat snímek obrazovky a vypnutí zámku se ověřuje.",
            "Soukromý hovor se odešle, až když to potvrdíte. Potvrzuje se i zahození nahrávky.",
            "U přepisu a shrnutí je vidět přibližná cena a doplnění starších hovorů se na placené nejdřív zeptá.",
            "Shrnutí lépe určí termíny a zná váš slovník. Otázky na hovory najdou odpověď i uprostřed dlouhého hovoru.",
            "Aplikace umí hovory i jen nahrávat, bez připojení ke službám. Zapnete to tamtéž.",
            "Hovor bez přepisu ukáže svůj průběh. Klepnutím si ho pustíte od kteréhokoli místa.",
            "Přepis po stranách se střídá jako skutečný rozhovor, už nejsou za sebou dlouhé bloky každé strany. Starší hovor opravíte v menu hovoru, Přepsat znovu.",
            "U hovorů z Teams, Messengeru, WhatsAppu a dalších aplikací je vidět ikona aplikace a místo „Skryté číslo“ jméno volajícího nebo název schůzky.",
            "Jména u hovorů z aplikací teď fungují spolehlivě a nahrají se i hovory z Telegramu. V Nastavení, Oprávnění telefonu k tomu povolte Přístup k upozorněním.",
            "Přímý záznam nahraje běžné hovory i s vypnutou službou usnadnění, třeba když ji nedovolí Pokročilá ochrana.",
            "Přímý záznam běží i na telefonech Samsung. Zprovozní ho průvodce po krocích a kód se opisuje na číselnici přímo nad nastavením. Po přepnutí USB (Android Auto přes kabel) se spustí znovu sám.",
            "Přepis v telefonu pozná, kdo co řekl, i ze společné nahrávky a hlídá volnou paměť telefonu.",
            "Přepis v telefonu běží jen při nabíjení, dá se to vypnout. Původní bezztrátové nahrávky se po měsíci smažou, běžná nahrávka zůstává.",
            "Aplikace méně zatěžuje telefon: méně čtení nahrávek po hovoru, úspornější výpočet přepisu a seznam hovorů.",
            "Přímý záznam se spouští přes Wi-Fi. Bez ní aplikace nabídne Wi-Fi zapnout a po připojení ho spustí sama, pak se od Wi-Fi můžete odpojit.",
            "Přímý záznam předává pomocníkovi klíč bezpečněji a po aktualizaci si ho sám vymění.",
            "V přímém záznamu má každá strana vlastní stopu a v režimu jen nahrávání jde poslouchat i samotnou.",
        ),
    ),
    Release(
        "0.8.1", LocalDate.of(2026, 12, 20),
        listOf(
            "Hotová aplikace je ke stažení na GitHubu. Odkaz na nejnovější verzi najdete v Nastavení, O aplikaci.",
            "Aplikace je asi devětkrát menší.",
        ),
    ),
    Release(
        "0.8.0", LocalDate.of(2026, 12, 19),
        listOf(
            "Přímý záznam se umí po restartu telefonu spustit sám. Zapnete to v Nastavení, Nahrávání, Přímý záznam hovoru.",
            "Obnova hovorů z Google Disku: na novém telefonu se vrátí nahrávky, přepisy, shrnutí i úkoly.",
        ),
    ),
    Release(
        "0.7.0", LocalDate.of(2026, 12, 19),
        listOf(
            "Ranní přehled úkolů a schůzek z hovorů; úkol s termínem přidáte do kalendáře jedním klepnutím.",
            "Soukromé kontakty: vybrané lidi aplikace nenahrává, nebo jejich hovory nechá jen v telefonu.",
            "Historie s člověkem na jedné stránce a připomenutí posledního hovoru, když vám volá.",
            "Otázky na všechny hovory najednou, odpověď odkáže na místo v nahrávce.",
            "Zámek aplikace otiskem nebo obličejem a automatické mazání starých nahrávek.",
            "Přímý záznam se přepisuje každá strana zvlášť, takže přepis zvládne i skákání do řeči.",
        ),
    ),
    Release(
        "0.6.1", LocalDate.of(2026, 12, 19),
        listOf(
            "V přímém záznamu se vaše věty už nepřipisují druhé straně.",
            "Jméno volajícího se ukáže hned po zavěšení, ne až po zpracování nahrávky.",
        ),
    ),
    Release(
        "0.6.0", LocalDate.of(2026, 12, 19),
        listOf(
            "Přímý záznam hovoru: obě strany jsou slyšet i v autě přes handsfree. Zapnete ho v Nastavení, Nahrávání.",
            "V přímém záznamu aplikace přesně ví, kdo mluví.",
        ),
    ),
    Release(
        "0.5.0", LocalDate.of(2026, 12, 19),
        listOf(
            "Složku pro zálohu na Google Disku si můžete vybrat.",
            "Hovory, které volaný nepřijal, se neukládají ani nepřepisují.",
            "Ve shrnutí je jméno z kontaktů místo obecného označení.",
            "V hovoru nahraném mikrofonem auta se váš hlas už nepřipíše druhé straně.",
            "Světlý a tmavý vzhled, nové ikony a stránka O aplikaci.",
        ),
    ),
    Release(
        "0.4.0", LocalDate.of(2026, 12, 18),
        listOf(
            "Automatická záloha nahrávek a přepisů na Google Disk.",
            "Přepis přes Google Gemini jako volba vedle Azure.",
            "Hledání v přepisech a přehlednější hovory, úkoly i nastavení.",
        ),
    ),
    Release(
        "0.3.0", LocalDate.of(2026, 12, 18),
        listOf(
            "Přepis hovoru s rozlišením, kdo mluví.",
            "Shrnutí, hlavní body a úkoly z hovoru, které jde odškrtávat a sdílet.",
            "Slovník jmen a pojmů pro přesnější přepis.",
        ),
    ),
    Release(
        "0.2.0", LocalDate.of(2026, 12, 18),
        listOf(
            "Nahrávání oběma mikrofony a úprava zvuku, aby bylo lépe rozumět.",
            "Upozornění, když hovor jde do sluchátek a druhá strana v nahrávce nejspíš chybí.",
        ),
    ),
    Release(
        "0.1.0", LocalDate.of(2026, 12, 17),
        listOf("Automatické nahrávání hovorů, seznam nahrávek a přehrávač."),
    ),
)
