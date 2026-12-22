<div align="center">

[Čeština](README.md) · **English** · [Polski](README.pl.md)

<img src="docs/obrazky/ikona.svg" width="112" alt="Call Recorder icon">

# Call Recorder

**Records a phone call and turns it into a transcript, a summary and tasks.**

[![Latest version](https://img.shields.io/github/v/release/hnizdiljan/call-recorder?label=version&color=B0400F)](https://github.com/hnizdiljan/call-recorder/releases/latest)
[![Checks](https://img.shields.io/github/actions/workflow/status/hnizdiljan/call-recorder/ci.yml?branch=main&label=tests)](https://github.com/hnizdiljan/call-recorder/actions/workflows/ci.yml)
![Android 14 or newer](https://img.shields.io/badge/Android-14%2B-3DDC84)
[![MIT licence](https://img.shields.io/badge/licence-MIT-555)](LICENSE)

[Download](#download) · [What it does](#what-it-does) · [What it costs](#what-it-costs) · [Privacy](#privacy) · [Limitations](#limitations)

</div>

| Calls | Transcript and summary | New contact from a call | Tasks |
|:---:|:---:|:---:|:---:|
| <img src="docs/obrazky/en/hovory.png" width="210" alt="List of calls, each with its summary and number of tasks"> | <img src="docs/obrazky/en/hovor.png" width="210" alt="A call with the player, summary and transcript"> | <img src="docs/obrazky/en/kontakt.png" width="210" alt="Card with the caller’s details the app found in the transcript"> | <img src="docs/obrazky/en/ukoly.png" width="210" alt="Tasks and dates agreed on in calls"> |

<sub>The people, numbers and calls in the screenshots are made up.</sub>

## Download

1. On a phone with Android 14 or newer, open **[call-recorder.apk](https://github.com/hnizdiljan/call-recorder/releases/latest/download/call-recorder.apk)**. The link always downloads the latest version.
2. Open the downloaded file and allow your browser to install apps.
3. In the app, open **Settings → Phone permissions**. It guides you through everything that needs to be allowed.

Install new versions the same way; your data stays. The app is not on Google Play.

## What it does

**Recording**
- Records every call automatically, without tapping and without root.
- Records calls from apps too, such as Teams, Messenger, WhatsApp or Telegram, and shows the caller’s name.
- [Direct recording](docs/primy-zaznam.md) captures both sides straight from the call, each on its own track.

**Transcript and summary**
- Transcribes the call, summarises it and lists tasks with their dates.
- Detects the language of the call. Summaries and tasks are written in your language, even when the call is in another one.
- You choose what does the work: your own Azure, Google Gemini or OpenAI account, or [a model right on the phone](docs/modely-v-telefonu.md), free and without the internet.
- It can also just record, without transcripts and without paid services.

**Working with calls**
- During playback it highlights the sentence being spoken.
- Searches transcripts and answers questions about all your calls (with Azure).
- Reminds you in the morning of tasks and meetings you agreed on and helps you add them to your calendar.
- For an unknown number, it finds the name, company and other details in the transcript and suggests a new contact.
- When someone calls, it reminds you what you last talked about.

The app is in English, Czech and Polish. It follows the language of the phone, and you can change it in **Settings → Language**.

## What it costs

The app is free. You pay only for the services you connect yourself, directly to their providers.

| Where | Transcript | Summary and tasks |
|---|---|---|
| On the phone | free | free |
| Azure | about 0.10 USD per hour of calls | about 0.05–0.10 USD per hour of calls |
| Google Gemini | about 0.19 USD per hour of calls | – |
| OpenAI | – | less than 0.01 USD per hour of calls |

When direct recording transcribes each side separately, the transcript costs twice as much. Models on the phone are less accurate than Azure. Gemini also needs Azure connected, which transcribes calls of 15 minutes or more.

## Privacy

- Recordings and transcripts stay on the phone. They are sent only to services you connect.
- Calls with private contacts are not recorded, or stay on the phone only.
- Service keys are encrypted on the phone, and you can lock the app with your fingerprint.
- Old recordings can be deleted automatically; transcripts stay.
- Backup to Google Drive or a personal OneDrive is off until you turn it on.

> [!IMPORTANT]
> You are responsible for being allowed to record and process a call. The rules differ from country to country, and you often need to tell the other person or have their consent.

## Limitations

- Without direct recording, the app records with the microphone and needs the accessibility service for that. Android does not let an ordinary app record a call directly.
- In a car or with Bluetooth headphones, the microphone captures only your voice. Direct recording has not yet been tried there on a real call.
- Telegram calls are recorded only when notification access is allowed.
- The app has been tried on a Pixel 8 Pro. On the phone it was used with Czech calls; recognition of English and Polish was checked only with Azure on artificial recordings.

## Connecting services

The linked guides are in Czech.

| Service | What for | How |
|---|---|---|
| Azure | transcript, summary and tasks | [`infra/provision.ps1`](infra/provision.ps1) creates the resources; enter the address and key in the app settings |
| OpenAI | summary and tasks | enter the key in the app settings |
| Google Gemini | transcripts of calls under 15 minutes, alongside Azure | enter the key in the app settings |
| Google Drive | backup | [guide](docs/google-disk.md) |
| Microsoft OneDrive | backup | [guide](docs/onedrive.md) |

## More information

- [Direct call recording](docs/primy-zaznam.md) (in Czech)
- [Transcripts and summaries right on the phone](docs/modely-v-telefonu.md) (in Czech)
- [Building, testing and releasing a new version](docs/vyvoj.md) (in Czech)
- See what changed in [Releases](https://github.com/hnizdiljan/call-recorder/releases) (in Czech) or in the app under **Settings → About**.

Made by [Jan Hnízdil](https://github.com/hnizdiljan). The code is under the [MIT](LICENSE) licence. Icons come from Tabler Icons; licences of the parts used are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), and downloadable models have their own licences, which the app shows when you choose one.
