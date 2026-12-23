// Turkish stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'tr',
  order: 'ov',
  seq: ["sonra", "ardından", "ve sonra", "daha sonra", "sonrasında", "ondan sonra"],
  and: ["ve"],
  converb: ["açıp", "kaydırıp", "gidip", "basıp", "yazıp", "temizleyip", "dönüp", "başlatıp", "girip"],
  starters: ["dokun", "tıkla", "gönder", "ara", "aç"],
  neg: ["değil", "yok", "asla", "hiç", "açma", "kaydırma", "gitme", "basma", "yazma", "temizleme", "dönme", "etme", "yapma"],
  retract: ["hayır bekle", "bekle", "bir saniye", "aslında", "bir dakika", "yok bekle"],
  refer: ["diğeri", "şu değil", "diğerini kastettim", "hayır diğeri", "öbürü"],
  undo: ["geri al", "onu geri al", "geri alın", "geri al onu"],
  amountTail: ["çok", "biraz", "daha", "iki kez", "epey", "azıcık"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["dur", "durdur", "dur artik", "bitir", "yeter", "dur updraft"],
    cancel: ["iptal", "iptal et", "vazgec", "hayir", "bos ver", "olmaz"],
    fill: ["lutfen", "updraft"],
  },
};
