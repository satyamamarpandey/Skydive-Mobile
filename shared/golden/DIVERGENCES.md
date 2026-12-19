# Golden divergences

Intentional differences between the JavaScript implementation and a native port, by case hash (the `h` field of a line in
the `.jsonl` files), with the reason. A case listed here is skipped by that port's replay and nowhere else.

This file MUST stay empty (no rows) for `commands`, `textnorm`, `safety`, `permissions` and `instant`
(docs/NATIVE-APPS-SPEC.md 2.5). A mismatch in those modules is a build failure, not a divergence to accept.

| Case hash | Module | Port | Reason |
|---|---|---|---|

(none)
