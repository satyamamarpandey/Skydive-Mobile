// Hindi stream grammar (docs/REALTIME-VOICE-SPEC.md 4.1): connectives, negation, corrections, amount words.
// Machine draft, NOT reviewed by a native speaker (spec risk K2): streaming for this language stays off until a reviewer has gone through
// every list, the negation list first. A missing word fails safe (the text stays one clause and takes today's path); a missing negation does not.
export default {
  lang: 'hi',
  order: 'ov',
  seq: ["फिर", "उसके बाद", "इसके बाद", "और फिर", "फिर उसके बाद", "बाद में"],
  and: ["और"],
  converb: ["खोलकर", "खोल कर", "करके", "कर के", "जाकर"],
  starters: ["टैप", "क्लिक", "भेजो", "कॉल", "खोजो", "चालू", "बंद"],
  neg: ["मत", "नहीं", "कभी नहीं", "न"],
  retract: ["नहीं ठहरो", "ठहरो", "एक मिनट", "दरअसल", "सुनो"],
  refer: ["दूसरा वाला", "वह नहीं", "मेरा मतलब दूसरा", "नहीं दूसरा वाला", "वो नहीं"],
  undo: ["पूर्ववत", "पूर्ववत करो", "पूर्ववत करें", "उसे पूर्ववत करो", "अनडू"],
  amountTail: ["बहुत", "थोड़ा", "और", "ज्यादा", "दो बार", "थोड़ा सा"],
  // Copy of the stop and cancel words of android/core/.../voice/SpokenControl.kt (parseControl in js/stream.js is its port).
  control: {
    stop: ["रुको", "रुक जाओ", "रुकिए", "बंद करो", "रोको", "बस", "स्टॉप", "रुको अभी"],
    cancel: ["रद्द करो", "रद्द", "कैंसल", "कैंसल करो", "नहीं", "रहने दो", "छोड़ो"],
    fill: ["कृपया", "प्लीज"],
  },
};
