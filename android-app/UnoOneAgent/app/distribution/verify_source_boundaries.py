"""Cheap source-wiring regression gate, explicitly not a manifest-merger or runtime test."""
from pathlib import Path
import xml.etree.ElementTree as ET
root = Path(__file__).resolve().parents[2]
a = '{http://schemas.android.com/apk/res/android}'
t = '{http://schemas.android.com/tools}'
release = ET.parse(root / 'app/src/release/AndroidManifest.xml').getroot()
app = release.find('application')
# 2026-12-25: the overlay leaves debuggable unset (the platform then defaults to false); accept
# the explicit false as well, matching check_repo_invariants.py.
assert app.get(a+'debuggable') in (None, 'false')
assert 'not Play approved' in app.get(a+'label', '')
assert any(s.get(a+'name') == 'com.unoone.agent.accessibilitycontrol.UnoOneAccessibilityService' and s.get(t+'node') == 'remove' for s in app.findall('service'))
assert not release.findall('uses-permission'), 'Distribution overlay must add no permission'
assert 'DEVELOPMENT = false' in (root/'app/src/release/java/com/unoone/agent/distribution/DistributionBuild.kt').read_text()
assert 'DEVELOPMENT = true' in (root/'app/src/debug/java/com/unoone/agent/distribution/DistributionBuild.kt').read_text()
pkg=root/'app/src/main/java/com/unoone/agent'
runtime=(pkg/'task/NativeTaskRuntime.kt').read_text()
for marker in ['DistributionPolicy.admits(taskScope)', 'DistributionPolicy.admits(ctx.scope)', 'admissionValid = { DistributionPolicy.admits(taskScope)', 'fun submitOwl', 'fun submitVoiceOwl']:
    assert marker in runtime, marker
assert runtime.count('if (!DistributionPolicy.allowsDeviceAutomation()) return Admission.Rejected') >= 2
session=(pkg/'DeviceAgentSession.kt').read_text()
assert session.count('return needsUser(DistributionPolicy.RESTRICTED_REASON)') >= 3
assert 'DistributionPolicy.requireDeviceAutomation()' in session
owl=(pkg/'owl/OwlPhoneSession.kt').read_text()
assert owl.index('allowsDeviceAutomation(context)') < owl.index('ResourceEffects.execution()')
assert 'DistributionPolicy.requireDeviceAutomation(context)' in owl
adapter=(root/'accessibilitycontrol/src/main/java/com/unoone/agent/accessibilitycontrol/AndroidDeviceAdapter.kt').read_text()
assert adapter.count('AccessibilityDistributionPolicy.requireAllowed(service)') >= 8
service=(root/'accessibilitycontrol/src/main/java/com/unoone/agent/accessibilitycontrol/UnoOneAccessibilityService.kt').read_text()
assert 'disableSelf()' in service and 'AccessibilityDistributionPolicy.allows(this)' in service
organizer=(pkg/'organizer/LocalOrganizer.kt').read_text()
assert 'expectedGeneration: Long = GlobalTaskCancellation.generation): String = change(expectedGeneration)' in organizer
assert 'checkReview() // count() can suspend' in organizer
assert 'service.save(title, selected, expectedGeneration = generation)' in (pkg/'ui/chat/OrganizerRequestDialog.kt').read_text()
# 2026-12-25: the :securebrowser module and its native handler were removed by owner directive on
# 2026-12-20, so there is no browser safety-mode source left to pin here.
assert 'applicationId = "com.unoone.agent"' in (root/'app/build.gradle.kts').read_text()
print('PASS: distribution source wiring, release overlay, review generation (not merged APK/runtime evidence)')
