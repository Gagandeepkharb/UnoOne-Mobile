# UnoOne S1 · Private beta notes

**0.12.0-beta · Build 13 · 29 December 2026**

These candidates are for controlled evaluation. Keep them local until the maintainer has cleared distribution and the exact signed build has passed the appropriate device checks. Both variants use `com.unoone.agent`. The Accessibility variant adds `-accessibility` to the version name.

## What changed

- Typing during listening works again. A request stays with its conversation. The newest follow-up waits visibly when the assistant is busy. Stop clears that queue.
- A full task journal can make room for new requests while retaining uncertain actions and pending decisions. Natural reminder requests from Home reach scheduling or review.
- Hands-free mode checks for the wake keyword. Speech readiness runs in the background. The voice reads short segments in order and prepares one ahead. The interface returns to ready after playback.
- The private build can copy eligible timed reminder titles to a verified WhatsApp self-chat. Daily summaries and individual copies have separate consent. The phone alert is independent.
- If another app takes the foreground or Android disconnects the service, UnoOne explains the interruption. Check the destination before retrying an action.
- Smart Deploy checks verified pack state before showing readiness. Metered and offline restrictions pause automatic voice transfers. Reopen on unmetered Wi-Fi to recheck.
- The default restricted build supports manual drafts and the calendar editor without granting screen automation. Approved automation remains available only in the separate private variant.
- Mail setup uses a read-only inbox check. The IMAP parser now handles Android’s regular expression rules. A grouped Gmail app password is accepted directly in the account form.
- The 20:00 digest on a prior development build stopped when Android disconnected Accessibility. The worker now waits for transient disconnections and screen locks before opening a draft. A prolonged interruption can still skip delivery.

## Scope of the evidence

Earlier in-place development builds on one Android 16 phone exercised typed chat, follow-up replacement, a persistent fact, local reminders, calendar read, note creation, a long story, hands-free date response and one authorized WhatsApp Business self-chat receipt. The observed idle window was ten minutes. The owner confirmed hearing the correct date.

A replay of the same 174-character reply had four gaps between Android audio-focus intervals. Their mean fell from about 2.76 seconds to 0.05 seconds with one-segment lookahead. This single measurement describes playback scheduling. It cannot measure audible silence, time to first sound or model speed. Cold startup still showed dropped frames. Repeat on a range of devices.

On the same handset, the next development update preserved the existing app, WhatsApp approvals and the earlier saved fact. The follow-up check exercised a fresh thread, date, calendar read, a short generated story, replay and Stop. One later playback had a gap of about 3.4 seconds between two focus requests measured from release to reacquisition. Chunking cannot guarantee gapless speech.

A later Gmail test opened the inbox read-only on the phone, reloaded the account and retrieved recent headers. No message was selected for reply. The model screen retained Gemma 4 E2B and showed it loaded on CPU. Offline Languages reported the English pack installed and hash-verified. The existing installation did not exercise a fresh model download.

The Android-only test class `PlatformTextParsingTest` checks a synthetic IMAP response and the optional GUI-Owl output format. Android rejected two regular expressions that desktop Java accepted. Android runtime tests now cover both cases.

## Acceptance checklist

Use a separate compatible test phone with informed consent and disposable data. Keep the existing development installation intact. Record each result against the exact APK hash, phone, Android version and permissions.

- [ ] Confirm a trusted release signer, matching SHA-256, arm64 Android 9+ support and a non-debug install. Exercise a first start and a same-signer update. Check startup performance.
- [ ] Check downloads, checksum failure handling, low storage, missing language packs, denied permissions and offline use. Never replace a personal model or database to test a failure.
- [ ] Try two threads, a saved fact after restart, a story with two queued questions, Stop during generation and Stop during multi-part playback. Check the microphone, wake cue, background noise and speech order.
- [ ] Try a timed alert, snooze, completion and a repeating reminder. Check after reboot, time-zone change, lock, battery saver and notification denial. Record late or missing alerts.
- [ ] Compare the agenda with a test calendar. Check a denied calendar, an empty day, an approved write to a disposable calendar and cancellation. Exercise file import and form filling with test documents.
- [ ] Confirm restricted builds have no self-send service. On the private build check revocation, wrong-chat refusal, interrupted foreground and a disconnected service. A live send needs explicit permission and a dedicated self-chat. Check both daily slots and a separate due title. Avoid repeating uncertain sends.
- [ ] Test external account connectors, permission changes and any write or destructive workflows only on authorized test accounts with disposable content. Record untested features explicitly. For Gmail, check read-only connection, an empty inbox, a normal mail query, refusal and removal on the test account. Use the included OPEN-FIRST.html after extracting a kit to check both the correct file and a damaged copy.

## Known limits and reporting

Incoming WhatsApp requests are unsupported. Android can defer or prevent cross-app delivery. Use a separate alarm for critical deadlines. A draft can persist in the destination app.

Send the maintainer a short reproduction with the APK hash, device model, OS, time, permissions, expected result and actual result. Remove private data from screenshots and logs. See [Privacy](../PRIVACY.md) and [Security](../SECURITY.md).
