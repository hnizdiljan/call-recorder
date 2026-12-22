# Přímý záznam hovoru

Volitelně umí aplikace nahrát obě strany přímo z hovoru, každou zvlášť. Zapíná se v **Nastavení → Nahrávání →
Přímý záznam hovoru**, kde je i návod. Nepotřebuje root, počítač ani další aplikaci:

- Aplikace se jednou spáruje s bezdrátovým laděním vašeho telefonu a spustí přes něj malého pomocníka, který smí hovor nahrávat.
- Pomocník poslouchá jen uvnitř telefonu, zvuk vydá jen této aplikaci (obě strany se prokazují tajným klíčem) a sám nic neukládá.
- Každá strana se přepisuje zvlášť. Je to přesnější, ale přepis stojí dvojnásobek; vypnout to jde v **Nastavení → Přepis a shrnutí**.
- Po spuštění bezdrátové ladění zase vypněte. Ladění přes USB musí zůstat zapnuté, jinak Android pomocníka ukončí.
- Po restartu telefonu a po přepnutí režimu USB (Android Auto přes kabel, spacedesk) se pomocník spouští znovu a aplikace na to upozorní. Na přání to na známé Wi-Fi udělá sama: dostane právo měnit nastavení telefonu a bezdrátové ladění zapne jen na dobu spouštění. Android ale párování po 7 dnech zapomene; kdo nechce kód zadávat znovu, zapne ve vývojářských možnostech **Vypnout časový limit autorizací adb**. Záložní nahrávání mikrofonem funguje jen se zapnutou službou usnadnění.

## Přímý záznam bez služby usnadnění

Hodí se, když službu usnadnění zapnout nejde, třeba kvůli Pokročilé ochraně. Párovací kód se pak píše do upozornění
aplikace a po spuštění pomocníka zůstává v telefonu trvalé upozornění, že přímý záznam čeká na hovor.

- Nahrávají se jen běžné hovory, ne hovory z aplikací jako WhatsApp.
- Mikrofon přímý záznam nezastoupí: když pomocník neběží, hovory se nenahrají a aplikace na to upozorní.
