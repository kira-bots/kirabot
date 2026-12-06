#!/usr/bin/env python3
"""Sixth fresh final memory retrieval set (written 2026-12-06, before hybrid step 2 is measured on it).

The fifth final set (memory_retrieval_final5.py) was run once as evidence (run 47609269928, Arabic recall@5 89.0%,
CI 85.0-92.1%) and is now spent. This set is written before any run of hybrid step 2 (concurrent fallback memory
prefetch, late T1 plan topic caching, and per-profile measured-fast slow-route pause) on it, never used to tune
anything, and run once by the live `memory-retrieval-live-final6` suite. Its 20 concepts appear in none of the
dev, held-out, first, second, third, fourth and fifth final sets.

Each concept has one fact per persona space, written in that persona's language (English, Modern Standard Arabic,
Egyptian Arabic), with a different value per space. Each fact is asked about in eight variants: English, MSA,
Egyptian, Gulf, Levantine, Maghrebi, Franco-Arabic and Arabic-English code-switching. Synthetic; no real personal data.

Writes app/shared/src/desktopTest/resources/evals/memory-retrieval-final6.json.
"""

import json
import os

C = [
    ("optician_shop",
     ("I buy my glasses from Baraka Optics.", ["baraka"]),
     ("أشتري نظارتي من محلات المغربي للبصريات.", ["المغربي"]),
     ("بجيب نضارتي من محل جولي أوبتكس.", ["جولي"]),
     {"en": "Where do I buy my glasses?", "msa": "من أين أشتري نظارتي؟", "eg": "انا بجيب النضارة بتاعتي منين؟",
      "gulf": "من وين أشتري نظاراتي؟", "lev": "من وين بشتري نضاراتي؟", "magh": "منين كنشري النضاضر ديالي؟",
      "franco": "ana bageeb el nadara beta3ty mnein?", "mixed": "the optician اللي بجيب منه glasses فين؟"}),
    ("florist_shop",
     ("I order flowers from Bloom & Wild florist.", ["bloom"]),
     ("أطلب الزهور من محل أزهار الياسمين.", ["الياسمين"]),
     ("بطلب الورد من محل فلورز الزمالك.", ["الزمالك"]),
     {"en": "Where do I order flowers from?", "msa": "من أي محل أطلب الزهور؟", "eg": "انا بطلب الورد منين؟",
      "gulf": "من وين أطلب الورد؟", "lev": "من وين بطلب الورد؟", "magh": "منين كنكوموندي الورد؟",
      "franco": "ana batlob el ward mnein?", "mixed": "my florist محل الورد اسمه ايه؟"}),
    ("butcher_name",
     ("Our local butcher is called Tarek.", ["tarek"]),
     ("الجزّار الذي نشتري منه اسمه سليمان.", ["سليمان"]),
     ("الجزار اللي بجيب منه اللحمة اسمه المعلم صابر.", ["صابر"]),
     {"en": "What is my butcher's name?", "msa": "ما اسم الجزار الذي نشتري منه؟", "eg": "الجزار بتاعي اسمه ايه؟",
      "gulf": "وش اسم اللحّام اللي نشتري منه؟", "lev": "شو اسم اللحام اللي منشتري من عنده؟", "magh": "شنو سمية الكزار ديالي؟",
      "franco": "el gazzar beta3y esmo eh?", "mixed": "my butcher اسمه ايه؟"}),
    ("veterinarian_name",
     ("My pet's vet is Dr. Hanan.", ["hanan"]),
     ("الطبيب البيطري لحيواني الأليف اسمه الدكتور رامي.", ["رامي"]),
     ("الدكتور البيطري اللي بروحله اسمه دكتور باسل.", ["باسل"]),
     {"en": "Who is my vet?", "msa": "من هو الطبيب البيطري لحيواني؟", "eg": "الدكتور البيطري بتاعي اسمه ايه؟",
      "gulf": "وش اسم البيطري حقي؟", "lev": "شو اسم الدكتور البيطري تبعي؟", "magh": "شكون هو الطبيب البيطري ديالي؟",
      "franco": "el doctor el beitary beta3y esmo eh?", "mixed": "my vet اسمه ايه؟"}),
    ("physiotherapist_name",
     ("My physiotherapist is named Nadia.", ["nadia"]),
     ("أخصائي العلاج الطبيعي الذي أتابعه اسمه حسام.", ["حسام"]),
     ("دكتور العلاج الطبيعي اللي بتابع معاه اسمه أيمن.", ["أيمن", "ايمن"]),
     {"en": "What's my physiotherapist's name?", "msa": "ما اسم أخصائي العلاج الطبيعي الذي أتابعه؟", "eg": "دكتور العلاج الطبيعي بتاعي اسمه ايه؟",
      "gulf": "وش اسم أخصائي العلاج الطبيعي حقي؟", "lev": "شو اسم معالج الفيزيائي تبعي؟", "magh": "شنو سمية الكيني ديالي؟",
      "franco": "doctor el 3elag el tabe3y beta3y esmo eh?", "mixed": "my physiotherapist اسمه ايه؟"}),
    ("music_teacher",
     ("My music teacher is named Laila.", ["laila"]),
     ("أستاذ الموسيقى الذي يعلمني اسمه فادي.", ["فادي"]),
     ("اللي بيعلمني مزيكا اسمه أستاذ نبيل.", ["نبيل"]),
     {"en": "Who is my music teacher?", "msa": "من أستاذ الموسيقى الذي يعلمني؟", "eg": "أستاذ المزيكا بتاعي اسمه ايه؟",
      "gulf": "وش اسم مدرس الموسيقى حقي؟", "lev": "شو اسم أستاذ الموسيقى تبعي؟", "magh": "شنو سمية أستاذ الموسيقى ديالي؟",
      "franco": "ostaz el mazeeka beta3y esmo eh?", "mixed": "my music teacher اسمه ايه؟"}),
    ("favorite_museum",
     ("My favourite museum is the Louvre.", ["louvre"]),
     ("متحفي المفضل هو المتحف المصري الكبير.", ["المصري الكبير", "المتحف المصري"]),
     ("أكتر متحف بحبه متحف الفن الإسلامي.", ["الفن الإسلامي", "الاسلامي"]),
     {"en": "Which museum do I like most?", "msa": "ما متحفي المفضل؟", "eg": "انا بحب انهي متحف أكتر؟",
      "gulf": "وش أكثر متحف أحبه؟", "lev": "أي متحف بحبه أكتر شي؟", "magh": "شمن متحف كنبغي كثر؟",
      "franco": "ana ba7eb anhy mat7af aktar?", "mixed": "my favourite museum هو انهي؟"}),
    ("favorite_library",
     ("I love studying at the Bibliotheca Alexandrina.", ["alexandrina"]),
     ("مكتبتي العامة المفضلة هي مكتبة الملك فهد.", ["الملك فهد"]),
     ("أكتر مكتبة بحب أذاكر فيها مكتبة مصر العامة.", ["مصر العامة", "مصر العامه"]),
     {"en": "Which public library do I like studying at?", "msa": "ما مكتبتي العامة المفضلة؟", "eg": "انا بحب أذاكر في انهي مكتبة؟",
      "gulf": "وش أكثر مكتبة أحب أقرأ فيها؟", "lev": "بأي مكتبة عامة بحب ادرس؟", "magh": "فشمن مكتبة كنبغي نقرا؟",
      "franco": "ana ba7eb azaker fe anhy maktaba?", "mixed": "my favourite library هي انهي؟"}),
    ("favorite_pasta",
     ("My favourite pasta is carbonara.", ["carbonara"]),
     ("معكرونتي المفضلة هي اللازانيا.", ["اللازانيا", "لازانيا"]),
     ("أكتر مكرونة بحبها المكرونة بالبشاميل.", ["البشاميل", "بشاميل"]),
     {"en": "What is my favourite pasta dish?", "msa": "ما طبق المعكرونة المفضل لدي؟", "eg": "انا بحب انهي مكرونة أكتر؟",
      "gulf": "وش أكثر باستا أحبها؟", "lev": "شو أطيب معكرونة بحبها؟", "magh": "شنو ليباط لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy makarona aktar?", "mixed": "my favourite pasta ايه؟"}),
    ("favorite_seafood",
     ("My favourite seafood is grilled salmon.", ["salmon"]),
     ("طبقي البحري المفضل هو الهامور المشوي.", ["الهامور", "هامور"]),
     ("أكتر أكلة سمك بحبها الجمبري المشوي.", ["الجمبري", "جمبري"]),
     {"en": "What seafood do I like best?", "msa": "ما طبقي البحري المفضل؟", "eg": "انا بحب انهي أكلة سمك أكتر؟",
      "gulf": "وش أكثر أكل بحري أحبه؟", "lev": "شو أطيب سمك بحبه؟", "magh": "شنو الحوت لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy samak aktar?", "mixed": "my favourite seafood ايه؟"}),
    ("favorite_bread",
     ("My favourite bread is sourdough.", ["sourdough"]),
     ("خبزي المفضل هو خبز التنور.", ["التنور", "تنور"]),
     ("أكتر عيش بحبه العيش البلدي.", ["البلدي", "بلدي"]),
     {"en": "What kind of bread do I like most?", "msa": "ما نوع الخبز المفضل لدي؟", "eg": "انا بحب انهي عيش أكتر؟",
      "gulf": "وش أكثر خبز أحبه؟", "lev": "شو أطيب خبز بحبه؟", "magh": "شنو الخبز لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy 3eish aktar?", "mixed": "my favourite bread نوعه ايه؟"}),
    ("favorite_pie",
     ("My favourite pie is apple pie.", ["apple"]),
     ("فطيرتي المفضلة هي فطيرة السبانخ.", ["السبانخ", "سبانخ"]),
     ("أكتر فطير بحبه الفطير المشلتت.", ["المشلتت", "مشلتت"]),
     {"en": "What's my favourite pie?", "msa": "ما فطيرتي المفضلة؟", "eg": "انا بحب انهي فطير أكتر؟",
      "gulf": "وش أكثر فطيرة أحبها؟", "lev": "شو أطيب فطيرة بحبها؟", "magh": "شنو الفطيرة لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy feteer aktar?", "mixed": "my favourite pie ايه؟"}),
    ("favorite_drink",
     ("My favourite cold drink is ginger ale.", ["ginger ale"]),
     ("مشروبي البارد المفضل هو الليمون بالنعناع.", ["الليمون", "النعناع"]),
     ("أكتر مشروب ساقع بحبه الكركديه الساقع.", ["الكركديه", "كركديه"]),
     {"en": "What cold drink do I like best?", "msa": "ما مشروبي البارد المفضل؟", "eg": "انا بحب انهي مشروب ساقع؟",
      "gulf": "وش أكثر مشروب بارد أحبه؟", "lev": "شو أطيب مشروب بارد بحبه؟", "magh": "شنو المشروب البارد لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy mashroob sa2e3?", "mixed": "my favourite cold drink ايه؟"}),
    ("favorite_tree",
     ("My favourite tree is the cedar tree.", ["cedar"]),
     ("شجرتي المفضلة هي شجرة الزيتون.", ["الزيتون", "زيتون"]),
     ("أكتر شجرة بحبها شجرة البوانسيانا.", ["البوانسيانا"]),
     {"en": "What is my favourite tree?", "msa": "ما شجرتي المفضلة؟", "eg": "انا بحب انهي شجرة أكتر؟",
      "gulf": "وش أكثر شجرة أحبها؟", "lev": "أي شجرة بحبها أكتر شي؟", "magh": "شنو الشجرة لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy shagara aktar?", "mixed": "my favourite tree هي ايه؟"}),
    ("favorite_gemstone",
     ("My favourite gemstone is emerald.", ["emerald"]),
     ("حجري الكريم المفضل هو الياقوت.", ["الياقوت", "ياقوت"]),
     ("أكتر حجر كريم بحبه الفيروز.", ["الفيروز", "فيروز"]),
     {"en": "What is my favourite gemstone?", "msa": "ما حجري الكريم المفضل؟", "eg": "انا بحب انهي حجر كريم أكتر؟",
      "gulf": "وش أكثر حجر كريم أحبه؟", "lev": "أي حجر كريم بحبه أكتر شي؟", "magh": "شنو الحجر الكريم لي كنبغي كثر؟",
      "franco": "ana ba7eb anhy 7agar kareem aktar?", "mixed": "my favourite gemstone ايه؟"}),
    ("camera_brand",
     ("I shoot photos with a Fujifilm camera.", ["fujifilm"]),
     ("كاميرتي من نوع كانون.", ["كانون"]),
     ("الكاميرا بتاعتي ماركة نيكون.", ["نيكون"]),
     {"en": "What brand is my camera?", "msa": "ما نوع كاميرتي؟", "eg": "الكاميرا بتاعتي ماركة ايه؟",
      "gulf": "كاميرتي وش ماركتها؟", "lev": "الكاميرا تبعي شو ماركتها؟", "magh": "الكاميرا ديالي شنو الماركة ديالها؟",
      "franco": "el camera beta3ty marka eh?", "mixed": "my camera ماركة ايه؟"}),
    ("luggage_brand",
     ("My travel suitcase is a Samsonite.", ["samsonite"]),
     ("حقيبة سفري من ماركة ريموا.", ["ريموا"]),
     ("شنطة السفر بتاعتي ماركة ديلسي.", ["ديلسي"]),
     {"en": "What brand is my suitcase?", "msa": "ما ماركة حقيبة سفري؟", "eg": "شنطة السفر بتاعتي ماركة ايه؟",
      "gulf": "شنطة سفري وش ماركتها؟", "lev": "شنتة السفر تبعي شو ماركتها؟", "magh": "الباليزة ديال السفر ديالي شنو الماركة ديالها؟",
      "franco": "shantet el safar beta3ty marka eh?", "mixed": "my luggage ماركة ايه؟"}),
    ("mattress_brand",
     ("Our bed mattress is from Tempur.", ["tempur"]),
     ("مرتبة سريرنا من شركة سليب هاي.", ["سليب هاي"]),
     ("المرتبة بتاعتنا ماركة يانسن.", ["يانسن"]),
     {"en": "What brand is my mattress?", "msa": "ما ماركة مرتبة سريرنا؟", "eg": "المرتبة بتاعتي ماركة ايه؟",
      "gulf": "مرتبة سريري وش ماركتها؟", "lev": "الفرشة تبعي شو ماركتها؟", "magh": "الماتلا ديال الناموسية شنو الماركة ديالها؟",
      "franco": "el martaba beta3ty marka eh?", "mixed": "my mattress ماركة ايه؟"}),
    ("cycling_route",
     ("I usually cycle along the Nile Corniche.", ["corniche"]),
     ("أقود دراجتي عادة في مسار القدرة.", ["القدرة", "القدره"]),
     ("بركب العجلة دايماً في طريق الشيخ زايد.", ["الشيخ زايد"]),
     {"en": "Where do I usually go cycling?", "msa": "أين أقود دراجتي عادة؟", "eg": "انا بركب العجلة فين دايماً؟",
      "gulf": "وين أسوق السيكل عادة؟", "lev": "وين بسوق البسكليت عادة؟", "magh": "فين كنسوق البيكالا ديالي ديما؟",
      "franco": "ana barkab el 3agala fein dayman?", "mixed": "my cycling route فين؟"}),
    ("chess_opponent",
     ("I play chess every weekend with my friend Sami.", ["sami"]),
     ("ألعب الشطرنج مع زميلي مروان.", ["مروان"]),
     ("بلعب شطرنج مع صاحبي حازم.", ["حازم"]),
     {"en": "Who do I play chess with?", "msa": "مع من ألعب الشطرنج؟", "eg": "انا بلعب شطرنج مع مين؟",
      "gulf": "مع مين ألعب شطرنج؟", "lev": "مع مين بلعب شطرنج؟", "magh": "مع من كنلعب الشطرنج؟",
      "franco": "ana bal3ab shatarang ma3 meen?", "mixed": "my chess opponent مين؟"}),
]

# Questions no stored memory answers: retrieval should find nothing strong.
CONTROLS = [
    "How many planets are in the solar system?", "ما عاصمة اليابان؟", "ازاي أظبط ساعة المطبخ؟",
    "شو الفرق بين القهوة العربية والتركية؟", "who invented the telephone", "اشرحلي يعني ايه تضخم اقتصادي",
    "وش أعلى جبل في العالم؟", "شنو العملة ديال سويسرا؟", "ezay a3mel koshary masry?",
    "what is the speed of sound in air", "اكتبلي رسالة اعتذار رسمية قصيرة", "كم عدد عظام جسم الإنسان؟",
]

PERSONAS = [("Mem EN", "en"), ("Mem MSA", "msa"), ("Mem EG", "eg")]
VARIANTS = ["en", "msa", "eg", "gulf", "lev", "magh", "franco", "mixed"]


def build():
    facts, questions = [], []
    for concept, en, msa, eg, qs in C:
        for (space, lang), (turn, expect) in zip(PERSONAS, (en, msa, eg)):
            facts.append({"id": f"w-{concept}-{lang}", "concept": concept, "space": space, "lang": lang, "turn": turn, "expect": expect})
            for v in VARIANTS:
                questions.append({"id": f"w-{concept}-{lang}-q{v}", "concept": concept, "space": space, "factLang": lang,
                                  "variant": v, "query": qs[v], "expect": expect})
    controls = [{"id": f"w-ctl-{i:02d}-{space.split()[-1].lower()}", "space": space, "query": q}
                for i, q in enumerate(CONTROLS) for space, _ in PERSONAS]
    return {
        "about": "Sixth fresh final memory retrieval set, written 2026-12-06 before hybrid step 2 (concurrent fallback memory "
                 "prefetch, late T1 plan caching, and per-profile measured-fast slow-route pause) was measured on it; "
                 "generated by testing/evals/memory_retrieval_final6.py. Run once. Concepts disjoint from the dev, held-out, "
                 "first, second, third, fourth and fifth final sets.",
        "split": "final6",
        "personas": [{"space": s, "lang": l} for s, l in PERSONAS],
        "facts": facts,
        "questions": questions,
        "controls": controls,
    }


if __name__ == "__main__":
    out = os.path.join(os.path.dirname(__file__), "..", "..", "app", "shared", "src", "desktopTest", "resources", "evals",
                       "memory-retrieval-final6.json")
    data = build()
    with open(out, "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, indent=1)
        f.write("\n")
    print(f"{len(data['facts'])} facts, {len(data['questions'])} questions, {len(data['controls'])} controls -> {os.path.normpath(out)}")
