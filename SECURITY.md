# Security policy

## Supported versions

Only the latest release is supported.

## Reporting a vulnerability

Use GitHub private vulnerability reporting:
<https://github.com/satyamamarpandey/Skydive-Mobile/security/advisories/new>

Please include: what you found, the steps or a proof of concept, the browser and version, and the Updraft version (Settings, bottom line). We acknowledge reports within 5 working days.

## In scope

- The app, its service worker and its security headers.
- Bypasses of the safety gate or the permission model.
- Handling of API keys and other stored data.

## Out of scope

- Your model provider's own service.
- Bugs in the browser itself.
- Attacks that need physical access to an unlocked device.
- Social engineering.
- The practice phone being "fake": it is a simulation by design.

## Bug bounty

None yet. A bounty will be considered after the first external penetration test's findings are fixed (`docs/PENTEST-SCOPE.md` is the brief for that test). Reports are still welcome in the meantime and are credited, if you want to be named, in the release notes.

## Safe harbour

We will not pursue action against anyone who researches in good faith, stays within this policy, avoids harming other people's data, and gives us reasonable time to fix an issue before disclosing it.
