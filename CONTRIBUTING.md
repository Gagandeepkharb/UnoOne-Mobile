# Your first UnoOne Mobile change

[Pick a starter issue](https://github.com/inbharatai/UnoOne-Mobile/labels/good%20first%20issue) · [Discuss an idea](https://github.com/inbharatai/UnoOne-Mobile/discussions) · [Report a bug](https://github.com/inbharatai/UnoOne-Mobile/issues/new?template=bug.yml)

You can help without an Android phone. Try the repository check, improve a transcript or contribute a reproducible test. For a larger change, share the use case in Discussions first so other builders can help narrow it down.

## In five minutes

1. Fork this repository. Mark it as an unofficial development fork using [the sample notice](NOTICE.md).
2. Clone your fork and create a branch for one change.
3. From the repository root, run the checks below with Python 3.10 or newer. No downloads or credentials are needed for this step.

```bash
git switch -c docs/first-change
python3 tools/check_project.py
```

4. Edit a guide, improve an example or add a small regression test. Run the check again. For Kotlin changes, run the relevant unit suite from [the Android build guide](android-app/UnoOneAgent/BUILDING.md).
5. Open a pull request against `main`. Include the problem, expected behavior, steps to verify, test output summary and what you couldn't check.

## Small changes with real impact

| Interest | Start here | Done when |
| --- | --- | --- |
| Language and accessibility | [Video transcripts](android-app/UnoOneAgent/docs/GUIDES.md) | A new reader can follow the flow without sound or a phone. |
| Reliability | [Reminder code](android-app/UnoOneAgent/app/src/main/java/com/unoone/agent/life) | An invented example has a test for both success and interruption. |
| Device compatibility | [Model management](android-app/UnoOneAgent/modelmanager) | The failure explains the limitation and preserves the previous setup. |
| Voice | [Voice module](android-app/UnoOneAgent/voice) | Playback, cancellation and the next request all behave consistently. |

## Protect the person using the phone

- Keep local features usable offline. Explain any new network call, keep it optional and never add tracking.
- Treat model output and screen content as untrusted. Preserve approval checks. An attempted send does not prove delivery.
- Use synthetic data. Never post logs, voice recordings, phone numbers, emails, model files, APKs or signing material. [Report security issues privately](SECURITY.md).
- A local unit test is evidence for the code it covers. Label device observations separately.

## Rights and reviews

Read [the license](LICENSE), [component scope](NOTICE.md) and [community standards](CODE_OF_CONDUCT.md) before contributing. Submit work you have the right to share. You keep your copyright. By contributing original material under our community terms you authorize InBharat AI to maintain it and distribute it in official releases, including binaries. Keep applicable upstream terms and disclose the origin of third-party material. Contributions to existing Apache-licensed code retain applicable Apache rights.

Build locally, share a linked development fork and send a pull request. Do not market a fork as official or redistribute a renamed product containing community-licensed material without permission.
