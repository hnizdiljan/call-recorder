# Přepis a shrnutí přímo v telefonu

V **Nastavení → Přepis a shrnutí** zvolíte zvlášť, kdo hovory přepisuje a kdo je shrnuje. U volby **V telefonu** vyberete
a stáhnete model. Stahuje se z Hugging Face jen přes Wi-Fi, přerušené stahování naváže a každý soubor se před použitím
ověří součtem SHA-256.

- Modely běží v samostatném procesu, takže jejich pád nepřeruší nahrávání. Při dalším hovoru se výpočet zastaví a potom
  naváže tam, kde skončil.
- Velké knihovny pro modely v APK nejsou, stáhnou se s prvním modelem: ONNX Runtime z Maven Central (14 MB) pro Parakeet,
  Orukeet a Whisper ONNX, LiteRT z Google Maven (8 MB) pro Gemmu. Aplikace vezme z oficiálního archivu jen přesně daný úsek
  a součet SHA-256 ověří před rozbalením, po něm i před každým načtením. S posledním modelem se smažou. Kdo měl model
  stažený dřív, tomu se knihovna doplní sama přes Wi-Fi.
- Aplikace hlídá volnou paměť (kolik jí má zůstat ostatním aplikacím, se volí v Nastavení, Přepis a shrnutí), vždy pracuje jen jeden model a podle nastavení čeká na nabíječku.
- Parakeet dává při přepisu přednost slovům ze slovníčku, i v jiných pádech. Použije je místo podobně znějících, jen
  když se složí celá. Vynechá krátká slova (bez koncové samohlásky aspoň čtyři písmena, takže třeba Hanu ne) a pojmy
  jako T-Mobile nebo O2. Whisper slovníček nevyužije.
- Když model chybí, hovor počká. Do služby se místo toho sám nikdy neodešle.
- Shrnutí v telefonu je slabší než od Azure: může vynechat úkol nebo zaměnit údaje. Úkol uloží, jen když v hovoru zazněl
  odpovídající slib. Částky a termíny si ověřte v nahrávce.
- Soukromý hovor jde v telefonu přepsat i shrnout bez odeslání, i když jinak používáte služby.
- [CzechSpeech](https://huggingface.co/moravianai/CzechSpeech) od Moravian AI je jen pro nekomerční použití (CC BY-NC 4.0).
