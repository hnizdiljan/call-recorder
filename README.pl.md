<div align="center">

[Čeština](README.md) · [English](README.en.md) · **Polski**

<img src="docs/obrazky/ikona.svg" width="112" alt="Ikona Call Recorder">

# Call Recorder

**Nagrywa rozmowę telefoniczną i przygotowuje z niej transkrypcję, podsumowanie i zadania.**

[![Najnowsza wersja](https://img.shields.io/github/v/release/hnizdiljan/call-recorder?label=wersja&color=B0400F)](https://github.com/hnizdiljan/call-recorder/releases/latest)
[![Testy](https://img.shields.io/github/actions/workflow/status/hnizdiljan/call-recorder/ci.yml?branch=main&label=testy)](https://github.com/hnizdiljan/call-recorder/actions/workflows/ci.yml)
![Android 14 lub nowszy](https://img.shields.io/badge/Android-14%2B-3DDC84)
[![Licencja MIT](https://img.shields.io/badge/licencja-MIT-555)](LICENSE)

[Pobieranie](#pobieranie) · [Co potrafi](#co-potrafi) · [Ile to kosztuje](#ile-to-kosztuje) · [Prywatność](#prywatność) · [Ograniczenia](#ograniczenia)

</div>

| Rozmowy | Transkrypcja i podsumowanie | Nowy kontakt z rozmowy | Zadania |
|:---:|:---:|:---:|:---:|
| <img src="docs/obrazky/pl/hovory.png" width="210" alt="Lista rozmów, każda z podsumowaniem i liczbą zadań"> | <img src="docs/obrazky/pl/hovor.png" width="210" alt="Rozmowa z odtwarzaczem, podsumowaniem i transkrypcją"> | <img src="docs/obrazky/pl/kontakt.png" width="210" alt="Karta z danymi rozmówcy, które aplikacja znalazła w transkrypcji"> | <img src="docs/obrazky/pl/ukoly.png" width="210" alt="Zadania i terminy ustalone w rozmowach"> |

<sub>Osoby, numery i rozmowy na zrzutach ekranu są zmyślone.</sub>

## Pobieranie

1. Na telefonie z Androidem 14 lub nowszym otwórz **[call-recorder.apk](https://github.com/hnizdiljan/call-recorder/releases/latest/download/call-recorder.apk)**. Link zawsze pobiera najnowszą wersję.
2. Otwórz pobrany plik i zezwól przeglądarce na instalowanie aplikacji.
3. W aplikacji otwórz **Ustawienia → Uprawnienia telefonu**. Aplikacja przeprowadzi cię przez wszystko, na co trzeba zezwolić.

Nową wersję instaluje się tak samo, dane pozostaną. Aplikacji nie ma w Google Play.

## Co potrafi

**Nagrywanie**
- Nagrywa każdą rozmowę samodzielnie, bez dotykania ekranu i bez roota.
- Nagrywa też rozmowy z aplikacji, na przykład Teams, Messenger, WhatsApp czy Telegram, i pokazuje przy nich nazwę rozmówcy.
- [Bezpośrednie nagrywanie](docs/primy-zaznam.md) rejestruje obie strony prosto z rozmowy, każdą na osobnej ścieżce.

**Transkrypcja i podsumowanie**
- Spisuje rozmowę, podsumowuje ją i wypisuje zadania z terminami.
- Samo rozpoznaje język rozmowy. Podsumowanie i zadania pisze w twoim języku, nawet gdy rozmowa toczy się w innym.
- Wybierasz, kto to zrobi: własne konto Azure, Google Gemini lub OpenAI albo [model bezpośrednio w telefonie](docs/modely-v-telefonu.md), za darmo i bez internetu.
- Może też tylko nagrywać, bez transkrypcji i bez płatnych usług.

**Praca z rozmowami**
- Podczas odtwarzania wyróżnia zdanie, które właśnie słychać.
- Wyszukuje w transkrypcjach i odpowiada na pytania dotyczące wszystkich rozmów (przez Azure).
- Rano przypomina o ustalonych zadaniach i spotkaniach i pomaga dodać je do kalendarza.
- Przy nieznanym numerze znajduje w transkrypcji imię i nazwisko, firmę i inne dane i proponuje nowy kontakt.
- Gdy ktoś dzwoni, przypomina, o czym była ostatnia rozmowa.

Aplikacja jest po polsku, czesku i angielsku. Używa języka telefonu, a zmienisz go w **Ustawienia → Język**.

## Ile to kosztuje

Aplikacja jest darmowa. Płacisz tylko za usługi, które samodzielnie połączysz, bezpośrednio ich dostawcom.

| Gdzie | Transkrypcja | Podsumowanie i zadania |
|---|---|---|
| W telefonie | za darmo | za darmo |
| Azure | około 0,10 USD za godzinę rozmowy | około 0,05–0,10 USD za godzinę rozmowy |
| Google Gemini | około 0,19 USD za godzinę rozmowy | – |
| OpenAI | – | mniej niż 0,01 USD za godzinę rozmowy |

Gdy przy bezpośrednim nagrywaniu każda strona jest spisywana osobno, transkrypcja kosztuje dwa razy tyle. Modele w telefonie są mniej dokładne niż Azure. Gemini wymaga też połączonego konta Azure, które spisuje rozmowy trwające 15 minut i dłużej.

## Prywatność

- Nagrania i transkrypcje pozostają w telefonie. Są wysyłane tylko do usług, które połączysz.
- Rozmów z prywatnymi kontaktami aplikacja nie nagrywa albo zostawia je tylko w telefonie.
- Klucze do usług są w telefonie zaszyfrowane, a aplikację można zablokować odciskiem palca.
- Stare nagrania mogą usuwać się same, transkrypcje pozostaną.
- Kopię zapasową na Dysku Google lub osobistym OneDrive włączasz samodzielnie.

> [!IMPORTANT]
> Za to, że wolno ci nagrać rozmowę i dalej ją przetwarzać, odpowiadasz ty. Zasady różnią się w poszczególnych krajach i często trzeba poinformować rozmówcę lub mieć jego zgodę.

## Ograniczenia

- Bez bezpośredniego nagrywania aplikacja nagrywa mikrofonem i potrzebuje do tego usługi ułatwień dostępu. Android nie pozwala zwykłej aplikacji nagrywać rozmowy bezpośrednio.
- W samochodzie i w słuchawkach Bluetooth mikrofon rejestruje tylko twój głos. Bezpośrednie nagrywanie nie zostało tam jeszcze sprawdzone na prawdziwej rozmowie.
- Rozmowy z Telegrama nagrywają się tylko z dostępem do powiadomień.
- Aplikacja została sprawdzona na telefonie Pixel 8 Pro. Na telefonie była używana z rozmowami po czesku; rozpoznawanie polskiego i angielskiego sprawdzono tylko z Azure na sztucznych nagraniach.

## Łączenie usług

Instrukcje pod linkami są po czesku.

| Usługa | Do czego | Jak |
|---|---|---|
| Azure | transkrypcja, podsumowanie i zadania | zasoby tworzy [`infra/provision.ps1`](infra/provision.ps1), adres i klucz podajesz w ustawieniach aplikacji |
| OpenAI | podsumowanie i zadania | klucz podajesz w ustawieniach aplikacji |
| Google Gemini | transkrypcja rozmów do 15 minut, obok Azure | klucz podajesz w ustawieniach aplikacji |
| Dysk Google | kopia zapasowa | [instrukcja](docs/google-disk.md) |
| Microsoft OneDrive | kopia zapasowa | [instrukcja](docs/onedrive.md) |

## Więcej informacji

- [Bezpośrednie nagrywanie rozmowy](docs/primy-zaznam.md) (po czesku)
- [Transkrypcja i podsumowanie bezpośrednio w telefonie](docs/modely-v-telefonu.md) (po czesku)
- [Budowanie, testy i wydanie nowej wersji](docs/vyvoj.md) (po czesku)
- Zmiany w wersjach znajdziesz w [Releases](https://github.com/hnizdiljan/call-recorder/releases) (po czesku) i w aplikacji w **Ustawienia → O aplikacji**.

Autorem jest [Jan Hnízdil](https://github.com/hnizdiljan). Kod jest na licencji [MIT](LICENSE). Ikony pochodzą z zestawu Tabler Icons; licencje użytych części są w [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), a modele do pobrania mają własne licencje, które aplikacja pokazuje przy wyborze.
