// Portuguese stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'pt',
  order: 'vo',
  seq: ["depois", "entao", "e depois", "em seguida", "logo depois", "e entao"],
  and: ["e"],
  starters: ["toca", "toque", "envia", "envie", "manda", "mande", "liga", "ligue", "busca", "busque", "pesquisa", "pesquise", "ativa", "ative", "desativa", "reproduz", "mostra", "mostre", "compartilha", "fecha", "feche", "seleciona", "selecione", "le", "leia"],
  neg: ["nao", "nunca", "jamais", "tampouco"],
  retract: ["nao espera", "espera", "aguarda", "um momento", "na verdade", "pera ai"],
  refer: ["o outro", "nao esse", "nao esse nao", "quero dizer o outro"],
  undo: ["desfaz", "desfazer", "desfaz isso", "desfazer isso"],
  amountTail: ["muito", "bastante", "um pouco", "um pouquinho", "mais", "duas vezes"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["pare", "parar", "para", "pare agora", "para ja", "chega", "interrompa", "pare updraft"],
    cancel: ["cancela", "cancelar", "cancele", "nao", "esquece", "deixa pra la"],
    fill: ["por favor", "ei", "updraft"],
  },
};
