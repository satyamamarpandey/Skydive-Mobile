// Spanish stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'es',
  order: 'vo',
  seq: ["luego", "despues", "entonces", "y luego", "y despues", "a continuacion", "y entonces"],
  and: ["y", "e"],
  starters: ["toca", "haz", "envia", "manda", "llama", "busca", "enciende", "apaga", "pon", "reproduce", "muestra", "activa", "desactiva", "comparte", "cierra", "selecciona", "lee", "di"],
  neg: ["no", "nunca", "jamas", "tampoco"],
  retract: ["no espera", "espera", "un momento", "espera un momento", "en realidad", "mejor no"],
  refer: ["el otro", "no ese", "no ese no", "me refiero al otro", "quiero decir el otro"],
  undo: ["deshaz", "deshacer", "deshaz eso", "deshacer eso"],
  amountTail: ["mucho", "un poco", "mas", "dos veces", "bastante", "un poquito"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["para", "parar", "detente", "detener", "alto", "basta", "para ya", "detente ya", "para updraft"],
    cancel: ["cancela", "cancelar", "cancela eso", "no", "olvidalo", "mejor no"],
    fill: ["por favor", "oye", "updraft"],
  },
};
