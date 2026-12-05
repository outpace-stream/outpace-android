# Descriptor Relay Implementation Plan

> **For agentic workers:** Follow the test-first steps and verify each task before moving on.

**Goal** Add an optional descriptor relay to the Android app-managed engine.

**Architecture** Store one validated relay URL and optional token in private preferences. On engine v1.5.0 and newer, configure the resolver through the existing process environment and apply changes through the local engine's restart banner.

## Validate and launch

- [x] Test HTTPS URLs, loopback HTTP, malformed addresses, token validation and redaction, and environment output with an older engine, no relay, or no token.
- [x] Run the new tests before adding the relay model and launch mapping.
- [x] Add the pure Kotlin `DescriptorRelay` model, map it through `EngineSettings.env`, and gate launch configuration on the selected release version in `EngineService`.
- [x] Store URL and token together in one private preferences entry and revalidate on read. Run the new tests.

## Configure and verify

- [x] Add a version-gated local settings row and a D-pad-usable dialog for the URL and optional masked token. Provide removal and explain that the relay receives lookups and is trusted for content-ID answers.
- [x] Update the app guide and design with the settings scope, restart behavior, and token handling.
- [x] Run the Android CI commands and identifier check. Use a configured local engine with a test relay to verify request routing and authentication without recording tokens or live identifiers.
- [x] Verify authenticated playback with the catalog unreachable. In a loopback-only Linux network, the released v1.5.1 engine used a relay configured with the app's `token-env` format. The configured catalog port refused connections, the relay received one authenticated lookup, and the engine reported `playing` with `resolution.source=resolver`. FFmpeg decoded 60 frames from the generated broadcast.
