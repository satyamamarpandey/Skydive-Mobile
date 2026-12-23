// French stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'fr',
  order: 'vo',
  seq: ["puis", "ensuite", "et puis", "et ensuite", "apres ca", "apres cela", "alors"],
  and: ["et"],
  starters: ["touche", "clique", "envoie", "appelle", "cherche", "recherche", "allume", "eteins", "joue", "montre", "active", "desactive", "partage", "ferme", "selectionne", "lis", "dis", "mets"],
  neg: ["ne", "pas", "jamais"],
  retract: ["non attends", "attends", "un instant", "une seconde", "en fait", "non non", "pardon"],
  refer: ["l'autre", "pas celui-la", "pas celui la", "je veux dire l'autre", "non l'autre"],
  undo: ["defais", "defaire", "defais ca", "defaire ca"],
  amountTail: ["beaucoup", "un peu", "plus", "deux fois", "legerement"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["stop", "arrete", "arreter", "arretez", "arrete toi", "stoppe", "ca suffit", "arrete tout"],
    cancel: ["annule", "annuler", "annulez", "annule ca", "non", "laisse tomber", "oublie"],
    fill: ["s'il te plait", "s'il vous plait", "svp", "updraft"],
  },
};
