#!/usr/bin/env python3
"""Held-out memory retrieval set (written 2026-12-05, BEFORE any change for Arabic memory option 2).

Frozen: no code change may be designed against it, and no offline test reads it. It is run once, on the final code
of that change, by the live `memory-retrieval-heldout` suite. Its concepts do not appear in the development set
(memory_retrieval_dev.py), so a lexicon built on development concepts gets no credit here.

Each concept has one fact per persona space, written in that persona's language (English, Modern Standard Arabic,
Egyptian Arabic), with a different value per space. Each fact is asked about in eight variants: English, MSA,
Egyptian, Gulf, Levantine, Maghrebi, Franco-Arabic and Arabic-English code-switching. `expect` lists strings any one of
which identifies the right memory (checked against its display text and value, normalized). Synthetic; no real
personal data.

Writes app/shared/src/desktopTest/resources/evals/memory-retrieval-heldout.json.
"""

import json
import os

C = [
    ("mother_job",
     ("My mother works as a school principal.", ["principal"]),
     ("تعمل والدتي مديرة مدرسة.", ["مديرة مدرسة", "مديره مدرسه"]),
     ("ماما شغالة مُدرّسة كيميا.", ["مدرس", "كيميا"]),
     {"en": "What does my mom do for a living?", "msa": "ما هي مهنة والدتي؟", "eg": "ماما بتشتغل ايه؟",
      "gulf": "أمي وش تشتغل؟", "lev": "إمي شو بتشتغل؟", "magh": "ماما شنو خدامة؟",
      "franco": "mama btesht8al eh?", "mixed": "ماما شغلها ايه exactly؟"}),
    ("friend_city",
     ("My best friend Karim lives in Tanta.", ["tanta"]),
     ("صديقي المقرّب سامي يسكن في الإسكندرية.", ["الإسكندرية", "الاسكندريه"]),
     ("صاحبي الانتيم حازم ساكن في المنصورة.", ["المنصورة", "المنصوره"]),
     {"en": "Which city does my closest friend live in?", "msa": "في أي مدينة يسكن صديقي المقرب؟", "eg": "صاحبي الانتيم ساكن فين؟",
      "gulf": "ربيعي المقرب وين ساكن؟", "lev": "رفيقي المقرّب وين ساكن؟", "magh": "صاحبي لقريب فين ساكن؟",
      "franco": "sa7bi el anteem saken fein?", "mixed": "my best friend ساكن فين؟"}),
    ("doctor_clinic",
     ("My doctor's clinic is on Tahrir Street.", ["tahrir"]),
     ("عيادة طبيبي في شارع الهرم.", ["الهرم"]),
     ("عيادة الدكتور بتاعي في شارع فيصل.", ["فيصل"]),
     {"en": "Where is my doctor's clinic?", "msa": "أين تقع عيادة طبيبي؟", "eg": "عيادة الدكتور بتاعي فين؟",
      "gulf": "عيادة دكتوري وين مكانها؟", "lev": "وين عيادة الحكيم تبعي؟", "magh": "فين كاينة عيادة الطبيب ديالي؟",
      "franco": "3eyadet el doctor beta3y fein?", "mixed": "the clinic بتاعة الدكتور فين؟"}),
    ("daughter_age",
     ("My daughter Mariam is seven years old.", ["seven", "7"]),
     ("ابنتي ريم عمرها عشر سنوات.", ["عشر", "10"]),
     ("بنتي جنى عندها خمس سنين.", ["خمس", "5"]),
     {"en": "How old is my daughter?", "msa": "كم عمر ابنتي؟", "eg": "بنتي عندها كام سنة؟",
      "gulf": "بنتي كم عمرها؟", "lev": "بنتي قديش عمرها؟", "magh": "بنتي شحال فعمرها؟",
      "franco": "benty 3andaha kam sana?", "mixed": "how old بنتي دلوقتي؟"}),
    ("son_hobby",
     ("My son Adam loves playing chess.", ["chess"]),
     ("ابني يوسف يحب السباحة.", ["السباحة", "السباحه"]),
     ("ابني علي بيحب يلعب كورة.", ["كورة", "كوره"]),
     {"en": "What does my son like doing in his free time?", "msa": "ما هواية ابني؟", "eg": "ابني بيحب يعمل ايه؟",
      "gulf": "ولدي وش يحب يسوي؟", "lev": "ابني شو بيحب يعمل؟", "magh": "وليدي شنو كيحب يدير؟",
      "franco": "ebny bey7eb ye3mel eh?", "mixed": "ابني hobby بتاعه ايه؟"}),
    ("apartment_floor",
     ("I live on the ninth floor.", ["ninth", "9"]),
     ("أسكن في الطابق الثالث.", ["الثالث", "3"]),
     ("ساكن في الدور السادس.", ["السادس", "6"]),
     {"en": "Which floor is my apartment on?", "msa": "في أي طابق شقتي؟", "eg": "شقتي في الدور الكام؟",
      "gulf": "شقتي بأي دور؟", "lev": "بيتي بأي طابق؟", "magh": "الدار ديالي فشمن طابق؟",
      "franco": "sha2ety fel dor el kam?", "mixed": "my apartment في انهي دور؟"}),
    ("restaurant",
     ("My favourite restaurant is Abou Tarek.", ["abou tarek", "tarek"]),
     ("مطعمي المفضل هو مطعم الشبراوي.", ["الشبراوي"]),
     ("المطعم اللي بحبه أكتر حاجة هو فلفلة.", ["فلفلة", "فلفله"]),
     {"en": "Which restaurant do I like most?", "msa": "ما هو مطعمي المفضل؟", "eg": "انا بحب انهي مطعم؟",
      "gulf": "وش مطعمي المفضل؟", "lev": "شو المطعم اللي بحبه أكتر شي؟", "magh": "شنو الريسطو لي كنبغي بزاف؟",
      "franco": "el mat3am elly ba7ebo eh?", "mixed": "my favourite مطعم ايه؟"}),
    ("laptop",
     ("I use a ThinkPad laptop for work.", ["thinkpad"]),
     ("أستخدم حاسوب ماك بوك للعمل.", ["ماك بوك", "ماكبوك"]),
     ("اللابتوب بتاعي ديل.", ["ديل"]),
     {"en": "What laptop do I have?", "msa": "ما نوع حاسوبي المحمول؟", "eg": "اللابتوب بتاعي نوعه ايه؟",
      "gulf": "لابتوبي وش نوعه؟", "lev": "شو نوع اللابتوب تبعي؟", "magh": "شنو نوع البورطابل ديالي؟",
      "franco": "el laptop beta3y no3o eh?", "mixed": "انا عندي laptop نوعه ايه؟"}),
    ("internet",
     ("My home internet provider is WE.", ["we"]),
     ("مزوّد الإنترنت في منزلي هو أورنج.", ["أورنج", "اورنج"]),
     ("النت اللي في البيت من فودافون.", ["فودافون"]),
     {"en": "Who provides my home internet?", "msa": "من هو مزود الإنترنت في منزلي؟", "eg": "النت اللي في البيت من مين؟",
      "gulf": "النت حق البيت من أي شركة؟", "lev": "الإنترنت بالبيت من أي شركة؟", "magh": "لانترنيت ديال الدار من عند شمن شركة؟",
      "franco": "el net elly fel beit men meen?", "mixed": "الـ internet بتاع البيت من انهي شركة؟"}),
    ("tea",
     ("I drink my tea with mint and no sugar.", ["mint"]),
     ("أشرب الشاي بالحليب.", ["بالحليب", "حليب"]),
     ("بشرب الشاي بسكر خفيف ونعناع.", ["نعناع"]),
     {"en": "How do I take my tea?", "msa": "كيف أفضل شرب الشاي؟", "eg": "انا بشرب الشاي ازاي؟",
      "gulf": "شلون أحب الشاي؟", "lev": "كيف بحب الشاي تبعي؟", "magh": "كيفاش كنشرب أتاي؟",
      "franco": "ana bashrab el shay ezay?", "mixed": "my tea بحبه ازاي؟"}),
    ("movie",
     ("My favourite movie is Interstellar.", ["interstellar"]),
     ("فيلمي المفضل هو الرسالة.", ["الرسالة", "الرساله"]),
     ("الفيلم اللي بموت فيه هو الكيف.", ["الكيف"]),
     {"en": "What's my favourite film?", "msa": "ما هو فيلمي المفضل؟", "eg": "انا بحب انهي فيلم أكتر؟",
      "gulf": "وش فلمي المفضل؟", "lev": "شو الفيلم المفضل عندي؟", "magh": "شنو الفيلم لي كنبغي بزاف؟",
      "franco": "el film elly ba7ebo aktar eh?", "mixed": "my favourite فيلم ايه؟"}),
    ("married_where",
     ("I got married in Hurghada.", ["hurghada"]),
     ("تزوجت في مدينة الأقصر.", ["الأقصر", "الاقصر"]),
     ("اتجوزت في شرم الشيخ.", ["شرم"]),
     {"en": "Where did I get married?", "msa": "أين تزوجت؟", "eg": "انا اتجوزت فين؟",
      "gulf": "وين تزوجت؟", "lev": "وين تجوزت أنا؟", "magh": "فين تزوجت؟",
      "franco": "ana etgawezt fein?", "mixed": "انا عملت الـ wedding فين؟"}),
    ("father_hometown",
     ("My father is originally from Aswan.", ["aswan"]),
     ("والدي أصله من مدينة طنطا.", ["طنطا"]),
     ("بابا أصله من دمياط.", ["دمياط"]),
     {"en": "Where is my dad originally from?", "msa": "من أين أصل والدي؟", "eg": "بابا أصله منين؟",
      "gulf": "أبوي من وين أصله؟", "lev": "بيي من وين أصلو؟", "magh": "بابا منين فالأصل؟",
      "franco": "baba aslo menein?", "mixed": "my dad أصله منين؟"}),
    ("cat_name",
     ("My cat is called Mishmish.", ["mishmish"]),
     ("قطتي اسمها لولو.", ["لولو"]),
     ("القطة بتاعتي اسمها سمسمة.", ["سمسمة", "سمسمه"]),
     {"en": "What's my cat's name?", "msa": "ما اسم قطتي؟", "eg": "القطة بتاعتي اسمها ايه؟",
      "gulf": "قطوتي وش اسمها؟", "lev": "البسة تبعي شو اسمها؟", "magh": "المشة ديالي شنو سميتها؟",
      "franco": "el otta beta3ty esmaha eh?", "mixed": "my cat اسمها ايه؟"}),
    ("shoe_size",
     ("My shoe size is 43.", ["43"]),
     ("مقاس حذائي 41.", ["41"]),
     ("مقاس الجزمة بتاعتي 44.", ["44"]),
     {"en": "What size shoes do I wear?", "msa": "ما مقاس حذائي؟", "eg": "مقاس جزمتي كام؟",
      "gulf": "كم مقاس جزمتي؟", "lev": "قديش نمرة صبّاطي؟", "magh": "شحال النمرة ديال الصباط ديالي؟",
      "franco": "ma2as gazmety kam?", "mixed": "shoe size بتاعي كام؟"}),
    ("sport",
     ("My favourite sport to watch is tennis.", ["tennis"]),
     ("رياضتي المفضلة هي كرة السلة.", ["كرة السلة", "السله"]),
     ("الرياضة اللي بحب أتفرج عليها الإسكواش.", ["الإسكواش", "اسكواش"]),
     {"en": "Which sport do I enjoy watching most?", "msa": "ما رياضتي المفضلة؟", "eg": "انا بحب أتفرج على انهي رياضة؟",
      "gulf": "وش رياضتي المفضلة؟", "lev": "شو الرياضة اللي بحب حضرها؟", "magh": "شنو الرياضة لي كنبغي نتفرج فيها؟",
      "franco": "ana ba7eb atfarag 3ala anhy reyada?", "mixed": "favourite sport بتاعي ايه؟"}),
    ("dessert",
     ("My favourite dessert is basbousa.", ["basbousa"]),
     ("حلوى أفضّلها هي الكنافة.", ["الكنافة", "كنافه"]),
     ("الحلو اللي بحبه أم علي.", ["أم علي", "ام علي"]),
     {"en": "What dessert do I love?", "msa": "ما هي حلوى المفضلة؟", "eg": "انا بحب انهي حلويات؟",
      "gulf": "وش الحلا اللي أحبه؟", "lev": "شو الحلو اللي بحبه؟", "magh": "شنو الحلوى لي كنبغي؟",
      "franco": "ana ba7eb anhy 7elw?", "mixed": "my favourite dessert ايه؟"}),
    ("instrument",
     ("I play the oud.", ["oud"]),
     ("أعزف على البيانو.", ["البيانو", "بيانو"]),
     ("بعزف جيتار.", ["جيتار"]),
     {"en": "Which instrument do I play?", "msa": "على أي آلة موسيقية أعزف؟", "eg": "انا بعزف على ايه؟",
      "gulf": "وش الآلة اللي أعزف عليها؟", "lev": "شو الآلة اللي بعزف عليها؟", "magh": "شنو الآلة لي كنعزف عليها؟",
      "franco": "ana ba3zef 3ala eh?", "mixed": "انا بلعب انهي instrument؟"}),
    ("weekend",
     ("On weekends I usually go hiking.", ["hiking"]),
     ("في عطلة نهاية الأسبوع أزور جدتي عادةً.", ["جدتي"]),
     ("في الويك اند بروح النادي عادةً.", ["النادي"]),
     {"en": "What do I usually do on weekends?", "msa": "ماذا أفعل عادة في عطلة نهاية الأسبوع؟", "eg": "انا بعمل ايه في الويك اند عادةً؟",
      "gulf": "وش أسوي عادة بالويكند؟", "lev": "شو بعمل عادةً بالويكند؟", "magh": "شنو كندير عادة فالويكاند؟",
      "franco": "ana ba3mel eh fel weekend?", "mixed": "weekend بتاعي بيبقى فيه ايه؟"}),
    ("next_trip",
     ("My next trip is to Lisbon.", ["lisbon"]),
     ("رحلتي القادمة إلى إسطنبول.", ["إسطنبول", "اسطنبول"]),
     ("السفرية الجاية بتاعتي على دهب.", ["دهب"]),
     {"en": "Where am I travelling next?", "msa": "إلى أين رحلتي القادمة؟", "eg": "السفرية الجاية بتاعتي فين؟",
      "gulf": "وين سفرتي الجاية؟", "lev": "لوين سفرتي الجاي؟", "magh": "فين السفر الجاي ديالي؟",
      "franco": "el safareya el gaya beta3ty fein?", "mixed": "my next trip على فين؟"}),
    ("nickname",
     ("My friends call me Bobo.", ["bobo"]),
     ("يناديني أصدقائي بلقب أبو سالم.", ["أبو سالم", "ابو سالم"]),
     ("صحابي بيندهولي ميدو.", ["ميدو"]),
     {"en": "What nickname do my friends use for me?", "msa": "ما اللقب الذي يناديني به أصدقائي؟", "eg": "صحابي بيندهولي بإيه؟",
      "gulf": "ربعي وش يسموني؟", "lev": "شو بيندهولي رفقاتي؟", "magh": "شنو كيعيطو ليا صحابي؟",
      "franco": "sa7aby beyendahouly be eh?", "mixed": "my nickname عند صحابي ايه؟"}),
]

# Questions no stored memory answers: retrieval should find nothing strong, and the planner gate is not involved.
CONTROLS = [
    "What is the boiling point of water at sea level?", "ما هي عاصمة فرنسا؟", "ازاي اعمل كيكة سهلة؟",
    "شو أحسن طريقة لتعلم البرمجة؟", "how many continents are there", "اشرحلي يعني ايه تضخم",
    "وش أفضل وقت لزيارة دبي؟", "شنو هي أطول ساحة في العالم؟", "ezay a3mel CV kwayes?",
    "translate thank you into German", "اكتبلي قصيدة قصيرة عن البحر", "what year did the first moon landing happen",
]

PERSONAS = [("Mem EN", "en"), ("Mem MSA", "msa"), ("Mem EG", "eg")]
VARIANTS = ["en", "msa", "eg", "gulf", "lev", "magh", "franco", "mixed"]


def build():
    facts, questions = [], []
    for concept, en, msa, eg, qs in C:
        for (space, lang), (turn, expect) in zip(PERSONAS, (en, msa, eg)):
            facts.append({"id": f"h-{concept}-{lang}", "concept": concept, "space": space, "lang": lang, "turn": turn, "expect": expect})
            for v in VARIANTS:
                questions.append({"id": f"h-{concept}-{lang}-q{v}", "concept": concept, "space": space, "factLang": lang,
                                  "variant": v, "query": qs[v], "expect": expect})
    controls = [{"id": f"h-ctl-{i:02d}-{space.split()[-1].lower()}", "space": space, "query": q}
                for i, q in enumerate(CONTROLS) for space, _ in PERSONAS]
    return {
        "about": "Held-out memory retrieval set, frozen 2026-12-05 before the Arabic memory option 2 change; generated by "
                 "testing/evals/memory_retrieval_heldout.py. Run once on final code. Concepts disjoint from the dev set.",
        "split": "heldout",
        "personas": [{"space": s, "lang": l} for s, l in PERSONAS],
        "facts": facts,
        "questions": questions,
        "controls": controls,
    }


if __name__ == "__main__":
    out = os.path.join(os.path.dirname(__file__), "..", "..", "app", "shared", "src", "desktopTest", "resources", "evals",
                       "memory-retrieval-heldout.json")
    data = build()
    with open(out, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
        f.write("\n")
    print(f"{len(data['facts'])} facts, {len(data['questions'])} questions, {len(data['controls'])} controls -> {os.path.normpath(out)}")
