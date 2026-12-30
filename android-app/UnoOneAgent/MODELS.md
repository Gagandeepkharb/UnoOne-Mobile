<!-- UnoOne Mobile public edition. Modified for source publication. See root NOTICE.md. -->
# Models

**Public source edition.** The two bundled files referenced by the internal beta are absent. Without the recall table the app falls back to basic recall. Voice packs requiring the eSpeak archive cannot complete installation. Do not bypass file verification. See [the component guide](../../NOTICE.md).

## Phone checklist

The signed APKs use arm64-v8a and require Android 9 or newer. Gemma 4 E2B has an 8 GB RAM minimum and a 12 GB recommendation. Free space for the APK, staging, voice packs and verification is additional to the model size. Check **Model status** for live device checks.

1. Connect to unmetered Wi-Fi. On Home, choose **Automatic model setup** when offered. A separate prompt asks before a metered transfer.
2. Check **Model status** for installation and activation. If a transfer is interrupted, review the retained download before retrying. A staged file may need a new approval.
3. Open **Settings → Appearance & voice → Manage offline languages** to review verification. Reopen the app on an unmetered connection after automatic voice setup pauses. Keep existing app data intact.

## Brain

| Profile | Runtime | Size | Where to get it |
|---|---|---|---|
| Gemma 4 E2B (default) | LiteRT-LM | 2,588 MB | in-app: Settings → Model status → download |
| GUI-Owl 1.5 4B (experimental, optional) | llama.cpp (pinned) | ~2,951 MB (decoder + projector) | `mradermacher/GUI-Owl-1.5-4B-Instruct-GGUF`: `GUI-Owl-1.5-4B-Instruct.Q4_K_M.gguf` + `GUI-Owl-1.5-4B-Instruct.mmproj-Q8_0.gguf` |

Place GUI-Owl files under
`Android/data/com.unoone.agent/files/models/brain/gui-owl-1.5-4b-instruct-gguf/`, then refresh the
Models screen. UnoOne refuses to activate a model it cannot verify.

## Speech packs (sherpa-onnx)

English ASR, English wake word and English TTS are the baseline. Hindi, Bengali, Tamil, Telugu,
Kannada and Malayalam are supported. Assamese, Marathi, Gujarati, Punjabi, Odia and Urdu are marked
"planned" and have no packs yet — that is expected.

## Verification

Every artifact is SHA-256 checked against a pinned manifest before activation, and activation itself
requires an explicit, time-boxed approval (24 hours). When the approval lapses, the app keeps the
files and asks you to approve again.

## Licences

- Gemma: Gemma Terms of Use (Google).
- GUI-Owl: declared MIT on the model card, Apache-2.0 in the GGUF metadata — unresolved; no
  commercial-clearance claim.
- Speech packs and sherpa-onnx runtime: Apache-2.0.

See `THIRD_PARTY_NOTICES.md`.
