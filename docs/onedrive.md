# Osobní OneDrive pro Call Recorder

Aplikace používá Microsoft Graph a složku vyhrazenou pro tuto registraci v OneDrive → Apps.
Na novém telefonu potřebujete stejný osobní účet i stejné ID aplikace. Pracovní a školní účty nejsou podporované.

## Jednorázová registrace

1. V [Microsoft Entra](https://entra.microsoft.com/) otevřete **App registrations → New registration**. Založte novou aplikaci, například Call Recorder. Vyberte **Personal Microsoft accounts only**. Pokud portál nabízí jen kombinovanou variantu, zvolte účty libovolné organizace a osobní účty Microsoft. Aplikace sama používá koncový bod `consumers`.
2. Přesměrování nechte prázdné. V **Authentication → Advanced settings** zapněte **Allow public client flows** a uložte. Nepřidávejte klientský tajný klíč ani certifikát. Tento způsob přihlášení nevyžaduje otisk podpisu APK ani redirect URI.
3. V **API permissions → Add a permission → Microsoft Graph → Delegated permissions** vyberte `Files.ReadWrite.AppFolder` a `offline_access`. Z nové registrace odeberte případné výchozí `User.Read`. Přístup k celému disku ani aplikační oprávnění nejsou potřeba.
4. Z **Overview** zkopírujte **Application (client) ID**. Sestavte APK z kořene projektu, například příkazem níže. Zástupnou hodnotu nahraďte ID z portálu.

```sh
./gradlew -PONEDRIVE_CLIENT_ID=00000000-0000-0000-0000-000000000000 :app:assembleDebug
```

Pro sestavení ve Studiu lze nastavit `ONEDRIVE_CLIENT_ID` v lokálním souboru `~/.gradle/gradle.properties`. Jde o veřejné ID. Bez něj se aplikace sestaví a Google Disk zůstane funkční, u OneDrivu je jen „Připravujeme“.

Vydání na GitHubu ho bere z proměnné repozitáře `ONEDRIVE_CLIENT_ID` (**Settings → Secrets and variables → Actions → Variables**). ID mezi verzemi neměňte, aplikace by nenašla dřívější zálohy.

## Připojení, záloha a obnova

1. V **Nastavení → Záloha** případně odpojte dosavadní účet. Je aktivní vždy jen jeden cíl. Odpojení odstraní místní stav zálohy a uložený přístup k OneDrivu. Soubory na obou discích zůstanou.
2. Vyberte **Připojit OneDrive**. Otevřete odkaz Microsoftu, zadejte jen kód z vlastní aplikace, ověřte název registrace a osobní účet a potvrďte přístup. Vraťte se do aplikace. Obnovovací token je v telefonu šifrovaný klíčem z Android Keystore.
3. Pro obnovu stačí **Obnovit hovory ze zálohy**. Nejdřív nastavte soukromé kontakty. Obnova doplní chybějící hovory a nahrávky podle pravidel uchování. Může tak vrátit i hovory dříve smazané v telefonu.
4. Při volbě **Jen přes Wi-Fi** se přenáší jen přes neměřenou Wi-Fi s ověřeným přístupem k internetu. Vyberte případné přidání přepisu, shrnutí a úkolů. Teprve přepínač u účtu zapne odesílání včetně starších hovorů. Soukromé hovory se vynechají. Přihlášení a ruční kontrola seznamu vyžadují internet i při vypnuté záloze.
5. Při změně účtu ho odpojte a připojte nový. Po zapnutí aplikace znovu prověří všechny způsobilé hovory. Mezi službami nepřenáší vzdálené soubory přímo. Pro přesun nejprve obnovte chybějící nahrávky do telefonu.

Soubory mají název podle času začátku hovoru v milisekundách. Neměňte názvy ani umístění.
Vedle zvuku je JSON pro obnovu včetně údajů o hovoru a kontaktu. S přepisem přibude čitelný TXT.
Aplikace soubory v cloudu nešifruje. Vypnutí přepisu dříve uložený text neodstraní.
Přímé nahrání podporuje soubory do 250 MB. Po výpadku se opakuje zápis na stejnou cestu.
Při vypršení oprávnění potvrďte znovu původní účet. Přístup lze odvolat také ve správě oprávnění účtu Microsoft.

## Dokumentace Microsoftu

- [Registrace veřejného klienta](https://learn.microsoft.com/en-us/entra/identity-platform/scenario-desktop-app-registration)
- [Přihlášení pomocí kódu zařízení](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-device-code)
- [Složka aplikace v OneDrivu](https://learn.microsoft.com/en-us/graph/onedrive-sharepoint-appfolder)
- [Nahrávání](https://learn.microsoft.com/en-us/graph/api/driveitem-put-content?view=graph-rest-1.0) a [stahování souborů](https://learn.microsoft.com/en-us/graph/api/driveitem-get-content?view=graph-rest-1.0)
