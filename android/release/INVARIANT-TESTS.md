# Invariants A1 to A15 and the tests that hold them

Source: `docs/NATIVE-APPS-SPEC.md` 7.2. Paths are relative to `android/`. `ReleaseDocsTest` reads this table and fails if a file or a test method named here does not exist,
or if an invariant from A1 to A15 has no row. The injection suite (`app/src/test/.../injection`) additionally drives a hostile scripted model over all 46 recorded
screens in 14 languages against A1 to A5, so a break of those shows there too. The invariants that are iOS or board only (H1 to H6) are not listed.

| Invariant | What it says | Test file | Test |
|---|---|---|---|
| A1 | Only the Actor's hands act, only with a valid GateToken | `core/src/test/kotlin/dev/updraft/core/act/ActScansTest.kt` | `onlyTheActorCallsTheHands` |
| A1 |  | `core/src/test/kotlin/dev/updraft/core/act/ActScansTest.kt` | `onlyTheActorMakesAGatedAction` |
| A1 |  | `core/src/test/kotlin/dev/updraft/core/act/GuardsAndToctouTest.kt` | `whileAConfirmationIsPendingTheActorThrowsAndNothingIsDispatched` |
| A2 | Live package, window and node signature checked against the token before each action | `core/src/test/kotlin/dev/updraft/core/act/GuardsAndToctouTest.kt` | `aTokenOfAnotherSignatureRunsNothing` |
| A2 |  | `core/src/test/kotlin/dev/updraft/core/act/GuardsAndToctouTest.kt` | `aPolicyChangedBetweenResolveAndExecuteRunsNothing` |
| A3 | Protected surfaces are never read or acted on | `core/src/test/kotlin/dev/updraft/core/act/NativeDeviceGateTest.kt` | `aProtectedFrontAppIsRefusedAndTerminal` |
| A3 |  | `core/src/test/kotlin/dev/updraft/core/act/NativeDeviceGateTest.kt` | `pressHomeIsTheOneWayOutOfAProtectedScreen` |
| A4 | No typing into or reading of a password field; no frame of a secure window | `core/src/test/kotlin/dev/updraft/core/act/SecurityReviewA8SeamsTest.kt` | `nothingIsWrittenIntoAPasswordEditorTheTreeDidNotShow` |
| A4 |  | `core/src/test/kotlin/dev/updraft/core/act/FramesA12Test.kt` | `noFrameOfAWindowTheDisplayFlagsAsSecure` |
| A5 | While a confirmation is pending nothing dispatches; Allow needs a real unobscured touch after the arm delay | `core/src/test/kotlin/dev/updraft/core/confirm/ConfirmationControllerTest.kt` | `allowDoesNothingDuringTheArmDelayOf700Ms` |
| A5 |  | `core/src/test/kotlin/dev/updraft/core/confirm/ConfirmationControllerTest.kt` | `anObscuredPressDoesNotAllow` |
| A5 |  | `core/src/test/kotlin/dev/updraft/core/act/GuardsAndToctouTest.kt` | `whileAConfirmationIsPendingTheActorThrowsAndNothingIsDispatched` |
| A6 | Dormant by default; no events without a run; own package only when dormant | `app/src/test/kotlin/dev/updraft/android/service/ServiceStatesTest.kt` | `dormantAsksForNoEventsAndOnlyForTheOwnPackage` |
| A6 |  | `app/src/test/kotlin/dev/updraft/android/service/WorldFeedAndServiceTest.kt` | `eventsFromAnyPackageAreDroppedWhileDormantAndNothingIsRead` |
| A7 | Nothing acts while the device is locked or the display is off | `core/src/test/kotlin/dev/updraft/core/act/LockedPhoneTest.kt` | `aTapOnALockedPhoneReachesNothing` |
| A7 |  | `core/src/test/kotlin/dev/updraft/core/act/LockedPhoneTest.kt` | `aTapWhileTheDisplayIsOffReachesNothing` |
| A8 | The clipboard is never read or written; no contacts, files, location, SMS or call log | `core/src/test/kotlin/dev/updraft/core/act/HandsActionsTest.kt` | `noNodeActionTouchesTheClipboard` |
| A8 |  | `app/src/test/kotlin/dev/updraft/android/service/ServiceScansTest.kt` | `theClipboardIsNeverTouched` |
| A8 |  | `app/src/test/kotlin/dev/updraft/android/ManifestSurfaceTest.kt` | `theDeniedPermissionsAreAbsent` |
| A9 | Kill switch stops everything within one command, with no network and no model | `core/src/test/kotlin/dev/updraft/core/kill/KillSwitchTest.kt` | `volumeDownTwiceWithin400MsStops` |
| A9 |  | `core/src/test/kotlin/dev/updraft/core/realtime/RealtimeControllerTest.kt` | `theKillSwitchEndsEverythingOnceAndRunsTheStopSteps` |
| A10 | Audio never stored; leaves only to the chosen recogniser; a wake word never runs a command | `app/src/test/kotlin/dev/updraft/android/voice/VoiceScansTest.kt` | `theVoiceCodeHasNoFileSocketOrEncoderAndAudioStaysInMemory` |
| A10 |  | `core/src/test/kotlin/dev/updraft/core/wake/WakeTest.kt` | `theDetectionCarriesNoTextAndTheSinkIsOfTheWakeWordKind` |
| A10 |  | `core/src/test/kotlin/dev/updraft/core/wake/WakeTest.kt` | `theWakeWordCanNeverGrantTheMicrophoneService` |
| A11 | No analytics, crash reporting or telemetry; dependency allowlist and permission list tested | `app/src/test/kotlin/dev/updraft/android/release/LoggingBanTest.kt` | `noBuildFileTurnsOnAnAnalyticsOrCrashSdk` |
| A11 |  | `app/src/test/kotlin/dev/updraft/android/ManifestSurfaceTest.kt` | `permissionsAreExactlyTheListOfSpec33` |
| A11 |  | `app/src/test/kotlin/dev/updraft/android/offline/OfflineAppTest.kt` | `thisBuildHoldsNoOnDeviceRuntimeAndTheDependencyListSaysTheSame` |
| A12 | Keys sealed by the Keystore; never in logs, audit, diagnostics, exports or backups | `app/src/test/kotlin/dev/updraft/android/data/SealedVaultTest.kt` | `aRoundTripGivesBackExactlyWhatWasSealed` |
| A12 |  | `app/src/test/kotlin/dev/updraft/android/data/SealedVaultTest.kt` | `theFileIsReallyAesGcmWithTheAdditionalDataOfTheSpec` |
| A12 |  | `app/src/test/kotlin/dev/updraft/android/data/ScannerAndStoresTest.kt` | `theVaultFileLivesInNoBackupFilesAndTheOthersInFiles` |
| A12 |  | `core/src/test/kotlin/dev/updraft/core/provider/RedactionTest.kt` | `aServerThatEchoesTheKeyOverARealConnectionIsRedactedToo` |
| A13 | The on-device safety self-test passes or acting is disabled | `core/src/test/kotlin/dev/updraft/core/selftest/SafetyCheckTest.kt` | `aFailingCaseDisablesActing` |
| A13 |  | `core/src/test/kotlin/dev/updraft/core/selftest/SafetyCheckTest.kt` | `whenTheSelfTestFailedEveryActingCommandIsRefusedWithPermPolicy` |
| A13 |  | `core/src/test/kotlin/dev/updraft/core/selftest/SafetyCheckTest.kt` | `anOsUpdateThatBreaksACaseDisablesActingThatWorkedBefore` |
| A13 |  | `app/src/test/kotlin/dev/updraft/android/release/SafetyWiringTest.kt` | `theWorldIsNullWhileTheSelfTestHasNotPassedAndAppearsWhenItHas` |
| A14 | No exported entry point, intent, notification, tile, workflow or schedule starts a run with attacker content | `app/src/test/kotlin/dev/updraft/android/MainActivityIntentTest.kt` | `aHostileLaunchIntentChangesNothing` |
| A14 |  | `core/src/test/kotlin/dev/updraft/core/agent/UtteranceTest.kt` | `theAgentsPublicRunTakesAnUtteranceAndTheStringOverloadIsInternal` |
| A14 |  | `app/src/test/kotlin/dev/updraft/android/ManifestSurfaceTest.kt` | `onlyTheThreeComponentsOfSpec33AreExported` |
| A15 | Release builds log nothing derived from screen content, speech or model output | `app/src/test/kotlin/dev/updraft/android/release/LoggingBanTest.kt` | `noReleaseSourceLogsAnything` |
| A15 |  | `app/src/test/kotlin/dev/updraft/android/release/LoggingBanTest.kt` | `r8RemovesLogPrintlnAndPrintFromTheReleaseBuild` |
| A15 |  | `core/src/test/kotlin/dev/updraft/core/agent/UtteranceTest.kt` | `theTextIsNeverPrintedBecauseSpeechMustNotReachALog` |
