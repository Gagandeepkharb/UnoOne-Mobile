# Development versus restricted release

**Neither distribution is claimed to be Google Play approved.**

- Debug retains `com.unoone.agent`, existing storage and developer/disability UI. It retains existing guarded Accessibility capabilities; this is a development-only build, not a distributable general-assistant Accessibility exemption. Consent and safety preferences are not policy approval.
- Release is deliberately conservative: its manifest removes the broad Accessibility service and explicitly sets `debuggable=false`; the launcher label says “restricted; not Play approved”. All `UI_READ`/`UI_WRITE` task scopes (including deterministic commands, read screen, OCR scope, and Owl) are denied at native task admission and command dispatch. Device/Owl direct session entry and ownership checkpoints also reject. Notes, organizer, local conversation and non-UI capabilities remain subject to their own existing gates.
- Variant source-set constants are immutable. A new variant must provide its own `DistributionBuild`; there is no preference/intent/model/remote-config unlock. Actual Accessibility service and adapter observation/dispatch independently require the **host APK** debuggable bit, not the library variant or device Developer Options.
- Legacy browser OFF retains standard native classification and now says so truthfully. WebView browsing is not Accessibility; this patch does not blanket-disable it or grant new authority.
- `DistributionPolicy.label` and `APP_FUNCTIONS_STATUS` are available for existing UI owners. No disability UI is removed or relabelled as a verified accessibility-tool exemption. Debug service connection logging explicitly says development-only / not Play approved.
- AppFunctions is experimental and cross-app execution is permission-gated. It is **not integrated**, no caller access is asserted, and no AppFunctions or other dangerous permission is added.

## Source policy, not a compliance certificate

Google Play prohibits Accessibility automation that autonomously initiates, plans and executes actions/decisions. Deterministic narrow human-defined automation is distinguished, and verified disability-first accessibility tools have a core-purpose exception. A general assistant with incidental disability benefits does not qualify simply by setting `isAccessibilityTool`.

Sources consulted:
- https://support.google.com/googleplay/android-developer/answer/10964491?hl=en
- https://support.google.com/googleplay/android-developer/answer/16558241?hl=en
- https://developer.android.com/ai/appfunctions

The release service removal is broader than the minimum deterministic exception because no reviewed production accessibility feature/declaration is supplied here. Future narrow services need a new explicit design and policy review, not removal of these checks. Remaining permissions, data safety, foreground services, target SDK, store declaration and other release requirements need separate review.

## Verification

Run `python3 app/distribution/verify_source_boundaries.py` from anywhere. This verifies source wiring only. Run `DistributionPolicyTest` in **both debug and release** test variants, plus `AccessibilityReleaseBoundaryTest`, `OrganizerReviewPolicyTest` and `LocalOrganizerSaveGenerationTest` (the securebrowser tests went with that module on 2026-12-20).

Before distributing, inspect the **merged release manifest / APK** (service absent, debuggable false, debug command receiver absent), exercise direct native admission and actual accessibility dispatch on device, and retest the debug identity/data upgrade path. Source checks and host JVM fixtures do not prove APK merging, native runtime behavior, device qualification or Play approval.
