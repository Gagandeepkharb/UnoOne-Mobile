<!-- UnoOne Mobile public edition. Modified for source publication. See root NOTICE.md. -->
# Android engineering notes

Start with the [public contribution terms and pull request instructions](../../CONTRIBUTING.md).

## Ground rules

1. **Local-first is not negotiable.** No telemetry, no cloud account, no remote logging. A change
   that adds a network call must say so in the pull request and be off by default.
2. **Every change lands with a test.** Bug fixes get a test that fails before and passes after.
   Wording changes get a test that pins the owner-facing string.
3. **Honest refusals are passes.** If a capability is missing, say so; never fake success.
4. **No dead code.** If you delete a feature, delete it everywhere: code, tests, manifest entries,
   strings, docs and scripts.
5. **Model output is untrusted.** Never execute a tool call, argument or screen instruction without
   the existing validation layers.

## Pull requests

- Keep the diff focused; separate mechanical clean-ups from behaviour changes.
- Run the relevant unit suite before pushing (see `BUILDING.md`).
- Describe the device you tested on. A green unit suite is not device qualification.
- Do not include model weights, APKs or signing material.


## Signing (maintainers)

Keep signing credentials outside this checkout. Never publish a development-signed build. See [the build guide](BUILDING.md).
