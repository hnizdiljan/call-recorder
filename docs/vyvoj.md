# Vývoj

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

## Překlady

Texty aplikace jsou v kódu česky a překládají se v místě použití: `tr("Verze {0}", verze)`, počty přes
`counted(n, "úkol", "úkoly", "úkolů")`. Anglické a polské znění je v `app/src/main/resources/i18n/texty.tsv`, na každém
řádku česky, anglicky a polsky, oddělené tabulátorem. Test `TextsTest` ohlásí chybějící i nepoužívaný překlad a český
text, který překladem neprochází.

Nový jazyk potřebuje sloupec v `texty.tsv`, položku v `AppLanguage`, složku `res/values-xx`, řádek v
`res/xml/locales_config.xml` a v `localeFilters` v `app/build.gradle.kts`.

Zadání pro modely jsou v `PromptWords.kt`: jedno české a jedno anglické, které model vede k odpovědi v jazyku uživatele.

## Vydání nové verze

Při změně verze ONNX Runtime nebo LiteRT-LM upravte i úseky, délky a součty v `NativeRuntime.kt`, hlídá to test.

Podpisový klíč založí jednou `infra/release-key.ps1` v PowerShellu 7 a uloží ho do tajných hodnot repozitáře. Soubor
s klíčem a heslo si zálohujte: bez nich už nikdo nedostane aktualizaci. Pak pro každou verzi stačí:

1. Zvýšit `versionCode` a `versionName` v `app/build.gradle.kts`, popsat novinky a datum v `ReleaseNotes.kt`, přeložit je v `texty.tsv` a změny nahrát do `main`.
2. Nahrát značku se stejným číslem, třeba `git tag v0.9.0` a `git push origin v0.9.0`.

GitHub spustí testy, sestaví a podepíše APK a přiloží ho k novému vydání i s popisem novinek. Soubor se vždy jmenuje
`call-recorder.apk`, takže odkaz `releases/latest/download/call-recorder.apk` v README pokaždé stáhne nejnovější verzi.
