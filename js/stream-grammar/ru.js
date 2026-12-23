// Russian stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'ru',
  order: 'vo',
  seq: ["потом", "затем", "после этого", "а потом", "и потом", "далее"],
  and: ["и"],
  starters: ["тапни", "кликни", "отправь", "позвони", "найди", "включи", "выключи", "воспроизведи", "покажи", "поделись", "закрой", "выбери", "прочитай", "скажи", "увеличь", "поставь"],
  neg: ["не", "никогда", "нельзя"],
  retract: ["нет подожди", "подожди", "погоди", "секунду", "на самом деле", "нет постой"],
  refer: ["другой", "не этот", "я имею в виду другой", "нет другой", "не тот"],
  undo: ["верни как было", "верни обратно", "отмени последнее", "откати", "откати назад"],
  amountTail: ["много", "чуть", "немного", "сильно", "два раза", "ещё", "еще", "далеко"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["стоп", "стой", "остановись", "остановить", "хватит", "прекрати", "стоп апдрафт"],
    cancel: ["отмена", "отмени", "отменить", "нет", "не надо", "забудь"],
    fill: ["пожалуйста", "апдрафт"],
  },
};
