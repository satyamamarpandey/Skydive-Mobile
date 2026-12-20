# Submitting the Updraft guide app (iOS)

The guide app is submitted **first and on its own** (docs/NATIVE-APPS-SPEC.md 8.6). It is the four targets in `ios/project.yml`
(`Updraft`, `UpdraftBroadcast`, `UpdraftShare`, `UpdraftWidgets`) and the `GuideCore` package. It has no Bluetooth, no HID bridge, no firmware
and no code that taps, types or opens anything in another app: its only hands are `NullHands`. The iPhone controller (spec section 9, phases I10
to I15) is a separate later submission, and a refusal of it cannot sink this one. `node scripts/native/ios-validate.mjs` (check 6) and
`SubmissionPackTests` fail if anything on that list creeps into this build or if these pages go missing.

| Page | What it is for |
|---|---|
| `REVIEW-NOTES.md` | the text for App Store Connect > App Review Information, the demo path, the video script, how each review risk in spec 8.6 is answered |
| `PRIVACY-LABELS.md` | the App Privacy answers, the privacy manifest, export compliance, age rating, and a privacy-policy paragraph |
| `CONSENT-COPY.md` | every consent, disclosure and permission sentence, verbatim (kept equal to the app by a test) |
| `TESTFLIGHT-CHECKLIST.md` | from a clean Mac to an external TestFlight build, then to review |
| `LISTING.md` | name, subtitle, description, keywords, screenshots to take |
| `ACTION-BUTTON-RECIPE.md` | the Shortcuts recipe for the Action Button and Back Tap (phase I6) |
| `../../docs/DEVICE-TEST-CHECKLIST.md` | the "iOS guide app" section: what a person must check on a real iPhone |

What this folder cannot do: nothing here has an Apple account, a Mac or an iPhone behind it. The owner items are marked **(owner)** and gathered in
section "Owner items" of `TESTFLIGHT-CHECKLIST.md`. Not compiled locally; verified only by the macOS workflow.

The controller's own pages (a separate, later submission, written but not finished until the owner's 9.7 go/no-go) are `CONTROLLER-SETUP-GUIDE.md`, `CONTROLLER-REVIEW.md` (App Review notes and the pre-submission question) and `CONTROLLER-INVARIANTS.md` (H1 to H6 and their tests). They are not part of this pack: the guide app is submitted on its own and needs none of them.
