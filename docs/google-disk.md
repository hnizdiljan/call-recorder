# Připojení zálohy na Google Disk

Google pustí aplikaci na Disk, jen když ji zná. Stačí jeden projekt Google pro všechny, kdo aplikaci
používají. Zakládá ho jednou správce aplikace, ostatní se jen přihlásí svým účtem.

- Každý zálohuje na **svůj** Disk. Správce projektu cizí soubory nevidí.
- Aplikace vidí na Disku jen soubory, které sama vytvořila, a složku, kterou jí vyberete.
- V aplikaci není žádné tajné heslo k projektu.

Projekt musí být typu **External**. Typ Personal funguje jen pro účet, který ho založil, a nejde změnit.

## Část A: projekt (správce, jednou)

### 1. Projekt a Google Drive API

1. Na <https://console.cloud.google.com/projectcreate> založte projekt, třeba `Call Recorder`.
2. Otevřete <https://console.cloud.google.com/apis/library/drive.googleapis.com>, nahoře zkontrolujte,
   že je vybraný nový projekt, a klikněte na **Enable**.
3. Stejně zapněte **Google Picker API**: <https://console.cloud.google.com/apis/library/picker.googleapis.com>.
   Je potřeba k výběru složky v telefonu.

### 2. Údaje o aplikaci

1. Otevřete <https://console.cloud.google.com/auth/overview> a klikněte na **Get started**.
2. **App name:** `Call Recorder`, **User support email:** váš e-mail. Uvidí ho lidé při přihlášení.
3. **Audience: External.** Nevybírejte Personal.
4. **Contact information:** váš e-mail, Google na něj posílá upozornění.

### 3. Přístup jen k vlastním souborům

Na <https://console.cloud.google.com/auth/scopes> klikněte na **Add or remove scopes**, přidejte

```
https://www.googleapis.com/auth/drive.file
```

a uložte přes **Update**. Nic dalšího nepřidávejte. Širší přístup k Disku by vyžadoval schválení Googlem.

### 4. Klient pro Android

Na <https://console.cloud.google.com/auth/clients> klikněte na **Create client**, typ **Android**:

| Pole | Hodnota |
|------|---------|
| Name | `Vývojová verze` |
| Package name | `cz.hnizdil.callrecorder` |
| SHA-1 certificate fingerprint | otisk klíče, kterým aplikaci podepisujete |

Otisk vypíše příkaz `./gradlew signingReport` na řádku `SHA1` u varianty `debug`.

Client ID nikam neopisujte, Google aplikaci pozná podle názvu balíčku a otisku.

Verze ke stažení má vlastní podpisový klíč, a tedy i jiný otisk. Pro ni ve **stejném projektu** přidejte druhého
klienta (Name `Vydaná verze`) se stejným názvem balíčku. Otisk vypíše skript `infra/release-key.ps1`, když klíč zakládá.

### 5. Nejdřív vyzkoušet na sobě

Projekt začíná ve stavu **Testing**. Na <https://console.cloud.google.com/auth/audience> přidejte
v části **Test users** svůj účet Google a v telefonu připojte Disk (část B).

Ve stavu Testing přihlášení po 7 dnech vyprší a aplikace požádá o nové. Zálohy na Disku zůstávají.

### 6. Zveřejnit pro ostatní

1. Vyplňte v souborech ve složce `docs/web` místa označená `DOPLNIT` a umístěte oba na svou doménu.
   Google chce, aby doména patřila vám a byla ověřená v <https://search.google.com/search-console>.
2. Na <https://console.cloud.google.com/auth/branding> vyplňte **Application home page** (`index.html`),
   **Privacy policy link** (`soukromi.html`) a doménu v **Authorized domains**.
   Nápověda zmiňuje i **Terms of service link**. Když ho konzole bude vyžadovat, je potřeba doplnit i podmínky.
3. Na <https://console.cloud.google.com/auth/audience> klikněte na **Publish app**. Stav se změní na
   **In production** a sedmidenní omezení testovacího stavu skončí.
4. Nepovinné: ověření značky (**Verify branding**). Bez něj lidé při přihlášení neuvidí název aplikace.

## Část B: připojení v telefonu (každý)

1. Otevřete **Nastavení → Záloha → Připojit Google Disk**.
2. Vyberte účet Google, na jehož Disk se má zálohovat, a povolte přístup.
3. Zvolte, zda přidat přepis, a zapněte zálohu. Nahrávky se začnou ukládat do složky **Nahrávky hovorů**, ve výchozím stavu jen přes Wi-Fi.
4. Jiné místo vyberete přes **Složka na Disku → Změnit**. Složka se přesune i s tím, co v ní už je.

Nový nebo změněný projekt může začít fungovat až po několika minutách.

## Když to nejde

| Co se stane | Co zkontrolovat |
|-------------|-----------------|
| „Google tuto aplikaci nezná“ | klient z kroku 4 je typu Android a má přesně tento název balíčku a otisk |
| Google hlásí zablokovaný přístup (`access_denied`) | ve stavu Testing musí být účet mezi **Test users** (krok 5) |
| Okno se samo zavře, „Přihlášení se nedokončilo“ | totéž, a pak zkusit znovu |
| „V projektu Google není zapnuté Google Drive API“ | krok 1, ve stejném projektu jako klient |
| Okno pro výběr složky se neotevře nebo se hned zavře | v projektu je zapnuté Google Picker API (krok 1) |
| Po týdnu chce aplikace nové přihlášení | projekt je stále ve stavu Testing (krok 6) |

## Záloha podpisových klíčů

Verzi ke stažení podepisuje klíč `~/.android/call-recorder-release.jks`. Když se ztratí on nebo heslo k němu,
nikomu už aplikaci neaktualizujete. GitHub uloženou kopii zpět nevydá, proto si obojí uložte i jinam.

Ladicí verzi podepisuje klíč na počítači, kde se sestavuje (`~/.android/debug.keystore`).
Bez něj nejde aplikaci v telefonu aktualizovat, jen odinstalovat a nainstalovat znovu, a tím by zmizely
nahrávky v telefonu. Uložte si ho i jinam a nikomu ho nedávejte.

## Zdroje

- Typy a stavy projektu: <https://support.google.com/cloud/answer/15549945>
- Údaje o aplikaci a doména: <https://support.google.com/cloud/answer/15549049>
- Rozsah přístupu: <https://support.google.com/cloud/answer/15549135>, <https://developers.google.com/workspace/drive/api/guides/api-specific-auth>
- Kdy není potřeba schválení: <https://support.google.com/cloud/answer/13463073>
