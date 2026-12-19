Board glue (USB HID, NimBLE command service, button/LED/watchdog) is phase F2 and not in this change.
Everything with logic is already in `../lib/proto` and tested on the host. See
`docs/NATIVE-APPS-SPEC.md` section 10.2 for what goes here.
