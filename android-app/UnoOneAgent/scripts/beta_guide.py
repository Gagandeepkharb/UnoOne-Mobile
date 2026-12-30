"""Build an offline first-run guide from scripts/verify_beta.py output."""
from html import escape
import json
from pathlib import Path
import re
import sys


def render(meta):
    private = meta["accessibility"]
    if not isinstance(private, bool) or not isinstance(meta["bytes"], int) or meta["bytes"] <= 0:
        raise ValueError("Invalid variant or size")
    digest, signer = meta["sha256"], meta["signer_sha256"]
    if not all(re.fullmatch("[0-9a-f]{64}", d) for d in (digest, signer)):
        raise ValueError("Expected SHA-256 values")
    label = "Private Accessibility" if private else "Restricted"
    return (PAGE.replace("@@VARIANT@@", label)
            .replace("@@INTEGRATION@@", ACCESS if private else RESTRICTED)
            .replace("@@DIGEST@@", digest).replace("@@SIGNER@@", signer)
            .replace("@@SIZE@@", str(meta["bytes"]))
            .replace("@@BUILD@@", escape(str(meta["version_code"])))
            .replace("@@FILE@@", escape(meta["file"])))


RESTRICTED = """<p>WhatsApp opens manual drafts. You review and send each message.
This version does not automate your screen or send automatic WhatsApp updates.</p>"""

ACCESS = """<p>For optional self-updates, review the Accessibility disclosure and use your own
verified <b>Message yourself</b> chat. This access can read and operate other apps.
In Safety &amp; approvals, daily updates and individual reminder titles have separate switches.
Keep both off for your first alert. Leave your phone awake and unlocked for delivery.
Check WhatsApp before you retry anything. Incoming messages cannot control UnoOne.</p>"""

PAGE = """<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">
<title>UnoOne · @@VARIANT@@ setup</title>
<style>
:root{color-scheme:light;--ink:#122e32;--p:#09645c;--line:#c2d7d1;--sheet:white;--bg:#f1f6f3;--muted:#486361}
body{margin:0;background:var(--bg);color:var(--ink);font:1rem/1.54 system-ui,sans-serif}
main{max-width:42rem;margin:auto;padding:1.3rem 1rem 4rem}
header{border-top:5px solid var(--p);padding:1rem 0 .4rem}
small{font-weight:750;letter-spacing:.09em;color:var(--p)}
h1{font-size:clamp(1.75rem,7vw,2.5rem);line-height:1.14;letter-spacing:-.04em;margin:.7rem 0}
h2{font-size:1.2rem;margin:0 0 .55rem;line-height:1.35}
p{margin:.65rem 0}section{border:1px solid var(--line);background:var(--sheet);border-radius:1rem;padding:clamp(.9rem,4vw,1.5rem);margin:1rem 0}
code{display:block;overflow-wrap:anywhere;color:var(--muted);font-size:.88rem}
a,summary{color:var(--p);font-weight:680}summary{padding:.65rem 0;cursor:pointer}
ol{padding-left:1.4rem}li{margin:.65rem 0}input,select{font:inherit;max-width:100%;margin-top:.4rem}
select{width:100%;padding:.7rem;border:1px solid var(--muted);border-radius:.55rem;background:var(--sheet);color:var(--ink)}
input::file-selector-button{color:white;background:#07655c;border:0;padding:.8rem 1.1rem;border-radius:.7rem;font:inherit;font-weight:bold}
output{display:block;margin:.7rem 0 0;padding:.8rem;border-left:.24rem solid var(--p);background:var(--bg)}
output[data-kind="stop"]{border-color:#d96434}label{display:block;margin:.8rem 0 0}
@media(prefers-color-scheme:dark){:root{color-scheme:dark;--ink:#f2fcf8;--p:#79e3ce;--line:#36605b;--sheet:#122b2c;--bg:#0b2021;--muted:#bad7d4}}
</style></head>
<body><main>
<header><small>UNOONE &nbsp; / &nbsp; S1 &nbsp; · &nbsp; BUILD @@BUILD@@</small>
<h1>Set up the @@VARIANT@@ beta</h1>
<p>Private evaluation only. Start after the maintainer approves this build. Use a spare phone and test data.</p></header>
<section><h2>1 &nbsp; Check your phone</h2>
<p>Open About phone in Android Settings. Check the Android version and physical RAM. If unsure about 64-bit support, ask the maintainer to confirm your model.</p>
<label>Android and processor<select id="os">
<option value="">Choose your phone type</option><option value="ok">Android 9 or newer with arm64-v8a</option>
<option value="no">Older Android, 32-bit or x86</option><option value="">Unsure</option></select></label>
<label>Physical memory<select id="ram"><option value="">Choose installed RAM</option>
<option value="low">Under 8 GB</option><option value="min">8 GB to under 12 GB</option>
<option value="rec">12 GB or more</option></select></label>
<output id="fit" aria-live="polite">Check both fields. UnoOne performs a separate device and free space check.</output>
</section>
<section><h2>2 &nbsp; Check the download</h2>
<p>Extract the ZIP first. Confirm the file and certificate fingerprints with your maintainer through a trusted channel.</p>
<code>@@FILE@@</code>
<label>Pick the included APK to compare its SHA-256 here. The file stays on this device.
<input id="apk" type="file" accept=".apk,application/vnd.android.package-archive"></label>
<output id="match" aria-live="polite">No file checked. If this viewer blocks file checks, use the fingerprints below.</output>
<details><summary>Expected fingerprints</summary>APK SHA-256<code>@@DIGEST@@</code>Signing certificate SHA-256<code>@@SIGNER@@</code></details>
<p>A match checks file integrity only. A trusted maintainer must confirm the signing certificate. Both builds share a package name. If Android reports a conflict, stop. Keep the existing installation and its data.</p>
</section>
<section><h2>3 &nbsp; Start UnoOne</h2>
<ol><li>Open the verified APK in Files. Review the Android prompts. Stop if Android blocks installation and share the exact error with the maintainer.</li>
<li>Connect to unmetered Wi-Fi. Tap <b>Automatic model setup</b> on Home if offered. The default model is about 2.6 GB. Keep extra space for verification and separate voice packs.</li>
<li>Open <b>Model status</b> to follow progress. Follow any activation prompt. Open <b>Offline Languages</b> to review speech packs. Grant the microphone for voice and notifications for alerts.</li>
<li>Ask “What is the date today?” Then try a two-minute reminder with a harmless title. Check the phone alert. Keep a separate alarm for critical deadlines.</li></ol>
<details><summary>Download interrupted?</summary><p>Check free space, Offline-only and your connection. Reopen UnoOne on unmetered Wi-Fi. Check Model status before resuming. A staged file may still need verification or approval. Keep your existing model and app data.</p></details>
<details><summary>WhatsApp in this build</summary>@@INTEGRATION@@</details>
<details><summary>Optional Gmail connection</summary><p>Choose Mail accounts. Use a Google app password only in the password field, then tap Connect and test. Skip this step if unavailable. Never put a password in chat, feedback or screenshots. UnoOne reads the inbox. You review and send drafts in your email app.</p></details>
</section>
<a href="docs/watch.html">Watch the three silent guides</a>
<p>For help, share your phone model, Android version, build number and the steps privately. Remove personal information.</p>
<script>
'use strict';
const el = id => document.getElementById(id);
function show(id,text,stop=false){
 const node=el(id);node.textContent=text;node.dataset.kind=stop?'stop':'info';
}
function checkDevice(){
 const os=el('os').value, ram=el('ram').value;
 if(os==='no')return show('fit','This APK requires Android 9 or newer and arm64-v8a. Stop here.',true);
 if(ram==='low')return show('fit','The default chat model requires at least 8 GB of physical RAM. Skip the large download.',true);
 if(os!=='ok'||!ram)return show('fit','Confirm Android, processor and RAM before downloading.');
 show('fit',(ram==='min'?'Minimum memory tier. 12 GB is recommended.':'Recommended memory tier. ')+'UnoOne still checks live memory and storage before activation.');
}
el('os').onchange=el('ram').onchange=checkDevice;
let ticket=0;
el('apk').onchange=async function(){
 const current=++ticket, file=this.files[0];
 if(!file)return show('match','No file checked.');
 if(file.size!==@@SIZE@@)return show('match','File size differs. Stop and check the download.',true);
 show('match','Checking the file on this device…');
 try {
   const data=await file.arrayBuffer();
   const hash=await crypto.subtle.digest('SHA-256',data);
   if(ticket!==current)return;
   const hex=Array.from(new Uint8Array(hash),b=>b.toString(16).padStart(2,'0')).join('');
   if(hex==='@@DIGEST@@')show('match','File hash matches this guide. Confirm the signer and hash independently before installing.');
   else show('match','Hash mismatch. Do not install this file.',true);
 } catch(e) {
   if(ticket===current)show('match','This viewer cannot verify the file. Ask the maintainer to check the fingerprints before installing.',true);
 }
};
</script></main></body></html>
"""


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit("Usage: python3 scripts/beta_guide.py inspection.json OPEN-FIRST.html")
    result = render(json.loads(Path(sys.argv[1]).read_text(encoding="utf-8")))
    Path(sys.argv[2]).write_bytes(result.encode("utf-8"))
