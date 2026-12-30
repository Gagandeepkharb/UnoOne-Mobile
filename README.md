<!-- UnoOne Mobile public edition. Modified for source publication. See root NOTICE.md. -->
<div align="center">

<img src="brand/unoone-mobile.svg" width="82" alt="UnoOne Mobile logo" />

# UnoOne Mobile

**An Android assistant that remembers what you tell it and runs on your phone.**

[Try the 30-second tour](android-app/UnoOneAgent/docs/media/tour.mp4) · [Build on Linux](android-app/UnoOneAgent/BUILDING.md) · [Report a bug](https://github.com/inbharatai/UnoOne-Mobile/issues/new?template=bug.yml) · [Find a first issue](https://github.com/inbharatai/UnoOne-Mobile/labels/good%20first%20issue)

[Local test report](TESTING.md) · [GitHub Actions](https://github.com/inbharatai/UnoOne-Mobile/actions/workflows/checks.yml) · [Roadmap](ROADMAP.md)

</div>

> **Source preview · Android 9+ · ARM64.** You can build and test the app and contribute a change today. The downloadable beta is still in device testing. There is no official APK on this page.

## Try a conversation

| Say or type | What to look for |
| --- | --- |
| “Remember that my bicycle is teal.” | Reopen UnoOne and ask “What color is my bicycle?” |
| “Remind me in two minutes to water the basil.” | Review the time. A local notification should appear even without WhatsApp. |
| “What’s on my calendar today?” | Grant read access only if you want to share your agenda with the assistant. |
| “Write a short story about a lighthouse.” | Read the reply or try playback with a compatible voice. Press Stop to interrupt it. |

| [![Ask a question on Android](android-app/UnoOneAgent/docs/media/chat.png)](android-app/UnoOneAgent/docs/media/chat.png) | [![Save a shopping note](android-app/UnoOneAgent/docs/media/notes.png)](android-app/UnoOneAgent/docs/media/notes.png) | [![Open the conversation library](android-app/UnoOneAgent/docs/media/library.png)](android-app/UnoOneAgent/docs/media/library.png) | [![Inspect model requirements](android-app/UnoOneAgent/docs/media/models.png)](android-app/UnoOneAgent/docs/media/models.png) |
| :---: | :---: | :---: | :---: |
| Ask | Remember | Revisit | Check fit |

*Earlier development build.* Watch [the app tour](android-app/UnoOneAgent/docs/media/tour.mp4), [reminder setup](android-app/UnoOneAgent/docs/media/reminders.mp4) or [opening Calculator](android-app/UnoOneAgent/docs/media/device.mp4). All three are silent. [Transcripts and recording notes](android-app/UnoOneAgent/docs/GUIDES.md) explain which scenes are illustrated or retimed.

## Start building

**Five-minute contribution.** With Git and Python 3.10+, check links, branding, packaging boundaries and the Gradle wrapper without an SDK, model, account or connected phone.

```bash
git clone https://github.com/inbharatai/UnoOne-Mobile.git
cd UnoOne-Mobile
python3 tools/check_project.py
```

**Android developers.** Using Linux or WSL2 with JDK 21, Android SDK 35 and Build Tools 35.0.0, try the core tests first. The initial run downloads Gradle dependencies.

```bash
cd android-app/UnoOneAgent
./gradlew --no-parallel --max-workers=2 :core:testDebugUnitTest
```

For an installable development build follow [the full setup](android-app/UnoOneAgent/BUILDING.md). Use a test device. A debug build is signed differently from official builds. Never remove a working installation to resolve a conflict.

## What works where

- **On the phone** — Chat, notes, saved facts and reminders use local storage. Gemma 4 E2B runs on the phone after a separate download of about 2.6 GB. It needs at least 8 GB RAM, with 12 GB recommended. [Model options](android-app/UnoOneAgent/MODELS.md)
- **Optional connections** — Gmail uses read-only IMAP. Online lookups and other apps can move data off the device. Use fictional content when testing. [Privacy and permissions](android-app/UnoOneAgent/PRIVACY.md)
- **WhatsApp** — Review ordinary drafts in WhatsApp and press Send yourself. The Accessibility variant also supports opt-in copies to your own chat. A development phone received one verified reminder. A daily summary was missed when the service disconnected. Both scheduled slots need confirmation. There is no QR pairing or incoming command bot.
- **Public checkout** — The public JNI adapter calls RustCrypto Argon2id. The earlier vault workspace, optional recall vectors and eSpeak pronunciation archive are excluded. Basic recall and a small English synonym list remain available. Semantic recall and speech packs requiring that archive are limited. [Component details](NOTICE.md)

## Build with us

[Good first issues](https://github.com/inbharatai/UnoOne-Mobile/labels/good%20first%20issue) · [Propose a feature](https://github.com/inbharatai/UnoOne-Mobile/issues/new?template=feature.yml) · [Ask a question](https://github.com/inbharatai/UnoOne-Mobile/discussions) · [Report a vulnerability privately](SECURITY.md)

| If you enjoy… | A useful first contribution |
| --- | --- |
| Android reliability | [Test a reminder that crosses midnight](https://github.com/inbharatai/UnoOne-Mobile/issues/3) in the Asia/Kolkata time zone. |
| Indian languages | [Translate the first tour into Hindi](https://github.com/inbharatai/UnoOne-Mobile/issues/1) or propose another language. |
| Running models locally | [Explain what to do when a download runs out of space](https://github.com/inbharatai/UnoOne-Mobile/issues/2). |

Read [Contributing](CONTRIBUTING.md) and [the roadmap](ROADMAP.md). You can follow development through **Watch → Custom → Releases**.

## Forks and attribution

You can study the code, build locally, report issues, create a clearly marked development fork and send pull requests. The [community license](LICENSE) reserves redistribution and rebranding of the material it covers. The existing Apache 2.0 and other upstream rights remain in effect. [See exactly which terms apply](NOTICE.md).

Built by [InBharat AI](https://github.com/inbharatai) · [Help](SUPPORT.md) · [Community standards](CODE_OF_CONDUCT.md) · [Brand assets](brand/README.md) · [Beta device checklist](android-app/UnoOneAgent/docs/BETA.md)
