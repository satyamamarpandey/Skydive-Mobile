// German stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'de',
  order: 'vo',
  seq: ["dann", "danach", "und dann", "anschließend", "als nächstes", "und danach"],
  and: ["und"],
  starters: ["sende", "schick", "schicke", "ruf", "rufe", "such", "suche", "schalte", "spiele", "spiel", "zeige", "zeig", "teile", "schließe", "wähle", "lies", "sag", "sage", "aktiviere", "deaktiviere", "mach", "mache"],
  neg: ["nicht", "nie", "niemals", "kein", "keine"],
  retract: ["nein warte", "warte", "moment", "einen moment", "warte mal", "eigentlich"],
  refer: ["das andere", "nicht das", "nicht das da", "ich meine das andere", "nein das andere"],
  undo: ["rückgängig", "mach das rückgängig", "mach rückgängig", "nimm das zurück"],
  amountTail: ["viel", "ein bisschen", "mehr", "zweimal", "etwas", "ein wenig", "weit"],
  frameFill: ["mal", "bitte", "doch", "schnell", "einfach"],
  frames: [{ kind: 'open', parts: ["mach", "auf"] }, { kind: 'open', parts: ["mache", "auf"] }, { kind: 'open', parts: ["ruf", "auf"] }, { kind: 'open', parts: ["rufe", "auf"] }, { kind: 'back', parts: ["geh", "zurück"] }, { kind: 'back', parts: ["gehe", "zurück"] }],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["stopp", "stop", "halt", "anhalten", "hor auf", "aufhoren", "stopp jetzt", "stoppen"],
    cancel: ["abbrechen", "abbruch", "brich ab", "storniere", "nein", "vergiss es", "lass es"],
    fill: ["bitte", "hey", "updraft"],
  },
};
