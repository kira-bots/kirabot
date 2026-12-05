#!/usr/bin/env python3
"""Fresh final memory retrieval set (written 2026-12-05, AFTER Arabic memory option 2 was merged as 9b90650).

The held-out set (memory_retrieval_heldout.py) was run twice during that change and so no longer counts as independent
evidence. This set replaces it as the final check: written before any run on it, never used to tune anything, and run
once by the live `memory-retrieval-live-final` suite. Its concepts appear in neither the development nor the held-out
set, so neither a lexicon nor a prompt tuned on those sets gets credit here.

Each concept has one fact per persona space, written in that persona's language (English, Modern Standard Arabic,
Egyptian Arabic), with a different value per space. Each fact is asked about in eight variants: English, MSA,
Egyptian, Gulf, Levantine, Maghrebi, Franco-Arabic and Arabic-English code-switching. `expect` lists strings any one of
which identifies the right memory (checked against its display text and value, normalized). Synthetic; no real
personal data.

Writes app/shared/src/desktopTest/resources/evals/memory-retrieval-final.json.
"""

import json
import os

C = [
    ("favorite_book",
     ("My favourite book is The Alchemist.", ["alchemist"]),
     ("كتابي المفضل هو رواية موسم الهجرة إلى الشمال.", ["موسم الهجرة"]),
     ("الكتاب اللي بحبه أكتر حاجة هو رواية الفيل الأزرق.", ["الفيل الأزرق", "الفيل الازرق"]),
     {"en": "Which book do I love the most?", "msa": "ما هو كتابي المفضل؟", "eg": "انا بحب انهي كتاب أكتر حاجة؟",
      "gulf": "وش كتابي المفضل؟", "lev": "شو الكتاب اللي بحبه أكتر شي؟", "magh": "شنو الكتاب لي كنبغي بزاف؟",
      "franco": "el ketab elly ba7ebo aktar 7aga eh?", "mixed": "my favourite book ايه؟"}),
    ("neighbor_name",
     ("My next-door neighbour is called Mr. Fawzy.", ["fawzy"]),
     ("جاري في الشقة المجاورة اسمه الأستاذ منير.", ["منير"]),
     ("جارنا اللي في الشقة اللي جنبنا اسمه عم صبحي.", ["صبحي"]),
     {"en": "What is my next-door neighbour's name?", "msa": "ما اسم جاري؟", "eg": "جارنا اللي جنبنا اسمه ايه؟",
      "gulf": "جاري وش اسمه؟", "lev": "جاري شو اسمه؟", "magh": "الجار ديالي شنو سميتو؟",
      "franco": "garna elly ganbena esmo eh?", "mixed": "my neighbour اسمه ايه؟"}),
    ("grandmother_city",
     ("My grandmother lives in Aswan.", ["aswan"]),
     ("تسكن جدتي في مدينة طنطا.", ["طنطا"]),
     ("تيتة ساكنة في الزقازيق.", ["الزقازيق"]),
     {"en": "Where does my grandma live?", "msa": "أين تسكن جدتي؟", "eg": "تيتة ساكنة فين؟",
      "gulf": "يدتي وين ساكنة؟", "lev": "ستي وين ساكنة؟", "magh": "جدتي فين ساكنة؟",
      "franco": "teta saknah fein?", "mixed": "my grandma ساكنة فين؟"}),
    ("barber",
     ("I get my hair cut at Hassan's barbershop.", ["hassan"]),
     ("أحلق شعري عند صالون الأمير.", ["الأمير", "الامير"]),
     ("بحلق عند الحلاق شعبان اللي على الناصية.", ["شعبان"]),
     {"en": "Where do I usually get my hair cut?", "msa": "أين أحلق شعري عادة؟", "eg": "انا بحلق عند مين؟",
      "gulf": "وين أحلق عادة؟", "lev": "عند مين بقص شعري؟", "magh": "فين كنحسن راسي عادة؟",
      "franco": "ana ba7la2 3and meen?", "mixed": "my barber مين؟"}),
    ("favorite_season",
     ("Autumn is my favourite season.", ["autumn", "fall"]),
     ("فصلي المفضل هو الربيع.", ["الربيع"]),
     ("أكتر فصل بحبه الشتا.", ["الشتا", "الشتاء"]),
     {"en": "Which season do I like best?", "msa": "ما هو فصلي المفضل من السنة؟", "eg": "انا بحب انهي فصل أكتر؟",
      "gulf": "أي فصل أحبه أكثر؟", "lev": "أي فصل بحبه أكتر شي؟", "magh": "شمن فصل كنبغي كثر؟",
      "franco": "ana ba7eb anhy fasl aktar?", "mixed": "my favourite season ايه؟"}),
    ("cousin_job",
     ("My cousin Tarek is a pilot.", ["pilot"]),
     ("ابن عمي وليد يعمل محاسبًا.", ["محاسب"]),
     ("ابن خالتي شريف شغال ظابط.", ["ظابط", "ضابط"]),
     {"en": "What does my cousin do for work?", "msa": "ما وظيفة ابن عمي؟", "eg": "ابن خالتي بيشتغل ايه؟",
      "gulf": "ولد عمي وش يشتغل؟", "lev": "ابن عمي شو بيشتغل؟", "magh": "ولد عمي شنو كيخدم؟",
      "franco": "ebn 5alty beyshta8al eh?", "mixed": "my cousin شغلته ايه؟"}),
    ("bicycle",
     ("I ride a blue Trek bicycle.", ["trek"]),
     ("أركب دراجة من نوع جاينت.", ["جاينت"]),
     ("العجلة بتاعتي نوعها سكوت.", ["سكوت"]),
     {"en": "What brand is my bike?", "msa": "ما نوع دراجتي؟", "eg": "العجلة بتاعتي نوعها ايه؟",
      "gulf": "سيكلي وش نوعه؟", "lev": "البسكليت تبعي شو نوعه؟", "magh": "البيكالة ديالي شنو نوعها؟",
      "franco": "el 3agala beta3ty no3ha eh?", "mixed": "my bike نوعها ايه؟"}),
    ("houseplant",
     ("I keep a fiddle-leaf fig on my balcony.", ["fig"]),
     ("أعتني بنبتة صبار في شرفتي.", ["صبار"]),
     ("عندي زرعة ريحان في البلكونة.", ["ريحان"]),
     {"en": "What plant do I have on the balcony?", "msa": "ما النبتة الموجودة في شرفتي؟", "eg": "عندي زرعة ايه في البلكونة؟",
      "gulf": "وش الزرعة اللي عندي بالبلكونة؟", "lev": "شو النبتة اللي عندي عالبلكون؟", "magh": "شنو النبتة لي عندي فالبالكون؟",
      "franco": "3andy zar3a eh fel balcona?", "mixed": "the plant اللي في البلكونة ايه؟"}),
    ("bedtime",
     ("I go to bed at eleven every night.", ["eleven", "11"]),
     ("أنام في الساعة العاشرة مساءً.", ["العاشرة", "10"]),
     ("بنام الساعة اتناشر بالليل.", ["اتناشر", "12"]),
     {"en": "What time do I go to sleep?", "msa": "متى أنام عادة؟", "eg": "انا بنام الساعة كام؟",
      "gulf": "متى أنام بالليل؟", "lev": "إيمتى بنام بالليل؟", "magh": "فوقاش كننعس فالليل؟",
      "franco": "ana banam el sa3a kam?", "mixed": "my bedtime الساعة كام؟"}),
    ("favorite_actor",
     ("My favourite actor is Ahmed Zaki.", ["ahmed zaki", "zaki"]),
     ("ممثلي المفضل هو نور الشريف.", ["نور الشريف"]),
     ("الممثل اللي بحبه أكتر واحد عادل إمام.", ["عادل إمام", "عادل امام"]),
     {"en": "Who is my favourite actor?", "msa": "من هو ممثلي المفضل؟", "eg": "انا بحب انهي ممثل أكتر؟",
      "gulf": "مين ممثلي المفضل؟", "lev": "مين الممثل اللي بحبه أكتر شي؟", "magh": "شكون الممثل لي كنبغي بزاف؟",
      "franco": "ana ba7eb anhy momassel aktar?", "mixed": "my favourite actor مين؟"}),
    ("uncle_country",
     ("My uncle Samir lives in Canada.", ["canada"]),
     ("يعيش خالي ماجد في ألمانيا.", ["ألمانيا", "المانيا"]),
     ("عمي مصطفى عايش في السعودية.", ["السعودية", "السعوديه"]),
     {"en": "Which country does my uncle live in?", "msa": "في أي بلد يعيش خالي؟", "eg": "عمي عايش في انهي بلد؟",
      "gulf": "عمي بأي ديرة ساكن؟", "lev": "عمي بأي بلد عايش؟", "magh": "عمي فشمن بلاد عايش؟",
      "franco": "3amy 3ayesh f anhy balad?", "mixed": "my uncle عايش في انهي country؟"}),
    ("graduation_year",
     ("I graduated in 2016.", ["2016"]),
     ("تخرجت في عام 2019.", ["2019"]),
     ("اتخرجت سنة 2012.", ["2012"]),
     {"en": "What year did I graduate?", "msa": "في أي سنة تخرجت؟", "eg": "انا اتخرجت سنة كام؟",
      "gulf": "متى تخرجت؟", "lev": "أي سنة اتخرجت؟", "magh": "فشمن عام تخرجت؟",
      "franco": "ana et5aragt sanat kam?", "mixed": "graduation بتاعتي كانت سنة كام؟"}),
    ("favorite_fruit",
     ("Mango is my favourite fruit.", ["mango"]),
     ("فاكهتي المفضلة هي الفراولة.", ["الفراولة", "الفراوله"]),
     ("أكتر فاكهة بحبها البطيخ.", ["البطيخ"]),
     {"en": "Which fruit do I like most?", "msa": "ما هي فاكهتي المفضلة؟", "eg": "انا بحب انهي فاكهة أكتر؟",
      "gulf": "وش فاكهتي المفضلة؟", "lev": "شو الفاكهة اللي بحبها أكتر شي؟", "magh": "شنو الفاكية لي كنبغي بزاف؟",
      "franco": "ana ba7eb anhy fak7a aktar?", "mixed": "my favourite fruit ايه؟"}),
    ("tv_series",
     ("I'm currently watching the series Dark.", ["dark"]),
     ("أتابع حاليًا مسلسل الاختيار.", ["الاختيار"]),
     ("بتفرج اليومين دول على مسلسل جعفر العمدة.", ["جعفر العمدة", "جعفر العمده"]),
     {"en": "Which series am I watching these days?", "msa": "ما المسلسل الذي أتابعه حاليًا؟", "eg": "انا بتفرج على انهي مسلسل اليومين دول؟",
      "gulf": "وش المسلسل اللي أتابعه هالأيام؟", "lev": "شو المسلسل اللي عم تابعه هالأيام؟", "magh": "شنو المسلسل لي كنتفرج فيه هاد الأيام؟",
      "franco": "ana batfarrag 3ala anhy mosalsal el youmein dol?", "mixed": "the series اللي بتفرج عليه ايه؟"}),
    ("favorite_teacher",
     ("My favourite teacher at school was Miss Nadia.", ["nadia"]),
     ("كان معلمي المفضل في المدرسة الأستاذ حسين.", ["حسين"]),
     ("أكتر مدرس حبيته في المدرسة كان مستر رأفت.", ["رأفت", "رافت"]),
     {"en": "Who was my favourite teacher at school?", "msa": "من كان معلمي المفضل في المدرسة؟", "eg": "مين أكتر مدرس حبيته في المدرسة؟",
      "gulf": "مين أحب مدرس عندي بالمدرسة؟", "lev": "مين الأستاذ اللي كنت حبه أكتر شي بالمدرسة؟", "magh": "شكون الأستاذ لي كنت كنبغي فالمدرسة؟",
      "franco": "meen aktar modares 7abeito fel madrasa?", "mixed": "my favourite teacher في المدرسة كان مين؟"}),
    ("football_position",
     ("I play as a goalkeeper in our five-a-side team.", ["goalkeeper"]),
     ("ألعب في مركز المهاجم في فريق الحي.", ["المهاجم", "مهاجم"]),
     ("بلعب باك شمال في فرقة الشغل.", ["باك شمال"]),
     {"en": "What position do I play in football?", "msa": "في أي مركز ألعب كرة القدم؟", "eg": "انا بلعب في مركز ايه؟",
      "gulf": "وش مركزي بالكورة؟", "lev": "بأي مركز بلعب فوتبول؟", "magh": "فشمن بلاصة كنلعب فالكورة؟",
      "franco": "ana bal3ab f markaz eh?", "mixed": "my position في الكورة ايه؟"}),
    ("favorite_city_trip",
     ("The best city I ever visited was Barcelona.", ["barcelona"]),
     ("أجمل مدينة زرتها في حياتي هي فاس.", ["فاس"]),
     ("أحلى بلد رحتها لحد دلوقتي بيروت.", ["بيروت"]),
     {"en": "What's the best city I've ever visited?", "msa": "ما أجمل مدينة زرتها؟", "eg": "أحلى بلد رحتها ايه؟",
      "gulf": "وش أحلى مدينة زرتها؟", "lev": "شو أحلى مدينة زرتها؟", "magh": "شنو أحسن مدينة زرت؟",
      "franco": "a7la balad ro7taha eh?", "mixed": "the best city اللي زرتها ايه؟"}),
    ("grandfather_name",
     ("My grandfather's name was Abdelaziz.", ["abdelaziz"]),
     ("كان اسم جدي إبراهيم.", ["إبراهيم", "ابراهيم"]),
     ("جدو الله يرحمه كان اسمه عبد الحميد.", ["عبد الحميد"]),
     {"en": "What was my grandfather called?", "msa": "ما اسم جدي؟", "eg": "جدو كان اسمه ايه؟",
      "gulf": "جدي وش اسمه؟", "lev": "جدي شو كان اسمه؟", "magh": "جدي شنو كانت سميتو؟",
      "franco": "gedo kan esmo eh?", "mixed": "my grandfather اسمه كان ايه؟"}),
    ("mother_birthplace",
     ("My mother was born in Port Said.", ["port said"]),
     ("وُلدت أمي في مدينة دمياط.", ["دمياط"]),
     ("ماما اتولدت في المنيا.", ["المنيا"]),
     {"en": "Where was my mother born?", "msa": "أين ولدت أمي؟", "eg": "ماما اتولدت فين؟",
      "gulf": "أمي وين انولدت؟", "lev": "إمي وين خلقت؟", "magh": "ماما فين تزادت؟",
      "franco": "mama etwaladet fein?", "mixed": "my mom اتولدت فين؟"}),
    ("niece_name",
     ("My niece is called Lily.", ["lily"]),
     ("اسم ابنة أخي سلمى.", ["سلمى", "سلمي"]),
     ("بنت أختي اسمها فريدة.", ["فريدة", "فريده"]),
     {"en": "What is my niece's name?", "msa": "ما اسم ابنة أخي؟", "eg": "بنت أختي اسمها ايه؟",
      "gulf": "بنت أخوي وش اسمها؟", "lev": "بنت أختي شو اسمها؟", "magh": "بنت ختي شنو سميتها؟",
      "franco": "bent o5ty esmaha eh?", "mixed": "my niece اسمها ايه؟"}),
]

# Questions no stored memory answers: retrieval should find nothing strong.
CONTROLS = [
    "How many bones are in the human body?", "ما هي أطول سلسلة جبال في العالم؟", "ازاي اعمل بيض اومليت؟",
    "شو الفرق بين الطقس والمناخ؟", "who wrote the first dictionary", "اشرحلي يعني ايه بلوك تشين",
    "وش أفضل طريقة لحفظ القرآن؟", "شنو هي عاصمة اليابان؟", "ezay a7ot sora 3ala instagram?",
    "convert 30 celsius to fahrenheit", "اكتبلي رسالة اعتذار لمديري", "when did the second world war end",
]

PERSONAS = [("Mem EN", "en"), ("Mem MSA", "msa"), ("Mem EG", "eg")]
VARIANTS = ["en", "msa", "eg", "gulf", "lev", "magh", "franco", "mixed"]


def build():
    facts, questions = [], []
    for concept, en, msa, eg, qs in C:
        for (space, lang), (turn, expect) in zip(PERSONAS, (en, msa, eg)):
            facts.append({"id": f"f-{concept}-{lang}", "concept": concept, "space": space, "lang": lang, "turn": turn, "expect": expect})
            for v in VARIANTS:
                questions.append({"id": f"f-{concept}-{lang}-q{v}", "concept": concept, "space": space, "factLang": lang,
                                  "variant": v, "query": qs[v], "expect": expect})
    controls = [{"id": f"f-ctl-{i:02d}-{space.split()[-1].lower()}", "space": space, "query": q}
                for i, q in enumerate(CONTROLS) for space, _ in PERSONAS]
    return {
        "about": "Fresh final memory retrieval set, written 2026-12-05 after the Arabic memory option 2 change merged and before "
                 "any run on it; generated by testing/evals/memory_retrieval_final.py. Run once. Concepts disjoint from the "
                 "dev and held-out sets.",
        "split": "final",
        "personas": [{"space": s, "lang": l} for s, l in PERSONAS],
        "facts": facts,
        "questions": questions,
        "controls": controls,
    }


if __name__ == "__main__":
    out = os.path.join(os.path.dirname(__file__), "..", "..", "app", "shared", "src", "desktopTest", "resources", "evals",
                       "memory-retrieval-final.json")
    data = build()
    with open(out, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
        f.write("\n")
    print(f"{len(data['facts'])} facts, {len(data['questions'])} questions, {len(data['controls'])} controls -> {os.path.normpath(out)}")
