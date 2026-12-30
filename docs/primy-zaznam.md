# Přímý záznam hovoru

Volitelně umí aplikace nahrát obě strany přímo z hovoru, každou zvlášť. Zapíná se v **Nastavení → Nahrávání →
Přímý záznam hovoru**, kde je i návod. Nepotřebuje root, počítač ani další aplikaci:

- Aplikace se jednou spáruje s bezdrátovým laděním vašeho telefonu a spustí přes něj malého pomocníka, který smí hovor nahrávat.
- Pomocník poslouchá jen uvnitř telefonu, zvuk vydá jen této aplikaci (obě strany se prokazují tajným klíčem) a sám nic neukládá.
- Každá strana se přepisuje zvlášť. Je to přesnější, ale přepis stojí dvojnásobek; vypnout to jde v **Nastavení → Přepis a shrnutí**.
- Po spuštění bezdrátové ladění zase vypněte. Ladění přes USB musí zůstat zapnuté, jinak Android pomocníka ukončí.
- Po restartu telefonu a po přepnutí režimu USB (Android Auto přes kabel, spacedesk) se pomocník spouští znovu a aplikace na to upozorní. Na přání to na známé Wi-Fi udělá sama: dostane právo měnit nastavení telefonu a bezdrátové ladění zapne jen na dobu spouštění. Android ale párování po 7 dnech zapomene; kdo nechce kód zadávat znovu, zapne ve vývojářských možnostech **Vypnout časový limit autorizací adb**. Záložní nahrávání mikrofonem funguje jen se zapnutou službou usnadnění.

## Spouštění bez Wi-Fi

Android Auto přes kabel přepne režim USB, tím restartuje ladění a pomocníka ukončí; stejně tak odpojení kabelu.
Bezdrátové ladění v autě bez Wi-Fi neposlouchá, proto se pomocník bez této volby spustí až na známé Wi-Fi.
Volba **Spouštět i bez Wi-Fi** je pod spouštěním po restartu a je vypnutá:

- Při spuštění na známé Wi-Fi aplikace otevře ladění na pevném portu 47155. Přepnutí USB ho nezavře, takže pomocníka pak spustí uvnitř telefonu sama, i bez Wi-Fi.
- Po restartu telefonu je port zavřený. Otevře se znovu, až se přímý záznam jednou spustí na známé Wi-Fi.
- Port je dostupný i z okolní sítě, tedy i na cizích Wi-Fi. Bez ptaní se k němu připojí spárovaná aplikace a počítače, kterým jste ladění už povolili; nové zařízení nebo jinou aplikaci v telefonu musíte potvrdit. Žádost o povolení ladění, kterou jste sami nevyvolali, odmítněte: kdo ji dostane, může telefon ovládat.
- Vypnutím volby, automatického spouštění nebo celého přímého záznamu aplikace port zavře a ověří, že zavřený zůstal. Během hovoru s tím počká. Když se to nepovede, upozorní na to a zkusí to znovu; jistě ho zavře restart telefonu, i po odinstalování aplikace.
- Ladění na pevném portu nejde ověřit tak jako bezdrátové. Škodlivá aplikace, která by už v telefonu byla a port ve správnou chvíli obsadila, by se za něj mohla vydávat, a v krajním případě tak ladění získat. Volbu proto zapínejte, jen když ji opravdu potřebujete.

## Přímý záznam bez služby usnadnění

Hodí se, když službu usnadnění zapnout nejde, třeba kvůli Pokročilé ochraně. Párovací kód se pak píše do upozornění
aplikace a po spuštění pomocníka zůstává v telefonu trvalé upozornění, že přímý záznam čeká na hovor.

- Nahrávají se jen běžné hovory, ne hovory z aplikací jako WhatsApp.
- Mikrofon přímý záznam nezastoupí: když pomocník neběží, hovory se nenahrají a aplikace na to upozorní.
